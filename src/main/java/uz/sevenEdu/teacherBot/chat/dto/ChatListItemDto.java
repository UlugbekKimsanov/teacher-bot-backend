package uz.sevenEdu.teacherBot.chat.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** GET /api/v1/chat/list elementi. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatListItemDto {
    private String type;            // "group" | "teacher"
    private Long courseId;
    private String courseName;
    private String flagEmoji;
    private String avatarUrl;
    private String backgroundUrl;
    private String lastMessage;
    private String lastSenderName;
    private String lastSenderRole;
    private String lastTime;        // ISO-8601 LocalDateTime
    private boolean canEdit;
}
