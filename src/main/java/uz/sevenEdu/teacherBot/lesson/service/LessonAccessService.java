package uz.sevenEdu.teacherBot.lesson.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.course.repository.CourseRepository;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.lesson.entity.Lesson;
import uz.sevenEdu.teacherBot.lesson.repository.LessonRepository;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.util.List;

/**
 * Dars kontentiga kirish qoidasi — yagona manba (dars ro'yxati, dars tafsiloti,
 * topshiriqlar va AI ustoz shu yerdan foydalanadi).
 *
 * <ul>
 *   <li>Bepul (premium bo'lmagan) kurs — barcha darslar ochiq.</li>
 *   <li>Premium kurs — dastlabki {@code app.course.free-lessons} ta dars (standart 3) hammaga
 *       ochiq (mehmon va anonim ham); qolganlari faqat kurs akkauntda bo'lsa
 *       (to'lov yoki admin biriktirgan {@code user_courses} yozuvi).</li>
 *   <li>Ustoz/admin — har doim ochiq.</li>
 * </ul>
 * Ketma-ketlik (oldingi darsni tugatish) bu yerda emas — u faqat ro'yxatdagi qulf belgisi.
 */
@Service
public class LessonAccessService {

    public static final String LOCK_PURCHASE = "PURCHASE";
    public static final String LOCK_PREVIOUS = "PREVIOUS";
    public static final String LOCKED_MESSAGE = "Bu dars kurs akkauntingizga qo'shilgach ochiladi";

    private final CourseRepository courseRepository;
    private final LessonRepository lessonRepository;
    private final UserCourseRepository userCourseRepository;
    private final UserRepository userRepository;
    private final int freeLessons;

    public LessonAccessService(CourseRepository courseRepository,
                               LessonRepository lessonRepository,
                               UserCourseRepository userCourseRepository,
                               UserRepository userRepository,
                               @Value("${app.course.free-lessons:3}") int freeLessons) {
        this.courseRepository = courseRepository;
        this.lessonRepository = lessonRepository;
        this.userCourseRepository = userCourseRepository;
        this.userRepository = userRepository;
        this.freeLessons = Math.max(0, freeLessons);
    }

    /** Premium kursda kurssiz ochiladigan dastlabki darslar soni. */
    public int freeLessons() {
        return freeLessons;
    }

    /** Kurs kartasi uchun: kurssiz ochiladigan darslar soni. */
    public int freeLessonsFor(boolean premium, int lessonCount) {
        return premium ? Math.min(freeLessons, lessonCount) : lessonCount;
    }

    /** Kurs bo'yicha foydalanuvchi holati: kurs premiummi va akkauntda bormi (ustoz/admin — bor). */
    public record CourseAccess(boolean premium, boolean owned) {
        /** {@code rank} — darsning kursdagi 1 dan boshlanadigan o'rni. */
        public boolean contentOpen(int rank, int free) {
            return !premium || owned || rank <= free;
        }
    }

    public Mono<CourseAccess> courseAccess(Long userId, Long courseId) {
        return courseAccess(userId, null, courseId);
    }

    /** {@code role} ma'lum bo'lsa (masalan AI ustozda) qayta o'qilmaydi; null bo'lsa bazadan olinadi. */
    public Mono<CourseAccess> courseAccess(Long userId, UserRole role, Long courseId) {
        Mono<Boolean> premiumMono = courseRepository.findById(courseId)
                // Mobil/landing bilan izchil: isPremium bo'sh bo'lsa premium hisoblanadi
                .map(c -> c.getIsPremium() == null || Boolean.TRUE.equals(c.getIsPremium()))
                .defaultIfEmpty(true);
        return Mono.zip(premiumMono, owns(userId, role, courseId))
                .map(t -> new CourseAccess(t.getT1(), t.getT2()));
    }

    /** Darsning kursdagi o'rni (1 dan); topilmasa {@link Integer#MAX_VALUE} — ya'ni bepul emas. */
    public static int rankOf(List<Lesson> orderedLessons, Long lessonId) {
        for (int i = 0; i < orderedLessons.size(); i++) {
            if (orderedLessons.get(i).getId().equals(lessonId)) return i + 1;
        }
        return Integer.MAX_VALUE;
    }

    public Mono<Boolean> hasContentAccess(Long userId, UserRole role, Lesson lesson) {
        return gate(userId, role, lesson).map(LessonGate::open);
    }

    /**
     * Dars ochiqmi va undan keyingi dars kurs akkauntda bo'lmagani uchun yopiqmi
     * ({@code nextLocked} — "Keyingi dars" o'rniga "bepul darslar tugadi" ko'rsatish uchun).
     */
    public record LessonGate(boolean open, boolean nextLocked) {}

    public Mono<LessonGate> gate(Long userId, UserRole role, Lesson lesson) {
        return Mono.zip(
                        courseAccess(userId, role, lesson.getCourseId()),
                        lessonRepository.findByCourseIdOrderByOrderIndex(lesson.getCourseId()).collectList())
                .map(t -> {
                    CourseAccess access = t.getT1();
                    List<Lesson> lessons = t.getT2();
                    int rank = rankOf(lessons, lesson.getId());
                    boolean open = access.contentOpen(rank, freeLessons);
                    boolean nextLocked = rank < lessons.size() && !access.contentOpen(rank + 1, freeLessons);
                    return new LessonGate(open, nextLocked);
                });
    }

    /** Kirish bo'lmasa 403 ({@link #LOCKED_MESSAGE}). */
    public Mono<Void> requireContentAccess(Long userId, Lesson lesson) {
        return requireContentAccess(userId, null, lesson);
    }

    public Mono<Void> requireContentAccess(Long userId, UserRole role, Lesson lesson) {
        return hasContentAccess(userId, role, lesson)
                .flatMap(open -> open
                        ? Mono.<Void>empty()
                        : Mono.<Void>error(new ForbiddenException(LOCKED_MESSAGE)));
    }

    private Mono<Boolean> owns(Long userId, UserRole knownRole, Long courseId) {
        if (userId == null || GuestUtil.isGuest(userId)) return Mono.just(false);
        Mono<Boolean> staffMono = knownRole != null
                ? Mono.just(isStaff(knownRole))
                : userRepository.findById(userId).map(BaseUser::getRole).map(LessonAccessService::isStaff)
                        .defaultIfEmpty(false);
        return staffMono.flatMap(staff -> staff
                ? Mono.just(true)
                : userCourseRepository.existsByUserIdAndCourseId(userId, courseId).defaultIfEmpty(false));
    }

    private static boolean isStaff(UserRole role) {
        return role == UserRole.TEACHER || role == UserRole.ADMIN || role == UserRole.HEAD_ADMIN;
    }
}
