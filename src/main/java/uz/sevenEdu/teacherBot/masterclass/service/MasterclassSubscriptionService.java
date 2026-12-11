package uz.sevenEdu.teacherBot.masterclass.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.masterclass.repository.MasterclassSubscriptionRepository;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Masterklass obunasi: huquq (entitlement) tekshiruvi, to'lov/admin orqali berish (uzaytirish)
 * va bekor qilish. Obuna faqat saytda sotiladi; mobil ilova faqat holatni ko'rsatadi.
 */
@Slf4j
@Service
public class MasterclassSubscriptionService {

    public static final String SOURCE_PAYMENT = "PAYMENT";
    public static final String SOURCE_ADMIN = "ADMIN";
    public static final String SUBSCRIPTION_REQUIRED = "Masterklasslarda qatnashish uchun faol obuna kerak.";
    private static final int ADMIN_LIST_LIMIT = 500;

    private final MasterclassSubscriptionRepository repository;
    private final UserRepository userRepository;
    private final long price;
    private final int days;

    public MasterclassSubscriptionService(MasterclassSubscriptionRepository repository,
                                          UserRepository userRepository,
                                          @Value("${app.masterclass.subscription-price:99000}") long price,
                                          @Value("${app.masterclass.subscription-days:30}") int days) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.price = price;
        this.days = days;
    }

    public long price() {
        return price;
    }

    public int days() {
        return days;
    }

    // ── Huquq ───────────────────────────────────────────────

    public static boolean isStaff(UserRole role) {
        return role == UserRole.ADMIN || role == UserRole.HEAD_ADMIN || role == UserRole.TEACHER;
    }

    public static boolean isGuest(BaseUser u) {
        return u == null || Boolean.TRUE.equals(u.getIsGuest()) || GuestUtil.isGuest(u.getId());
    }

    /** Faol obunaning tugash vaqti (UTC) yoki bo'sh. Mehmonda doim bo'sh. */
    public Mono<LocalDateTime> activeUntil(BaseUser user) {
        if (isGuest(user)) return Mono.empty();
        return repository.activeUntil(user.getId(), nowUtc());
    }

    /** Huquq: faol obuna YOKI xodim (ADMIN/HEAD_ADMIN/TEACHER). Mehmon — hech qachon. */
    public Mono<Boolean> isEntitled(BaseUser user) {
        if (isGuest(user)) return Mono.just(false);
        if (isStaff(user.getRole())) return Mono.just(true);
        return activeUntil(user).map(t -> true).defaultIfEmpty(false);
    }

    // ── To'lov oqimi (PaymentFulfillmentService chaqiradi) ──────

    /** To'lov muvaffaqiyatida obunani qo'shadi/uzaytiradi. Shu buyurtma uchun takror chaqiruv — no-op. */
    public Mono<Void> grantForOrder(Long userId, Long orderId) {
        return repository.extend(userId, days, SOURCE_PAYMENT, String.valueOf(orderId), null, nowUtc())
                .doOnNext(id -> log.info("Masterklass obunasi berildi: userId={}, orderId={}, subId={}",
                        userId, orderId, id))
                .then();
    }

    /** Pul qaytarilganda shu buyurtma bo'yicha obunani to'xtatadi. */
    public Mono<Void> revokeForOrder(Long orderId) {
        return repository.expireByOrderRef(String.valueOf(orderId), nowUtc()).then();
    }

    // ── Admin ───────────────────────────────────────────────

    public Mono<List<Map<String, Object>>> list() {
        LocalDateTime now = nowUtc();
        return repository.findLatest(ADMIN_LIST_LIMIT).map(r -> toMap(r, now)).collectList();
    }

    public Mono<Map<String, Object>> grantByAdmin(Long adminId, Long userId, Integer requestedDays) {
        if (userId == null) return Mono.error(new BadRequestException("userId majburiy"));
        int d = requestedDays == null ? days : requestedDays;
        if (d <= 0 || d > 3650) {
            return Mono.error(new BadRequestException("Kunlar soni 1–3650 oralig'ida bo'lishi kerak"));
        }
        return userRepository.findById(userId)
                .switchIfEmpty(Mono.error(new NotFoundException("Foydalanuvchi topilmadi")))
                .flatMap(u -> {
                    if (isGuest(u)) {
                        return Mono.error(new BadRequestException("Mehmon hisobiga obuna berib bo'lmaydi"));
                    }
                    return repository.extend(userId, d, SOURCE_ADMIN, null, adminId, nowUtc());
                })
                .flatMap(repository::findById)
                .map(r -> toMap(r, nowUtc()));
    }

    public Mono<Map<String, Object>> cancel(Long id) {
        return repository.expireById(id, nowUtc())
                .flatMap(n -> n == null || n == 0
                        ? Mono.error(new NotFoundException("Obuna topilmadi"))
                        : Mono.just(Map.<String, Object>of("deleted", true)));
    }

    private static Map<String, Object> toMap(MasterclassSubscriptionRepository.Row r, LocalDateTime now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("userId", r.userId());
        String name = ((r.firstName() == null ? "" : r.firstName().trim()) + " "
                + (r.lastName() == null ? "" : r.lastName().trim())).trim();
        m.put("userName", name.isEmpty() ? "Foydalanuvchi" : name);
        m.put("phone", r.phone());
        m.put("email", r.email());
        m.put("startsAt", iso(r.startsAt()));
        m.put("expiresAt", iso(r.expiresAt()));
        m.put("source", r.source());
        m.put("active", r.expiresAt() != null && r.expiresAt().isAfter(now));
        return m;
    }

    public static String iso(LocalDateTime t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.SECONDS).toInstant(ZoneOffset.UTC).toString();
    }

    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
