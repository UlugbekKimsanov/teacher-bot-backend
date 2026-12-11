package uz.sevenEdu.teacherBot.masterclass.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

/** Masterklass (jonli dars). Barcha vaqtlar UTC. Status: SCHEDULED → LIVE → ENDED, yoki CANCELLED. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("masterclasses")
public class Masterclass {

    public static final String SCHEDULED = "SCHEDULED";
    public static final String LIVE = "LIVE";
    public static final String ENDED = "ENDED";
    public static final String CANCELLED = "CANCELLED";

    @Id
    private Long id;
    private String title;
    private String description;
    private Long languageId;
    private Long teacherId;
    private String teacherName;
    /** Admin yuklagan ustoz rasmi (storage nisbiy yo'li); bo'lsa ustoz-user avataridan ustun. */
    private String teacherPhoto;
    private String teacherBio;
    private LocalDateTime scheduledAt;
    private Integer durationMinutes;
    private String status;
    private String roomUrl;
    private LocalDateTime hostJoinedAt;
    private LocalDateTime startedAt;
    private LocalDateTime endedAt;
    private String recordingUrl;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
