package uz.sevenEdu.teacherBot.rating.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** user_daily_summary jadvali va kunlik xulosani hisoblash uchun xom ma'lumot so'rovlari. */
@Repository
@RequiredArgsConstructor
public class DailySummaryRepository {

    private final DatabaseClient databaseClient;

    public record SummaryRow(Long userId, LocalDate summaryDate, int goalAvgPercent, int minutesAvg,
                             int minutesGoal, Integer masteryAvgPercent, int daysCounted,
                             int lessonsCounted, LocalDateTime computedAt) {}

    public record UserInfo(LocalDateTime createdAt, boolean guest) {}

    public record DayPercent(LocalDate date, double percent) {}

    public record DaySeconds(LocalDate date, int seconds) {}

    /** Yakunlangan dars: ballar (0-100, null bo'lishi mumkin) + darsda qaysi bo'limlar MAVJUD. */
    public record CompletedLesson(Integer vocabScore, Integer testScore, Integer exerciseScore,
                                  LocalDateTime completedAt,
                                  boolean hasVocab, boolean hasTest, boolean hasExercise) {}

    public Mono<SummaryRow> find(Long userId, LocalDate date) {
        return databaseClient.sql("SELECT user_id, summary_date, goal_avg_percent, minutes_avg, minutes_goal, "
                        + "mastery_avg_percent, days_counted, lessons_counted, computed_at "
                        + "FROM user_daily_summary WHERE user_id = :uid AND summary_date = :d")
                .bind("uid", userId)
                .bind("d", date)
                .map((row, meta) -> new SummaryRow(
                        row.get("user_id", Long.class),
                        row.get("summary_date", LocalDate.class),
                        intOr0(row.get("goal_avg_percent", Integer.class)),
                        intOr0(row.get("minutes_avg", Integer.class)),
                        intOr0(row.get("minutes_goal", Integer.class)),
                        row.get("mastery_avg_percent", Integer.class),
                        intOr0(row.get("days_counted", Integer.class)),
                        intOr0(row.get("lessons_counted", Integer.class)),
                        row.get("computed_at", LocalDateTime.class)))
                .one();
    }

    /** Poyga-xavfsiz: shu kun uchun yozuv bo'lsa hech narsa qilmaydi. computed_at — UTC. */
    public Mono<Long> insertIfAbsent(SummaryRow r) {
        DatabaseClient.GenericExecuteSpec spec = databaseClient.sql("INSERT INTO user_daily_summary "
                        + "(user_id, summary_date, goal_avg_percent, minutes_avg, minutes_goal, "
                        + "mastery_avg_percent, days_counted, lessons_counted, computed_at) "
                        + "VALUES (:uid, :d, :goal, :mins, :mgoal, :mastery, :days, :lessons, "
                        + "(now() AT TIME ZONE 'UTC')) "
                        + "ON CONFLICT (user_id, summary_date) DO NOTHING")
                .bind("uid", r.userId())
                .bind("d", r.summaryDate())
                .bind("goal", r.goalAvgPercent())
                .bind("mins", r.minutesAvg())
                .bind("mgoal", r.minutesGoal())
                .bind("days", r.daysCounted())
                .bind("lessons", r.lessonsCounted());
        spec = r.masteryAvgPercent() == null
                ? spec.bindNull("mastery", Integer.class)
                : spec.bind("mastery", r.masteryAvgPercent());
        return spec.fetch().rowsUpdated();
    }

    public Mono<UserInfo> userInfo(Long userId) {
        return databaseClient.sql("SELECT created_at, is_guest FROM users WHERE id = :uid")
                .bind("uid", userId)
                .map((row, meta) -> new UserInfo(
                        row.get("created_at", LocalDateTime.class),
                        Boolean.TRUE.equals(row.get("is_guest", Boolean.class))))
                .one();
    }

    public Mono<Integer> minutesGoal(Long userId) {
        return databaseClient.sql("SELECT minutes_goal FROM user_goal_settings WHERE user_id = :uid")
                .bind("uid", userId)
                .map((row, meta) -> java.util.Optional.ofNullable(row.get("minutes_goal", Integer.class)))
                .one()
                .flatMap(opt -> opt.map(Mono::just).orElseGet(Mono::empty));
    }

    public Flux<DayPercent> goalHistory(Long userId, LocalDate from, LocalDate to) {
        return databaseClient.sql("SELECT history_date, percent FROM daily_goal_history "
                        + "WHERE user_id = :uid AND history_date BETWEEN :f AND :t")
                .bind("uid", userId)
                .bind("f", from)
                .bind("t", to)
                .map((row, meta) -> {
                    Double p = row.get("percent", Double.class);
                    return new DayPercent(row.get("history_date", LocalDate.class),
                            p != null ? p : 0.0);
                })
                .all();
    }

    public Flux<DaySeconds> activity(Long userId, LocalDate from, LocalDate to) {
        return databaseClient.sql("SELECT activity_date, seconds_spent FROM daily_activity "
                        + "WHERE user_id = :uid AND activity_date BETWEEN :f AND :t")
                .bind("uid", userId)
                .bind("f", from)
                .bind("t", to)
                .map((row, meta) -> new DaySeconds(row.get("activity_date", LocalDate.class),
                        intOr0(row.get("seconds_spent", Integer.class))))
                .all();
    }

    /** Barcha yakunlangan darslar; bo'lim mavjudligi LessonServiceImpl.checkAndComplete bilan bir xil
     *  mezon: vocabulary / questions / exercises jadvallarida shu dars uchun yozuv bor-yo'qligi. */
    public Flux<CompletedLesson> completedLessons(Long userId) {
        return databaseClient.sql("SELECT ul.vocab_score, ul.test_score, ul.exercise_score, ul.completed_at, "
                        + "EXISTS (SELECT 1 FROM vocabulary v WHERE v.lesson_id = ul.lesson_id) AS has_vocab, "
                        + "EXISTS (SELECT 1 FROM questions q JOIN tests t ON q.test_id = t.id WHERE t.lesson_id = ul.lesson_id) AS has_test, "
                        + "EXISTS (SELECT 1 FROM exercises e WHERE e.lesson_id = ul.lesson_id) AS has_exercise "
                        + "FROM user_lessons ul WHERE ul.user_id = :uid AND ul.is_completed = true")
                .bind("uid", userId)
                .map((row, meta) -> new CompletedLesson(
                        row.get("vocab_score", Integer.class),
                        row.get("test_score", Integer.class),
                        row.get("exercise_score", Integer.class),
                        row.get("completed_at", LocalDateTime.class),
                        Boolean.TRUE.equals(row.get("has_vocab", Boolean.class)),
                        Boolean.TRUE.equals(row.get("has_test", Boolean.class)),
                        Boolean.TRUE.equals(row.get("has_exercise", Boolean.class))))
                .all();
    }

    private static int intOr0(Integer v) {
        return v != null ? v : 0;
    }
}
