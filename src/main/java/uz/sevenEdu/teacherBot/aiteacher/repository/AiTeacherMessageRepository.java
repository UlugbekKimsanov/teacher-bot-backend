package uz.sevenEdu.teacherBot.aiteacher.repository;

import io.r2dbc.spi.Row;
import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.aiteacher.entity.AiTeacherMessage;

import java.time.OffsetDateTime;

/**
 * ai_teacher_message jadvali. TIMESTAMPTZ ustuni drayver orqali to'g'ridan-to'g'ri
 * OffsetDateTime sifatida o'qilishi/yozilishi uchun DatabaseClient ishlatiladi.
 */
@Repository
@RequiredArgsConstructor
public class AiTeacherMessageRepository {

    private static final String COLUMNS =
            "id, user_id, lesson_id, question, answer, reported, report_reason, created_at";

    private final DatabaseClient databaseClient;

    /** Yangi savol-javobni saqlaydi; id va created_at bazadan qaytadi. */
    public Mono<AiTeacherMessage> insert(Long userId, Long lessonId, String question, String answer) {
        return databaseClient.sql("INSERT INTO ai_teacher_message (user_id, lesson_id, question, answer) " +
                        "VALUES (:uid, :lid, :q, :a) RETURNING " + COLUMNS)
                .bind("uid", userId)
                .bind("lid", lessonId)
                .bind("q", question)
                .bind("a", answer)
                .map((row, meta) -> map(row))
                .one();
    }

    /** Foydalanuvchining shu darsdagi oxirgi {@code limit} ta xabari — YANGIDAN ESKIGA tartibda. */
    public Flux<AiTeacherMessage> findLatest(Long userId, Long lessonId, int limit) {
        return databaseClient.sql("SELECT " + COLUMNS + " FROM ai_teacher_message " +
                        "WHERE user_id = :uid AND lesson_id = :lid " +
                        "ORDER BY created_at DESC, id DESC LIMIT :lim")
                .bind("uid", userId)
                .bind("lid", lessonId)
                .bind("lim", limit)
                .map((row, meta) -> map(row))
                .all();
    }

    /** Foydalanuvchining {@code since} dan keyingi (barcha darslar bo'yicha) savollari soni. */
    public Mono<Long> countSince(Long userId, OffsetDateTime since) {
        return databaseClient.sql("SELECT COUNT(*) AS cnt FROM ai_teacher_message " +
                        "WHERE user_id = :uid AND created_at >= :since")
                .bind("uid", userId)
                .bind("since", since)
                .map((row, meta) -> {
                    Number n = row.get("cnt", Number.class);
                    return n == null ? 0L : n.longValue();
                })
                .one()
                .defaultIfEmpty(0L);
    }

    /** Faqat o'z xabarini belgilaydi. Natija — yangilangan qatorlar soni (0 — topilmadi). */
    public Mono<Long> markReported(Long id, Long userId, String reason) {
        DatabaseClient.GenericExecuteSpec spec = databaseClient.sql(
                        "UPDATE ai_teacher_message SET reported = TRUE, report_reason = :reason " +
                        "WHERE id = :id AND user_id = :uid")
                .bind("id", id)
                .bind("uid", userId);
        spec = reason == null ? spec.bindNull("reason", String.class) : spec.bind("reason", reason);
        return spec.fetch().rowsUpdated();
    }

    private static AiTeacherMessage map(Row row) {
        return AiTeacherMessage.builder()
                .id(row.get("id", Long.class))
                .userId(row.get("user_id", Long.class))
                .lessonId(row.get("lesson_id", Long.class))
                .question(row.get("question", String.class))
                .answer(row.get("answer", String.class))
                .reported(row.get("reported", Boolean.class))
                .reportReason(row.get("report_reason", String.class))
                .createdAt(row.get("created_at", OffsetDateTime.class))
                .build();
    }
}
