package uz.sevenEdu.teacherBot.aiteacher.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.OffsetDateTime;

/** "AI ustoz" savol-javobi (ai_teacher_message). created_at — TIMESTAMPTZ (UTC). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("ai_teacher_message")
public class AiTeacherMessage {
    @Id
    private Long id;
    private Long userId;
    private Long lessonId;
    private String question;
    private String answer;
    private Boolean reported;
    private String reportReason;
    private OffsetDateTime createdAt;
}
