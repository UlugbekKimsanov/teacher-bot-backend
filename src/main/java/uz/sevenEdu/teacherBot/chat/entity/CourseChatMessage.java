package uz.sevenEdu.teacherBot.chat.entity;

import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("course_chat_messages")
public class CourseChatMessage {
    @Id
    private Long id;
    private Long courseId;
    private Long senderId;
    private String senderRole; // "user" or "teacher"
    private String senderName;
    private String text;
    private String mediaPath;  // yuklangan media yo'li
    private String mediaType;  // "image" | "video" | "audio" | "file"
    private String mediaName;  // asl (tozalangan) fayl nomi
    private String messageType; // "message" or "conference"
    private Boolean pinned;
    private String conferenceUrl;
    private Boolean conferenceActive;
    private LocalDateTime conferenceStartAt;
    private LocalDateTime conferenceHostJoinedAt; // ustoz kirgan vaqt (null — hali kirmagan)
    private LocalDateTime conferenceEndedAt; // tugagan vaqt (null — faol yoki eski tugagan)
    private LocalDateTime createdAt;
}
