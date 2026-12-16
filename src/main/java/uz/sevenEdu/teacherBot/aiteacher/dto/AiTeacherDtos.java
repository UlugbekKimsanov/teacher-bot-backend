package uz.sevenEdu.teacherBot.aiteacher.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** "AI ustoz" so'rov/javob DTO'lari. Vaqtlar — "Z" bilan tugaydigan ISO instant satrlar (UTC). */
public final class AiTeacherDtos {

    private AiTeacherDtos() {}

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AskRequest {
        private String question;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReportRequest {
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MessageDto {
        private Long id;
        private String question;
        private String answer;
        private String createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HistoryDto {
        private List<MessageDto> items;
        private int remainingToday;
        private int dailyLimit;
        private boolean enabled;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AskResponse {
        private Long id;
        private String question;
        private String answer;
        private String createdAt;
        private int remainingToday;
    }
}
