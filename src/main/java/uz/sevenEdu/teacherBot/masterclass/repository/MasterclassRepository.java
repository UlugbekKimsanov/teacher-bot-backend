package uz.sevenEdu.teacherBot.masterclass.repository;

import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.masterclass.entity.Masterclass;

import java.time.LocalDateTime;

public interface MasterclassRepository extends ReactiveCrudRepository<Masterclass, Long> {

    /** LIVE avval, so'ng SCHEDULED (scheduled_at bo'yicha o'suvchi). */
    @Query("""
            SELECT * FROM masterclasses
            WHERE status IN ('LIVE', 'SCHEDULED')
            ORDER BY CASE WHEN status = 'LIVE' THEN 0 ELSE 1 END, scheduled_at ASC, id ASC
            """)
    Flux<Masterclass> findUpcoming();

    @Query("""
            SELECT * FROM masterclasses
            WHERE status = 'ENDED'
            ORDER BY ended_at DESC NULLS LAST, id DESC
            LIMIT :limit
            """)
    Flux<Masterclass> findEnded(int limit);

    @Query("""
            SELECT * FROM masterclasses
            WHERE status IN ('LIVE', 'SCHEDULED') AND teacher_id = :teacherId
            ORDER BY CASE WHEN status = 'LIVE' THEN 0 ELSE 1 END, scheduled_at ASC, id ASC
            """)
    Flux<Masterclass> findUpcomingByTeacher(Long teacherId);

    @Query("""
            SELECT * FROM masterclasses
            WHERE status = 'ENDED' AND teacher_id = :teacherId
            ORDER BY ended_at DESC NULLS LAST, id DESC
            LIMIT :limit
            """)
    Flux<Masterclass> findEndedByTeacher(Long teacherId, int limit);

    /** SCHEDULED → LIVE (atomar; poyga holatida faqat bittasi o'tadi). */
    @Modifying
    @Query("""
            UPDATE masterclasses
            SET status = 'LIVE', started_at = :now, room_url = :roomUrl, host_joined_at = NULL, updated_at = :now
            WHERE id = :id AND status = 'SCHEDULED'
            """)
    Mono<Integer> markLive(Long id, String roomUrl, LocalDateTime now);

    /** LIVE → ENDED (atomar). */
    @Modifying
    @Query("""
            UPDATE masterclasses
            SET status = 'ENDED', ended_at = :now, updated_at = :now
            WHERE id = :id AND status = 'LIVE'
            """)
    Mono<Integer> markEnded(Long id, LocalDateTime now);

    /** SCHEDULED → CANCELLED (atomar). */
    @Modifying
    @Query("""
            UPDATE masterclasses
            SET status = 'CANCELLED', updated_at = :now
            WHERE id = :id AND status = 'SCHEDULED'
            """)
    Mono<Integer> markCancelled(Long id, LocalDateTime now);

    /** Moderator birinchi kirganda (faqat bir marta yoziladi). */
    @Modifying
    @Query("""
            UPDATE masterclasses
            SET host_joined_at = :now
            WHERE id = :id AND host_joined_at IS NULL
            """)
    Mono<Integer> markHostJoined(Long id, LocalDateTime now);
}
