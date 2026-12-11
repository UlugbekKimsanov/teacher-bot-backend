package uz.sevenEdu.teacherBot.masterclass.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;

/** masterclass_subscriptions jadvali (DatabaseClient — atomar "uzaytirish" INSERT ... SELECT uchun). */
@Repository
@RequiredArgsConstructor
public class MasterclassSubscriptionRepository {

    private final DatabaseClient databaseClient;

    public record Row(Long id, Long userId, String firstName, String lastName, String phone, String email,
                      LocalDateTime startsAt, LocalDateTime expiresAt, String source, String orderRef,
                      LocalDateTime createdAt) {}

    private static final String SELECT = "SELECT s.id, s.user_id, s.starts_at, s.expires_at, s.source, s.order_ref, "
            + "s.created_at, u.first_name, u.last_name, u.phone, u.email "
            + "FROM masterclass_subscriptions s LEFT JOIN users u ON u.id = s.user_id ";

    /** Foydalanuvchining eng kech tugaydigan FAOL obunasi muddati (yo'q bo'lsa bo'sh). */
    public Mono<LocalDateTime> activeUntil(Long userId, LocalDateTime now) {
        return databaseClient.sql("SELECT MAX(expires_at) AS until FROM masterclass_subscriptions "
                        + "WHERE user_id = :uid AND expires_at > :now")
                .bind("uid", userId)
                .bind("now", now)
                .map((row, meta) -> java.util.Optional.ofNullable(row.get("until", LocalDateTime.class)))
                .one()
                .flatMap(opt -> opt.map(Mono::just).orElseGet(Mono::empty));
    }

    /**
     * Obuna qo'shadi/uzaytiradi: starts_at = max(now, foydalanuvchining oxirgi expires_at),
     * expires_at = starts_at + days. orderRef berilsa va shu buyurtma uchun yozuv bor bo'lsa —
     * hech narsa qilmaydi (webhook takrori). Yangi yozuv id'si yoki bo'sh Mono qaytaradi.
     */
    public Mono<Long> extend(Long userId, int days, String source, String orderRef, Long createdBy,
                             LocalDateTime now) {
        String sql = "INSERT INTO masterclass_subscriptions "
                + "(user_id, starts_at, expires_at, source, order_ref, created_by, created_at) "
                + "SELECT :uid, b.st, b.st + make_interval(days => :days), :source, :ref, :by, :now "
                + "FROM (SELECT GREATEST(CAST(:now AS TIMESTAMP), COALESCE((SELECT MAX(expires_at) "
                + "      FROM masterclass_subscriptions WHERE user_id = :uid), CAST(:now AS TIMESTAMP))) AS st) b "
                + "ON CONFLICT (order_ref) WHERE order_ref IS NOT NULL DO NOTHING "
                + "RETURNING id";
        DatabaseClient.GenericExecuteSpec spec = databaseClient.sql(sql)
                .bind("uid", userId)
                .bind("days", days)
                .bind("source", source)
                .bind("now", now);
        spec = orderRef == null ? spec.bindNull("ref", String.class) : spec.bind("ref", orderRef);
        spec = createdBy == null ? spec.bindNull("by", Long.class) : spec.bind("by", createdBy);
        return spec.map((row, meta) -> row.get("id", Long.class)).first();
    }

    /** Buyurtma bo'yicha obunani to'xtatadi (pul qaytarilganda): expires_at = min(expires_at, now). */
    public Mono<Long> expireByOrderRef(String orderRef, LocalDateTime now) {
        return databaseClient.sql("UPDATE masterclass_subscriptions SET expires_at = LEAST(expires_at, :now) "
                        + "WHERE order_ref = :ref")
                .bind("ref", orderRef)
                .bind("now", now)
                .fetch().rowsUpdated();
    }

    /** Bitta obunani to'xtatadi (admin). Yozuv topilmasa 0. */
    public Mono<Long> expireById(Long id, LocalDateTime now) {
        return databaseClient.sql("UPDATE masterclass_subscriptions SET expires_at = LEAST(expires_at, :now) "
                        + "WHERE id = :id")
                .bind("id", id)
                .bind("now", now)
                .fetch().rowsUpdated();
    }

    public Mono<Row> findById(Long id) {
        return databaseClient.sql(SELECT + "WHERE s.id = :id")
                .bind("id", id)
                .map((row, meta) -> mapRow(row))
                .one();
    }

    public Flux<Row> findLatest(int limit) {
        return databaseClient.sql(SELECT + "ORDER BY s.created_at DESC, s.id DESC LIMIT :limit")
                .bind("limit", limit)
                .map((row, meta) -> mapRow(row))
                .all();
    }

    private static Row mapRow(io.r2dbc.spi.Row row) {
        return new Row(
                row.get("id", Long.class),
                row.get("user_id", Long.class),
                row.get("first_name", String.class),
                row.get("last_name", String.class),
                row.get("phone", String.class),
                row.get("email", String.class),
                row.get("starts_at", LocalDateTime.class),
                row.get("expires_at", LocalDateTime.class),
                row.get("source", String.class),
                row.get("order_ref", String.class),
                row.get("created_at", LocalDateTime.class));
    }
}
