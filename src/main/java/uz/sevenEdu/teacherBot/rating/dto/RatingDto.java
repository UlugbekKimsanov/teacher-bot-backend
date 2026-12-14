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
        /** Cheat kunlar (oxirgi 60 kun, ISO): haftasiga bitta o'tkazib yuborilgan kun streakni uzmaydi. */
        private List<String> cheatDays;
    }

    /** GET /rating/leaderboard?month=YYYY-MM&courseId= — oylik umumiy yoki kurs reytingi. */
    @Data @Builder
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public static class LeaderboardDto {
        private List<LeaderboardEntry> entries; // top-50
        private int myRank;                     // 0 — shu oyda (kursda) ball yo'q / reytingda emas
        private long myPoints;
        private String month;                   // YYYY-MM (Toshkent oyi)
        private Long courseId;                  // null — umumiy reyting
        private long totalParticipants;         // davrda >0 ball to'plagan o'quvchilar soni

        @Data @Builder
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        public static class LeaderboardEntry {
            private int rank;
            private String name;
            private int points;
            @com.fasterxml.jackson.annotation.JsonProperty("isMe")
            private boolean isMe;
            private String avatarInitials;
            private String avatarUrl;           // public URL ("/files/...") yoki null
        }
    }

    /** GET /rating/leaderboard/courses — reyting tablari uchun yozilgan kurslar. */
    @Data @Builder
    public static class LeaderboardCourseDto {
        private Long courseId;
        private String name;
        private String languageFlag;
        private String languageName;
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

    /** GET /rating/daily-summary/details — bosh sahifa halqalari ortidagi tafsilot (saqlanmaydi). */
    @Data @Builder
    public static class DailySummaryDetailsDto {
        private String windowFrom;          // ISO sana (oyna boshi, ro'yxatdan o'tgan kun bilan kesilgan)
        private String windowTo;            // ISO sana (kecha)
        private int daysCounted;
        private int minutesGoal;
        private int wordsGoal;
        private int goalAvgPercent;
        private int totalMinutes;
        private int minutesAvg;
        private int cheatDaysCount;         // o'rtachalardan chiqarilgan cheat kunlar soni
        private List<Day> days;             // oynadagi har kun, o'sish tartibida
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        private Integer masteryAvgPercent;
        private boolean masteryFromAllTime;
        private int lessonsCounted;
        private List<Lesson> lessons;       // yakunlangan darslar, eng yangisi birinchi (max 100)

        @Data @Builder
        public static class Day {
            private String date;
            private int goalPercent;
            private int minutes;
            private int words;
            private int minutesGoal;
            private int wordsGoal;
            private boolean cheatDay;       // haftaning birinchi 0 daqiqali kuni — o'rtachaga kirmaydi
        }

        @Data @Builder
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        public static class Lesson {
            private Long lessonId;
            private String lessonTitle;
            private Integer lessonOrder;
            private String courseName;
            private String languageFlag;
            private String completedAt;     // ISO instant (...Z) yoki null
            private int masteryPercent;
            private boolean inAverage;
            private List<Section> sections; // faqat darsda mavjud (majburiy) bo'limlar
        }

        @Data @Builder
        public static class Section {
            private String type;            // vocab | test | exercise
            private int score;              // 0-100, null = 0
        }
    }

    /** GET /rating/daily-summary/month — oylik maqsad kalendari. */
    @Data @Builder
    public static class DailySummaryMonthDto {
        private String month;               // YYYY-MM
        private String minMonth;            // ro'yxatdan o'tgan oy (mehmon — joriy)
        private String maxMonth;            // joriy oy (Toshkent)
        private int minutesGoal;
        private int wordsGoal;
        private List<Day> days;             // oyning har bir kuni
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        private Integer avgPercent;         // o'tgan, cheat/ro'yxatdan oldingi bo'lmagan kunlar; yo'q bo'lsa null
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        private BestDay bestDay;            // eng yuqori foizli kun; hammasi 0 bo'lsa null
        private int cheatDaysCount;
        private int currentStreak;          // RatingService.getStreak bilan bir xil (mehmon — 0)
        private int longestStreak;

        @Data @Builder
        public static class Day {
            private String date;
            private int goalPercent;
            private int minutes;
            private int words;
            private int minutesGoal;
            private int wordsGoal;
            private boolean cheatDay;
            private boolean today;
            private boolean future;
            private boolean beforeStart;
            private boolean attended;       // shu sanada attendance yozuvi bor (kelajak/ro'yxatdan oldin — false)
        }

        @Data @Builder
        public static class BestDay {
            private String date;
            private int percent;
        }
    }

    /** Faollik (sarflangan vaqt) so'rovi. */
    @Data
    public static class ActivityRequest {
        private int seconds;
    }
}
