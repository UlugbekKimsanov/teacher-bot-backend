package uz.sevenEdu.teacherBot.masterclass.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Masterklass javobi. Vaqtlar — "Z" bilan tugaydigan ISO instant satrlar (UTC) yoki null. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MasterclassDto {
    private Long id;
    private String title;
    private String description;
    private Long languageId;
    private String languageName;
    private String languageFlag;
    private Long teacherId;
    private String teacherName;
    private String teacherBio;
    private String teacherAvatarUrl;
    private String scheduledAt;
    private Integer durationMinutes;
    private String status;
    private String startedAt;
    private String endedAt;
    /** Huquqsiz foydalanuvchiga (user endpointlari) null; hasRecording baribir yozuv borligini bildiradi. */
    private String recordingUrl;
    private boolean hasRecording;
    /** Faqat foydalanuvchi endpointlarida: joriy foydalanuvchi eslatma qo'yganmi. */
    private boolean reminded;
    private int participantCount;
    /** Faqat admin endpointlarida (boshqa joyda 0). */
    private int reminderCount;
}
