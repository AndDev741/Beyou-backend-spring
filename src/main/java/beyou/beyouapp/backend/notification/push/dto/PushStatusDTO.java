package beyou.beyouapp.backend.notification.push.dto;

/**
 * What a phone asks before it asks the person for permission.
 *
 * @param available whether this server can send notifications at all
 */
public record PushStatusDTO(boolean available) {}
