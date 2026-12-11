package beyou.beyouapp.backend.domain.connections;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ConnectedAccountRepository extends JpaRepository<ConnectedAccount, UUID> {

    Optional<ConnectedAccount> findByUserIdAndProvider(UUID userId, ConnectionProvider provider);

    /** For the data export. */
    List<ConnectedAccount> findByUserIdOrderByCreatedAtAsc(UUID userId);
}
