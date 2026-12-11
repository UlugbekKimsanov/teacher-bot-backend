package uz.sevenEdu.teacherBot.chat.repository;

import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.chat.entity.CourseChatSettings;

/**
 * PK = course_id (tashqi kalit), shuning uchun save() o'rniga upsert so'rovlari ishlatiladi
 * (save() id bor bo'lsa INSERT o'rniga UPDATE qilardi).
 */
public interface CourseChatSettingsRepository extends ReactiveCrudRepository<CourseChatSettings, Long> {

    @Modifying
    @Query("INSERT INTO course_chat_settings (course_id, avatar_image, updated_at) VALUES (:courseId, :path, NOW()) " +
            "ON CONFLICT (course_id) DO UPDATE SET avatar_image = EXCLUDED.avatar_image, updated_at = NOW()")
    Mono<Integer> upsertAvatar(Long courseId, String path);

    @Modifying
    @Query("INSERT INTO course_chat_settings (course_id, background_image, updated_at) VALUES (:courseId, :path, NOW()) " +
            "ON CONFLICT (course_id) DO UPDATE SET background_image = EXCLUDED.background_image, updated_at = NOW()")
    Mono<Integer> upsertBackground(Long courseId, String path);

    @Modifying
    @Query("UPDATE course_chat_settings SET avatar_image = NULL, updated_at = NOW() WHERE course_id = :courseId")
    Mono<Integer> clearAvatar(Long courseId);

    @Modifying
    @Query("UPDATE course_chat_settings SET background_image = NULL, updated_at = NOW() WHERE course_id = :courseId")
    Mono<Integer> clearBackground(Long courseId);
}
