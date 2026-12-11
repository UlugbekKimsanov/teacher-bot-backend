package uz.sevenEdu.teacherBot.chat.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Kurs guruh chati sozlamalari javobi. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatSettingsDto {
    private Long courseId;
    private String avatarUrl;
    private String backgroundUrl;
    private boolean canEdit;
}
