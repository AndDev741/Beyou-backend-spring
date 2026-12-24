package beyou.beyouapp.backend.domain.notebook.book;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import lombok.extern.slf4j.Slf4j;

/**
 * Books on the uploads volume: {@code {app.upload-dir}/notebook-books/{userId}/{sourceId}.pdf},
 * with uploads in progress under {@code notebook-books/tmp/}.
 *
 * <p>The temporary directory sits inside the books directory so the final move is a rename on
 * one filesystem, which is what makes it atomic: a reader fetching the book never sees half of
 * it, and a replaced book is swapped in one step. The same pattern as
 * {@code FeedbackAttachmentStorageService}, minus the in-memory step, because a book is far too
 * big to hold in the heap.
 */
@Component
@Slf4j
public class LocalBookFileStore implements BookFileStore {

    private static final String EXTENSION = ".pdf";

    private final Path root;
    private final Path tmp;

    public LocalBookFileStore(@Value("${app.upload-dir}") String uploadDir) {
        this.root = Path.of(uploadDir).resolve("notebook-books").toAbsolutePath().normalize();
        this.tmp = root.resolve("tmp");
        try {
            Files.createDirectories(tmp);
        } catch (IOException e) {
            // Best effort at startup, like the photo store: a volume that is not writable must
            // not take the whole application down. writeTemp creates it again and fails loudly.
            log.warn("Could not pre-create the book directory {} at startup; will retry on first upload", tmp, e);
        }
    }

    @Override
    public TempFile writeTemp(InputStream in) {
        Path file = null;
        try {
            Files.createDirectories(tmp);
            file = Files.createTempFile(tmp, "upload-", ".part");
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long size;
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(file), sha)) {
                size = in.transferTo(out);
            }
            TempFile temp = new TempFile(file, size, HexFormat.of().formatHex(sha.digest()));
            file = null;
            return temp;
        } catch (IOException e) {
            log.warn("Could not copy a book upload to disk", e);
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The upload could not be read");
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandatory on every JRE: reaching this means the platform is broken.
            throw new IllegalStateException(e);
        } finally {
            if (file != null) {
                deleteQuietly(file);
            }
        }
    }

    @Override
    public void promote(TempFile temp, UUID userId, UUID sourceId) {
        Path dest = path(userId, sourceId);
        try {
            Files.createDirectories(dest.getParent());
            Files.move(temp.path(), dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not store the book of source " + sourceId, e);
        }
    }

    @Override
    public void discard(TempFile temp) {
        if (temp != null) {
            deleteQuietly(temp.path());
        }
    }

    @Override
    public Path path(UUID userId, UUID sourceId) {
        // UUID.toString is hex and dashes only, so nothing here can climb out of root.
        return root.resolve(userId.toString()).resolve(sourceId + EXTENSION);
    }

    @Override
    public boolean exists(UUID userId, UUID sourceId) {
        return Files.isRegularFile(path(userId, sourceId));
    }

    @Override
    public boolean delete(UUID userId, UUID sourceId) {
        return deleteQuietly(path(userId, sourceId));
    }

    @Override
    public boolean deleteAll(UUID userId) {
        Path dir = root.resolve(userId.toString());
        if (!Files.exists(dir)) {
            return true;
        }
        try (var paths = Files.walk(dir)) {
            boolean complete = true;
            // Deepest first: a directory only goes once it is empty.
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                complete &= deleteQuietly(path);
            }
            if (complete) {
                log.info("Books removed for user {}", userId);
            }
            return complete;
        } catch (IOException e) {
            log.error("Could not walk the book directory of user {}; files may be left behind", userId, e);
            return false;
        }
    }

    @Override
    public List<StoredBook> list() {
        List<StoredBook> books = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return books;
        }
        try (DirectoryStream<Path> users = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path userDir : users) {
                UUID userId = uuid(userDir.getFileName().toString());
                if (userId == null) continue; // tmp/, or anything else that is not ours
                try (DirectoryStream<Path> files = Files.newDirectoryStream(userDir, "*" + EXTENSION)) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        UUID sourceId = uuid(name.substring(0, name.length() - EXTENSION.length()));
                        if (sourceId != null) books.add(new StoredBook(userId, sourceId));
                    }
                }
            }
        } catch (IOException e) {
            log.warn("Could not list the stored books", e);
        }
        return books;
    }

    @Override
    public int deleteTempOlderThan(Duration age) {
        if (!Files.isDirectory(tmp)) {
            return 0;
        }
        FileTime cutoff = FileTime.from(Instant.now().minus(age));
        int deleted = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(tmp)) {
            for (Path file : files) {
                try {
                    if (Files.getLastModifiedTime(file).compareTo(cutoff) < 0 && deleteQuietly(file)) {
                        deleted++;
                    }
                } catch (IOException e) {
                    log.warn("Could not read the age of {}", file, e);
                }
            }
        } catch (IOException e) {
            log.warn("Could not list the book uploads in progress", e);
        }
        return deleted;
    }

    private static UUID uuid(String name) {
        try {
            UUID id = UUID.fromString(name);
            // fromString accepts short groups ("1-1-1-1-1"); only the canonical form is ours.
            return id.toString().equals(name) ? id : null;
        } catch (IllegalArgumentException notOurs) {
            return null;
        }
    }

    private static boolean deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
            return true;
        } catch (IOException e) {
            log.error("Could not delete {}", path, e);
            return false;
        }
    }
}
