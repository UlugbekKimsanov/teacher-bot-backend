package uz.sevenEdu.teacherBot.rating.dto;

import lombok.Builder;
import lombok.Data;
import java.util.List;

public class RatingDto {

    @Data @Builder
    public static class AttendanceDto {
        private String courseName;
        private long weeklyMissed;
        private long monthlyMissed;
        private long quarterlyMissed;
    }

    @Data @Builder
    public static class PointsSummary {
        private List<PointEntry> entries;
        private long total;

        @Data @Builder
        public static class PointEntry {
            private String activity;
            private int amount;
            private String createdAt; // ISO datetime — mobil tarixda sana ko'rsatish uchun
        }
    }

    @Data @Builder
    public static class ProgressDto {
        private String courseName;
        private int vocabularyScore;
        private int testScore;
        private int questionsScore;
        private int maxScore;
    }

    @Data @Builder
    public static class CertificateDto {
        private Long id;
        private Long courseId;
        private String courseName;
        private String issuedAt;
    }

    @Data @Builder
    public static class StreakDto {
        private int currentStreak;
        private int longestStreak;
        /** ISO date strings of studied days (last 30) */
        private List<String> studiedDays;
        /** Weekday bitmask [Mon..Sun] — true = studied */
        private List<Boolean> weekDays;
    }

    @Data @Builder
    public static class LeaderboardDto {
        private List<LeaderboardEntry> entries;
        private int myRank;

        @Data @Builder
        public static class LeaderboardEntry {
            private int rank;
            private String name;
            private int points;
            private boolean isMe;
            private String avatarInitials;
        }
    }

    @Data @Builder
    public static class DailyGoalsDto {
        private int lessonsGoal;
        private int lessonsDone;
        private int minutesGoal;
        private int minutesDone;
        private int wordsGoal;
        private int wordsDone;
    }

    /** Maqsadlar tarixidagi bir kun. */
    @Data @Builder
    public static class DailyGoalRow {
        private String date; // ISO (yyyy-MM-dd)
        private int minutesDone;
        private int wordsDone;
        private int minutesGoal;
        private int wordsGoal;
        private double percent; // o'sha kungi maqsadga nisbatan (0..100)
    }

    /** Maqsadlar tarixi sahifasi uchun. */
    @Data @Builder
    public static class GoalsHistoryDto {
        private double averagePercent;   // har kungi o'z foizining o'rta arifmetigi
        private DailyGoalsDto today;     // bugungi (jonli) maqsad
        private List<DailyGoalRow> days; // kunlar (bugun + tarix), sana bo'yicha kamayuvchi
    }

    /** Maqsadni o'zgartirish so'rovi. */
    @Data
    public static class UpdateGoalsRequest {
        private int minutesGoal;
        private int wordsGoal;
    }

    /** Kunlik xulosa (bosh sahifa streak bloki): Toshkent kuni bo'yicha kuniga bir marta hisoblanadi. */
    @Data @Builder
    public static class DailySummaryDto {
        private String summaryDate;        // ISO (yyyy-MM-dd), Toshkent kuni
        private int goalAvgPercent;        // oxirgi 30 kun (bugunsiz) maqsad foizi o'rtachasi
        private int minutesAvg;            // kunlik o'rtacha daqiqa
        private int minutesGoal;           // joriy kunlik daqiqa maqsadi
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        private Integer masteryAvgPercent; // yakunlangan darslar o'zlashtirishi; dars yo'q bo'lsa null
        private int daysCounted;
        private int lessonsCounted;
        private String computedAt;         // ISO instant (UTC, ...Z)
    }

    /** Faollik (sarflangan vaqt) so'rovi. */
    @Data
    public static class ActivityRequest {
        private int seconds;
    }
}
