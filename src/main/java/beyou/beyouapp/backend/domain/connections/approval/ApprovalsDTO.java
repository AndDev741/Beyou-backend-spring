package beyou.beyouapp.backend.domain.connections.approval;

import java.util.List;

/**
 * @param pending oldest first: the order they were proposed in
 * @param recent  answered or expired in the last week, the latest to end first, twenty at most
 */
public record ApprovalsDTO(List<ApprovalDTO> pending, List<ApprovalDTO> recent) {}
