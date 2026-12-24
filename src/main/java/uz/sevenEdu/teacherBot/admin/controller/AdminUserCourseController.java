package uz.sevenEdu.teacherBot.admin.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.admin.dto.UserCourseAdminDto;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.course.entity.Course;
import uz.sevenEdu.teacherBot.course.entity.UserCourse;
import uz.sevenEdu.teacherBot.course.repository.CourseGiftBookRepository;
import uz.sevenEdu.teacherBot.course.repository.CourseRepository;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Foydalanuvchi akkauntiga kurs qo'shish / olib tashlash (admin).
 *
 * Ilovada to'lov oynasi yo'q: kurs ilovadan tashqarida sotib olingach admin uni o'quvchining
 * akkauntiga qo'shadi. Yozuv to'lov orqali yozilish bilan bir xil ({@code user_courses}) —
 * premium kursning barcha darslari ochiladi (qoida: {@code LessonAccessService}) va kursga
 * biriktirilgan sovg'a kitoblar beriladi. Olib tashlanganda dars progressi va berilgan kitoblar
 * saqlanib qoladi — kurs qayta qo'shilsa o'quvchi to'xtagan joyidan davom etadi.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminUserCourseController {

    private final UserRepository userRepository;
    private final CourseRepository courseRepository;
    private final UserCourseRepository userCourseRepository;
    private final CourseGiftBookRepository courseGiftBookRepository;
    private final DatabaseClient databaseClient;

    /**
     * Har bir foydalanuvchidagi premium kurslar soni (Foydalanuvchilar jadvali ustuni uchun).
     * Javob data: { "userId": soni } — premium kursi yo'qlar ro'yxatda bo'lmaydi.
     * Bo'sh is_premium premium hisoblanadi (LessonAccessService bilan bir xil).
     */
    @GetMapping("/users/premium-course-counts")
    public Mono<ApiResponse<Map<Long, Long>>> premiumCourseCounts(Authentication auth) {
        return requireAdmin(auth).then(Mono.defer(() -> databaseClient.sql(
                        "SELECT uc.user_id, COUNT(*) AS cnt FROM user_courses uc "
                                + "JOIN courses c ON c.id = uc.course_id "
                                + "WHERE c.is_premium IS DISTINCT FROM FALSE GROUP BY uc.user_id")
                .map((row, meta) -> Map.entry(row.get("user_id", Long.class), row.get("cnt", Long.class)))
                .all()
                .collect(HashMap<Long, Long>::new, (m, e) -> m.put(e.getKey(), e.getValue()))
                .map(m -> ApiResponse.ok((Map<Long, Long>) m))));
    }

    /** Foydalanuvchi akkauntidagi kurslar (oxirgi qo'shilgani birinchi). */
    @GetMapping("/users/{userId}/courses")
    public Mono<ApiResponse<List<UserCourseAdminDto>>> list(Authentication auth, @PathVariable Long userId) {
        return requireAdmin(auth).then(Mono.defer(() -> userCourseRepository.findByUserId(userId)
                .collectList()
                .flatMap(rows -> rows.isEmpty()
                        ? Mono.just(List.<UserCourseAdminDto>of())
                        : courseRepository.findAllById(rows.stream().map(UserCourse::getCourseId).toList())
                                .collectMap(Course::getId)
                                .map(courses -> rows.stream()
                                        .sorted(Comparator.comparing(UserCourse::getCreatedAt,
                                                Comparator.nullsLast(Comparator.reverseOrder())))
                                        .map(uc -> toDto(uc, courses.get(uc.getCourseId())))
                                        .toList()))
                .map(ApiResponse::ok)));
    }

    /** Kursni foydalanuvchi akkauntiga qo'shadi. Javob data: { "added": false } — kurs avvaldan bor edi. */
    @PostMapping("/users/{userId}/courses/{courseId}")
    public Mono<ApiResponse<Map<String, Boolean>>> grant(Authentication auth,
                                                         @PathVariable Long userId,
                                                         @PathVariable Long courseId) {
        return requireAdmin(auth).flatMap(adminId -> Mono.zip(
                        userRepository.findById(userId)
                                .switchIfEmpty(Mono.error(new NotFoundException("Foydalanuvchi topilmadi"))),
                        courseRepository.findById(courseId)
                                .switchIfEmpty(Mono.error(new NotFoundException("Kurs topilmadi"))))
                .flatMap(found -> {
                    if (GuestUtil.isGuest(userId) || Boolean.TRUE.equals(found.getT1().getIsGuest())) {
                        return Mono.<Boolean>error(new BadRequestException("Mehmon akkauntiga kurs qo'shib bo'lmaydi"));
                    }
                    return userCourseRepository.existsByUserIdAndCourseId(userId, courseId)
                            .flatMap(exists -> exists ? Mono.just(false) : insert(userId, courseId))
                            .doOnNext(added -> {
                                if (added) {
                                    log.info("Admin {} {}-kursni {}-foydalanuvchi akkauntiga qo'shdi",
                                            adminId, courseId, userId);
                                }
                            });
                })
                .map(added -> ApiResponse.ok(
                        added ? "Kurs qo'shildi" : "Bu kurs foydalanuvchida allaqachon bor",
                        Map.of("added", added))));
    }

    /** Kursni foydalanuvchi akkauntidan olib tashlaydi (dars progressi va berilgan kitoblar saqlanadi). */
    @DeleteMapping("/users/{userId}/courses/{courseId}")
    public Mono<ApiResponse<Void>> revoke(Authentication auth,
                                          @PathVariable Long userId,
                                          @PathVariable Long courseId) {
        return requireAdmin(auth).flatMap(adminId -> userCourseRepository.findByUserIdAndCourseId(userId, courseId)
                .switchIfEmpty(Mono.error(new NotFoundException("Bu kurs foydalanuvchi akkauntida yo'q")))
                .flatMap(uc -> userCourseRepository.delete(uc)
                        .doOnSuccess(v -> log.info("Admin {} {}-kursni {}-foydalanuvchi akkauntidan olib tashladi",
                                adminId, courseId, userId)))
                .then(Mono.just(ApiResponse.ok("Kurs olib tashlandi", (Void) null))));
    }

    private Mono<Boolean> insert(Long userId, Long courseId) {
        return userCourseRepository.save(UserCourse.builder()
                        .userId(userId)
                        .courseId(courseId)
                        .progress(BigDecimal.ZERO)
                        .createdAt(LocalDateTime.now())
                        .build())
                // Sovg'a kitoblar — xato bo'lsa kurs qo'shilishi buzilmaydi
                .then(courseGiftBookRepository.grantCourseGiftsToUser(userId, courseId)
                        .doOnError(e -> log.error("Sovg'a kitoblarni berib bo'lmadi: userId={}, courseId={}",
                                userId, courseId, e))
                        .onErrorResume(e -> Mono.empty()))
                .thenReturn(true)
                // Parallel so'rov allaqachon qo'shgan bo'lsa (UNIQUE(user_id, course_id)) — xato emas
                .onErrorResume(DataIntegrityViolationException.class, e -> Mono.just(false));
    }

    private static UserCourseAdminDto toDto(UserCourse uc, Course course) {
        return UserCourseAdminDto.builder()
                .courseId(uc.getCourseId())
                .name(course != null ? course.getName() : null)
                .languageId(course != null ? course.getLanguageId() : null)
                .isPremium(course == null || !Boolean.FALSE.equals(course.getIsPremium()))
                .price(course != null ? course.getPrice() : null)
                .enrolledAt(uc.getCreatedAt())
                .build();
    }

    /** Faqat ADMIN (boshqa admin endpointlari bilan bir xil); admin ID'sini qaytaradi (log uchun). */
    private Mono<Long> requireAdmin(Authentication auth) {
        if (auth == null) return Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi"));
        Long adminId = (Long) auth.getPrincipal();
        return userRepository.findById(adminId)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi")))
                .flatMap(user -> user.getRole() != UserRole.ADMIN
                        ? Mono.<Long>error(new ForbiddenException("Faqat admin uchun"))
                        : Mono.just(adminId));
    }
}
