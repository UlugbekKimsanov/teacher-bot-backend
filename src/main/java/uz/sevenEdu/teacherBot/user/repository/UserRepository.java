package uz.sevenEdu.teacherBot.user.repository;

import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;

public interface UserRepository extends ReactiveCrudRepository<BaseUser, Long> {
    Mono<BaseUser> findByPhone(String phone);
    Mono<BaseUser> findByEmail(String email);
    Mono<BaseUser> findByGoogleSubject(String googleSubject);
    Mono<Boolean> existsByPhone(String phone);
    Mono<Boolean> existsByEmail(String email);

    @Query("SELECT * FROM users WHERE LOWER(email) = LOWER(:email) LIMIT 1")
    Mono<BaseUser> findByEmailIgnoreCase(String email);

    /** Supports both canonical and legacy formatted phone values. */
    @Query("""
            SELECT * FROM users
            WHERE regexp_replace(COALESCE(phone, ''), '[^0-9]', '', 'g') = :phoneDigits
            LIMIT 1
            """)
    Mono<BaseUser> findByPhoneDigits(String phoneDigits);

    @Query("""
            SELECT EXISTS(
                SELECT 1 FROM users
                WHERE regexp_replace(COALESCE(phone, ''), '[^0-9]', '', 'g') = :phoneDigits
            )
            """)
    Mono<Boolean> existsByPhoneDigits(String phoneDigits);

    @Query("SELECT * FROM users WHERE role = :role")
    Flux<BaseUser> findByRole(String role);

    /** Telegram bot ulangan foydalanuvchilar — butun jadvalni o'qimasdan */
    @Query("SELECT * FROM users WHERE telegram_chat_id IS NOT NULL")
    Flux<BaseUser> findAllWithTelegramChatId();

    /** Telegram Mini App: initData.user.id bo'yicha bog'langan foydalanuvchi */
    @Query("SELECT * FROM users WHERE telegram_user_id = :telegramUserId LIMIT 1")
    Mono<BaseUser> findByTelegramUserId(Long telegramUserId);

    /** Telegram akkauntini boshqa foydalanuvchilardan uzish (bitta Telegram — bitta OAZIS akkaunt) */
    @Modifying
    @Query("UPDATE users SET telegram_user_id = NULL WHERE telegram_user_id = :telegramUserId AND id <> :exceptUserId")
    Mono<Integer> clearTelegramUserIdExcept(Long telegramUserId, Long exceptUserId);

    /** Joriy foydalanuvchiga Telegram user ID ni yozish (faqat shu ustun) */
    @Modifying
    @Query("UPDATE users SET telegram_user_id = :telegramUserId WHERE id = :userId")
    Mono<Integer> setTelegramUserId(Long userId, Long telegramUserId);

    /** Statistika uchun — mehmonsiz o'quvchilar soni */
    @Query("SELECT COUNT(*) FROM users WHERE role = 'STUDENT' AND (is_guest IS NULL OR is_guest = false)")
    Mono<Long> countRealStudents();

    /** "Barchaga" — o'quvchi va o'qituvchilar (adminlardan tashqari) */
    @Query("SELECT * FROM users WHERE role IN ('STUDENT', 'TEACHER')")
    Flux<BaseUser> findStudentsAndTeachers();

    /** Faollikni belgilash — kuniga bir marta yetarli (oxirgi faollik bugun emas bo'lsa) */
    @Modifying
    @Query("UPDATE users SET last_active_at = now() WHERE id = :id AND (last_active_at IS NULL OR last_active_at < CURRENT_DATE)")
    Mono<Integer> touchLastActive(Long id);

    /** Dashboard "so'nggi faoliyat" uchun — eng oxirgi ro'yxatdan o'tganlar (mehmonsiz) */
    @Query("SELECT * FROM users WHERE role = :role AND (is_guest IS NULL OR is_guest = false) ORDER BY created_at DESC NULLS LAST LIMIT 6")
    Flux<BaseUser> findRecentByRole(String role);

    /** isDefault=false admin uchun: faqat TEACHER va STUDENT */
    @Query("SELECT * FROM users WHERE role IN ('TEACHER', 'STUDENT')")
    Flux<BaseUser> findTeachersAndStudents();

    /** isDefault=false admin uchun: rol filtri bilan (faqat TEACHER yoki STUDENT) */
    @Query("SELECT * FROM users WHERE role = :role AND role IN ('TEACHER', 'STUDENT')")
    Flux<BaseUser> findTeachersAndStudentsByRole(String role);

    /** isDefault=true admin uchun: o'zidan tashqari hammani */
    @Query("SELECT * FROM users WHERE id != :excludeId")
    Flux<BaseUser> findAllExcept(Long excludeId);

    /** isDefault=true admin uchun: rol filtri + o'zidan tashqari */
    @Query("SELECT * FROM users WHERE role = :role AND id != :excludeId")
    Flux<BaseUser> findByRoleExcept(String role, Long excludeId);
}
