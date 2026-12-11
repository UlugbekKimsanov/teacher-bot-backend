package uz.sevenEdu.teacherBot.masterclass.dto;

import lombok.Data;

/** Admin: masterklass yaratish/tahrirlash. scheduledAt — zonali ISO-8601 (masalan "2026-12-20T14:00:00Z"). */
@Data
public class MasterclassRequest {
    private String title;
    private String description;
    private Long languageId;
    private Long teacherId;
    private String teacherName;
    private String teacherBio;
    private String scheduledAt;
    private Integer durationMinutes;
}
