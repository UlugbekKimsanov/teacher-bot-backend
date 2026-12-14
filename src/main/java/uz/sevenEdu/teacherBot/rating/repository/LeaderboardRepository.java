package uz.sevenEdu.teacherBot.rating.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;

/**
 * Oylik (umumiy yoki kurs bo'yicha) reyting so'rovlari.
 * Faqat real o'quvchilar (role = STUDENT, mehmon emas) va davrda 0 dan ko'p ball to'plaganlar
 * reytingga kiradi. Tartib: ball kamayishi bo'yicha, teng bo'lsa user id o'sishi bo'yicha.
 * Davr chegaralari points.created_at bilan bir xil vaqt mintaqasida (server — UTC) beriladi.
 */
@Repository
@RequiredArgsConstructor
public class LeaderboardRepository {

    private final DatabaseClient databaseClient;

    public record Row(Long id, String firstName, String lastName, String avatarUrl, long total) {}

    public record MyStanding(long points, long rank, long participants) {}

    public record EnrolledCourse(Long courseId, String name, String languageFlag, String languageName) {}

    /** Reytingga kiruvchi o'quvchilarning davr (va ixtiyoriy kurs) bo'yicha jami ballari. */
    private static final String TOTALS_CTE = """
            WITH totals AS (
                SELECT u.id AS id, SUM(p.amount) AS total
                FROM points p
                JOIN users u ON u.id = p.user_id
                WHERE u.role = 'STUDENT' AND (u.is_guest IS NULL OR u.is_guest = false)
                  AND p.created_at >= :from AND p.created_at < :to
                  AND (:courseId = 0 OR p.course_id = :courseId)
                GROUP BY u.id
                HAVING SUM(p.amount) > 0
            )
            """;

    public Flux<Row> top(LocalDateTime from, LocalDateTime to, Long courseId, int limit) {
        return databaseClient.sql(TOTALS_CTE + """
                        SELECT t.id, u.first_name, u.last_name, u.avatar_url, t.total
                        FROM totals t JOIN users u ON u.id = t.id
                        ORDER BY t.total DESC, t.id ASC
                        LIMIT :lim
                        """)
                .bind("from", from)
                .bind("to", to)
                .bind("courseId", courseId != null ? courseId : 0L)
                .bind("lim", limit)
                .map((row, meta) -> new Row(
                        row.get("id", Long.class),
                        row.get("first_name", String.class),
                        row.get("last_name", String.class),
                        row.get("avatar_url", String.class),
                        toLong(row.get("total", Number.class))))
                .all();
    }

    /** Joriy foydalanuvchining davrdagi balli, o'rni (0 — reytingda emas) va ishtirokchilar soni. */
    public Mono<MyStanding> standing(Long userId, LocalDateTime from, LocalDateTime to, Long courseId) {
        return databaseClient.sql(TOTALS_CTE + """
                        SELECT
                            COALESCE((SELECT total FROM totals WHERE id = :uid), 0) AS my_points,
                            (SELECT COUNT(*) FROM totals) AS participants,
                            CASE WHEN EXISTS (SELECT 1 FROM totals WHERE id = :uid) THEN
                                (SELECT COUNT(*) FROM totals o, totals me
                                 WHERE me.id = :uid
                                   AND (o.total > me.total OR (o.total = me.total AND o.id < me.id))) + 1
                            ELSE 0 END AS my_rank
                        """)
                .bind("from", from)
                .bind("to", to)
                .bind("courseId", courseId != null ? courseId : 0L)
                .bind("uid", userId != null ? userId : 0L)
                .map((row, meta) -> new MyStanding(
                        toLong(row.get("my_points", Number.class)),
                        toLong(row.get("my_rank", Number.class)),
                        toLong(row.get("participants", Number.class))))
                .one()
                .defaultIfEmpty(new MyStanding(0, 0, 0));
    }

    /** Foydalanuvchi yozilgan kurslar (reyting tablari uchun), kurs tartibida. */
    public Flux<EnrolledCourse> enrolledCourses(Long userId) {
        return databaseClient.sql("""
                        SELECT c.id AS course_id, c.name AS name,
                               COALESCE(lg.flag_emoji, c.flag_emoji) AS language_flag,
                               lg.name AS language_name
                        FROM user_courses uc
                        JOIN courses c ON c.id = uc.course_id
                        LEFT JOIN languages lg ON lg.id = c.language_id
                        WHERE uc.user_id = :uid
                        ORDER BY c.order_index NULLS LAST, c.id
                        """)
                .bind("uid", userId)
                .map((row, meta) -> new EnrolledCourse(
                        row.get("course_id", Long.class),
                        row.get("name", String.class),
                        row.get("language_flag", String.class),
                        row.get("language_name", String.class)))
                .all();
    }

    private static long toLong(Number n) {
        return n == null ? 0L : n.longValue();
    }
}
