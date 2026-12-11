package uz.sevenEdu.teacherBot.chat.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

/** Kurs guruh chati sozlamalari (kursga bitta qator). Yozish repository upsert so'rovlari orqali. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("course_chat_settings")
public class CourseChatSettings {
    @Id
    private Long courseId;
    /** Guruh avatari — storage nisbiy yo'li. */
    private String avatarImage;
    /** Chat fon rasmi — storage nisbiy yo'li. */
    private String backgroundImage;
    private LocalDateTime updatedAt;
}
