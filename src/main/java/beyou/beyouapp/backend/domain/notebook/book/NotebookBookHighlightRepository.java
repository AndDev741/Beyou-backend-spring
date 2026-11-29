package beyou.beyouapp.backend.domain.notebook.book;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface NotebookBookHighlightRepository extends JpaRepository<NotebookBookHighlight, UUID> {

    List<NotebookBookHighlight> findBySourceIdOrderByPageNumberAscCreatedAtAsc(UUID sourceId);

    long countBySourceId(UUID sourceId);

    /** By id AND owner, so someone else's highlight reads the same as one that does not exist. */
    Optional<NotebookBookHighlight> findByIdAndUserId(UUID id, UUID userId);

    List<NotebookBookHighlight> findByUserIdOrderByCreatedAtAsc(UUID userId);
}
