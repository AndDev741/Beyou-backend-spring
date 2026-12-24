package beyou.beyouapp.backend.domain.connections;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ConnectionTicketRepository extends JpaRepository<ConnectionTicket, UUID> {

    Optional<ConnectionTicket> findByTicketHash(String ticketHash);

    /** A new trip replaces the ones before it: a person has one consent screen open at a time. */
    @Transactional
    @Modifying
    @Query("delete from ConnectionTicket t where t.userId = :userId")
    void deleteAllOfUser(@Param("userId") UUID userId);

    /**
     * Uses a ticket up. The count is the claim: of two requests carrying the same state, the
     * delete of one finds the row and the other's finds nothing.
     */
    @Transactional
    @Modifying
    @Query("delete from ConnectionTicket t where t.id = :id")
    int consume(@Param("id") UUID id);
}
