package uz.sevenEdu.teacherBot.masterclass.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Masterklass eslatmalari (masterclass_reminders) va qatnashchilari (masterclass_participants).
 * Kompozit kalit bo'lgani uchun DatabaseClient ishlatiladi.
 */
@Repository
@RequiredArgsConstructor
public class MasterclassMemberRepository {

    private final DatabaseClient databaseClient;

    public record Participant(Long userId, String firstName, String lastName, String avatarUrl,
                              LocalDateTime joinedAt) {}

    // ── Eslatmalar ──────────────────────────────────────────

    public Mono<Void> addReminder(Long masterclassId, Long userId) {
        return databaseClient.sql("INSERT INTO masterclass_reminders (masterclass_id, user_id, created_at) " +
                        "VALUES (:mid, :uid, NOW()) ON CONFLICT (masterclass_id, user_id) DO NOTHING")
                .bind("mid", masterclassId)
                .bind("uid", userId)
                .then();
    }

    public Mono<Void> removeReminder(Long masterclassId, Long userId) {
        return databaseClient.sql("DELETE FROM masterclass_reminders WHERE masterclass_id = :mid AND user_id = :uid")
                .bind("mid", masterclassId)
                .bind("uid", userId)
                .then();
    }

    /** Berilgan masterklasslardan foydalanuvchi eslatma qo'yganlari. */
    public Mono<Set<Long>> remindedIds(Long userId, Collection<Long> masterclassIds) {
        if (userId == null || masterclassIds == null || masterclassIds.isEmpty()) return Mono.just(new HashSet<>());
        return databaseClient.sql("SELECT masterclass_id FROM masterclass_reminders " +
                        "WHERE user_id = :uid AND masterclass_id = ANY(:ids)")
                .bind("uid", userId)
                .bind("ids", masterclassIds.toArray(new Long[0]))
                .map((row, meta) -> row.get("masterclass_id", Long.class))
                .all()
                .collect(HashSet::new, Set::add);
    }

    public Mono<Map<Long, Integer>> reminderCounts(Collection<Long> masterclassIds) {
        return counts("masterclass_reminders", masterclassIds);
    }

    /** Eslatma qo'ygan va push tokeni bor foydalanuvchilar tokenlari. */
    public Flux<String> reminderTokens(Long masterclassId) {
        return databaseClient.sql("SELECT DISTINCT u.fcm_token FROM masterclass_reminders r " +
                        "JOIN users u ON u.id = r.user_id " +
                        "WHERE r.masterclass_id = :mid AND u.fcm_token IS NOT NULL AND u.fcm_token <> ''")
                .bind("mid", masterclassId)
                .map((row, meta) -> row.get("fcm_token", String.class))
                .all();
    }

    // ── Qatnashchilar ───────────────────────────────────────

    /** Qatnashuvni yozadi; qayta qo'shilsa ham bitta qator qoladi (birinchi joined_at saqlanadi). */
    public Mono<Void> addParticipant(Long masterclassId, Long userId) {
        return databaseClient.sql("INSERT INTO masterclass_participants (masterclass_id, user_id, joined_at) " +
                        "VALUES (:mid, :uid, NOW()) ON CONFLICT (masterclass_id, user_id) DO NOTHING")
                .bind("mid", masterclassId)
                .bind("uid", userId)
                .then();
    }

    public Mono<Map<Long, Integer>> participantCounts(Collection<Long> masterclassIds) {
        return counts("masterclass_participants", masterclassIds);
    }

    public Flux<Participant> findParticipants(Long masterclassId) {
        return databaseClient.sql("SELECT p.user_id, p.joined_at, u.first_name, u.last_name, u.avatar_url " +
                        "FROM masterclass_participants p JOIN users u ON u.id = p.user_id " +
                        "WHERE p.masterclass_id = :mid ORDER BY p.joined_at ASC, p.user_id ASC")
                .bind("mid", masterclassId)
                .map((row, meta) -> new Participant(
                        row.get("user_id", Long.class),
                        row.get("first_name", String.class),
                        row.get("last_name", String.class),
                        row.get("avatar_url", String.class),
                        row.get("joined_at", LocalDateTime.class)))
                .all();
    }

    /** Jadval nomi faqat ichki konstantalardan keladi (foydalanuvchi kiritmasi emas). */
    private Mono<Map<Long, Integer>> counts(String table, Collection<Long> masterclassIds) {
        if (masterclassIds == null || masterclassIds.isEmpty()) return Mono.just(new HashMap<>());
        return databaseClient.sql("SELECT masterclass_id, COUNT(*) AS cnt FROM " + table +
                        " WHERE masterclass_id = ANY(:ids) GROUP BY masterclass_id")
                .bind("ids", masterclassIds.toArray(new Long[0]))
                .map((row, meta) -> {
                    Long id = row.get("masterclass_id", Long.class);
                    Number n = row.get("cnt", Number.class);
                    return Map.entry(id, n == null ? 0 : n.intValue());
                })
                .all()
                .collectMap(Map.Entry::getKey, Map.Entry::getValue, HashMap::new);
    }
}
