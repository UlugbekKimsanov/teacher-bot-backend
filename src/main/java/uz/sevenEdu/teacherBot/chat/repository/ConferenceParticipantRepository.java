package uz.sevenEdu.teacherBot.chat.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Konferensiyaga qo'shilgan o'quvchilar (conference_participants). Kompozit kalit bo'lgani
 * uchun ReactiveCrudRepository o'rniga DatabaseClient ishlatiladi.
 */
@Repository
@RequiredArgsConstructor
public class ConferenceParticipantRepository {

    private final DatabaseClient databaseClient;

    /** Bitta qatnashuvchi: userId, ism-familiya va birinchi qo'shilgan vaqt. */
    public record Participant(Long userId, String firstName, String lastName, LocalDateTime joinedAt) {}

    /** Qatnashuvni yozadi; qayta qo'shilsa ham bitta qator qoladi (birinchi joined_at saqlanadi). */
    public Mono<Void> addParticipant(Long messageId, Long userId) {
        return databaseClient.sql("INSERT INTO conference_participants (message_id, user_id, joined_at) " +
                        "VALUES (:messageId, :userId, NOW()) ON CONFLICT (message_id, user_id) DO NOTHING")
                .bind("messageId", messageId)
                .bind("userId", userId)
                .then();
    }

    /** Bitta konferensiya qatnashchilari soni. */
    public Mono<Integer> countByMessageId(Long messageId) {
        return databaseClient.sql("SELECT COUNT(*) AS cnt FROM conference_participants WHERE message_id = :messageId")
                .bind("messageId", messageId)
                .map((row, meta) -> {
                    Number n = row.get("cnt", Number.class);
                    return n == null ? 0 : n.intValue();
                })
                .one()
                .defaultIfEmpty(0);
    }

    /** Bir nechta konferensiya uchun soni — bitta guruhlangan so'rov (N+1 emas). */
    public Mono<Map<Long, Integer>> countByMessageIds(Collection<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) return Mono.just(new HashMap<>());
        return databaseClient.sql("SELECT message_id, COUNT(*) AS cnt FROM conference_participants " +
                        "WHERE message_id = ANY(:ids) GROUP BY message_id")
                .bind("ids", messageIds.toArray(new Long[0]))
                .map((row, meta) -> {
                    Long id = row.get("message_id", Long.class);
                    Number n = row.get("cnt", Number.class);
                    return Map.entry(id, n == null ? 0 : n.intValue());
                })
                .all()
                .collectMap(Map.Entry::getKey, Map.Entry::getValue, HashMap::new);
    }

    /** Konferensiya qatnashchilari — qo'shilgan vaqt bo'yicha tartiblangan. */
    public Flux<Participant> findByMessageId(Long messageId) {
        return databaseClient.sql("SELECT cp.user_id, cp.joined_at, u.first_name, u.last_name " +
                        "FROM conference_participants cp JOIN users u ON u.id = cp.user_id " +
                        "WHERE cp.message_id = :messageId ORDER BY cp.joined_at ASC, cp.user_id ASC")
                .bind("messageId", messageId)
                .map((row, meta) -> new Participant(
                        row.get("user_id", Long.class),
                        row.get("first_name", String.class),
                        row.get("last_name", String.class),
                        row.get("joined_at", LocalDateTime.class)))
                .all();
    }
}
