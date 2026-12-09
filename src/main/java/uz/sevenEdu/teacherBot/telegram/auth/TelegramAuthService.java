package uz.sevenEdu.teacherBot.telegram.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.user.dto.AuthResponse;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;
import uz.sevenEdu.teacherBot.user.service.AuthService;
import uz.sevenEdu.teacherBot.user.util.PhoneNumberUtil;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

/**
 * Telegram bot orqali telefon raqamini tasdiqlash (kontakt ulashish + 5 xonali kod).
 *
 * Redis kalitlari:
 *  - tg_contact:&lt;telegramUserId&gt;  → +998XXXXXXXXX (30 kun, ishlatilganda yangilanadi)
 *  - tg_phone_owner:&lt;digits&gt;     → {telegramUserId, chatId, firstName, lastName, username} JSON (30 kun)
 *  - tg_otp:&lt;digits&gt;             → 5 xonali kod (5 daqiqa)
 *  - tg_otp_try:&lt;digits&gt;         → noto'g'ri urinishlar soni (5 tadan keyin kod o'chiriladi)
 *  - tg_otp_cd:&lt;digits&gt;          → qayta yuborish cheklovi (60 soniya)
 *  - tg_reg:&lt;token&gt;              → ro'yxatdan o'tish ma'lumoti JSON (15 daqiqa, bir martalik)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelegramAuthService {

    public static final Duration CONTACT_TTL = Duration.ofDays(30);
    public static final Duration OTP_TTL = Duration.ofMinutes(5);
    public static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
    public static final Duration REG_TTL = Duration.ofMinutes(15);
    public static final int MAX_ATTEMPTS = 5;

    static final String CONTACT_PREFIX = "tg_contact:";
    static final String OWNER_PREFIX = "tg_phone_owner:";
    static final String OTP_PREFIX = "tg_otp:";
    static final String TRY_PREFIX = "tg_otp_try:";
    static final String COOLDOWN_PREFIX = "tg_otp_cd:";
    static final String REG_PREFIX = "tg_reg:";

    static final String MSG_CODE_WRONG = "Kod noto'g'ri";
    static final String MSG_CODE_MISSING = "Kod topilmadi yoki muddati o'tgan. Botdan yangi kod oling";
    static final String MSG_ATTEMPTS_EXCEEDED = "Kod noto'g'ri. Urinishlar soni tugadi — botdan yangi kod oling";
    static final String MSG_REG_EXPIRED = "Ro'yxatdan o'tish muddati tugadi. Botdan yangi kod olib, qaytadan urinib ko'ring";
    static final String MSG_PHONE_TAKEN = "Bu telefon raqam allaqachon ro'yxatdan o'tgan";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ReactiveStringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final UserRepository userRepository;
    private final AuthService authService;
    private final PasswordEncoder passwordEncoder;

    /** Telegram profilidan olingan egasi haqida ma'lumot. */
    public record PhoneOwner(Long telegramUserId, Long chatId, String firstName, String lastName, String username) {}

    /** tg_reg:&lt;token&gt; qiymati. */
    public record PendingRegistration(String phone, Long telegramUserId, Long chatId,
                                      String firstName, String lastName, String username) {}

    /** Bot uchun kod chiqarish natijasi. */
    public record CodeIssue(boolean issued, String code) {
        static CodeIssue cooldown() { return new CodeIssue(false, null); }
    }

    public record VerifyResult(boolean registered, AuthResponse auth, String registrationToken,
                               String firstName, String lastName) {}

    // ------------------------------------------------------------------ bot tomoni

    /** Telegram user uchun tasdiqlangan telefon (bo'lsa TTL yangilanadi). */
    public Mono<String> findContactPhone(Long telegramUserId) {
        if (telegramUserId == null) return Mono.empty();
        String key = CONTACT_PREFIX + telegramUserId;
        return redis.opsForValue().get(key)
                .flatMap(phone -> redis.expire(key, CONTACT_TTL).thenReturn(phone));
    }

    /** Telegram uzilganda: shu Telegram user uchun saqlangan kontaktni unutish. */
    public Mono<Void> forgetContact(Long telegramUserId) {
        if (telegramUserId == null) return Mono.empty();
        return redis.delete(CONTACT_PREFIX + telegramUserId).then();
    }

    /** Kontakt (o'z raqami) qabul qilingandan keyin: telefon ↔ Telegram bog'lanishini saqlash. */
    public Mono<Void> rememberContact(String normalizedPhone, PhoneOwner owner) {
        String digits = PhoneNumberUtil.digits(normalizedPhone);
        return redis.opsForValue().set(CONTACT_PREFIX + owner.telegramUserId(), normalizedPhone, CONTACT_TTL)
                .then(redis.opsForValue().set(OWNER_PREFIX + digits, toJson(owner), CONTACT_TTL))
                .then();
    }

    /**
     * Yangi kod chiqaradi (60 soniyalik cheklov bilan). Cheklov ichida bo'lsa issued=false.
     * Oldingi kod va urinishlar hisoblagichi bekor qilinadi.
     */
    public Mono<CodeIssue> issueCode(String normalizedPhone) {
        String digits = PhoneNumberUtil.digits(normalizedPhone);
        return redis.opsForValue().setIfAbsent(COOLDOWN_PREFIX + digits, "1", RESEND_COOLDOWN)
                .flatMap(acquired -> {
                    if (!Boolean.TRUE.equals(acquired)) return Mono.just(CodeIssue.cooldown());
                    String code = generateCode();
                    return redis.delete(TRY_PREFIX + digits)
                            .then(redis.opsForValue().set(OTP_PREFIX + digits, code, OTP_TTL))
                            .thenReturn(new CodeIssue(true, code));
                });
    }

    // ------------------------------------------------------------------ REST tomoni

    public Mono<VerifyResult> verify(String phone, String code, boolean mobile) {
        String normalizedPhone = PhoneNumberUtil.normalizeUzbekPhone(phone);
        String digits = PhoneNumberUtil.digits(normalizedPhone);
        String trimmedCode = code == null ? "" : code.trim();
        if (!trimmedCode.matches("\\d{5}")) {
            return Mono.error(new BadRequestException(MSG_CODE_WRONG));
        }

        String otpKey = OTP_PREFIX + digits;
        String tryKey = TRY_PREFIX + digits;
        return redis.opsForValue().get(otpKey)
                .switchIfEmpty(Mono.error(new BadRequestException(MSG_CODE_MISSING)))
                .flatMap(stored -> {
                    if (!constantTimeEquals(stored, trimmedCode)) {
                        return registerWrongAttempt(otpKey, tryKey);
                    }
                    // Bir martalik: faqat o'chirishni bajargan so'rov muvaffaqiyatli bo'ladi
                    return redis.delete(otpKey)
                            .flatMap(deleted -> deleted != null && deleted > 0
                                    ? redis.delete(tryKey).thenReturn(true)
                                    : Mono.<Boolean>error(new BadRequestException(MSG_CODE_MISSING)));
                })
                .then(Mono.defer(() -> loadOwner(digits)
                        .map(java.util.Optional::of)
                        .defaultIfEmpty(java.util.Optional.empty())))
                .flatMap(owner -> userRepository.findByPhoneDigits(digits)
                        .flatMap(user -> loginExisting(user, owner.orElse(null), mobile))
                        .switchIfEmpty(Mono.defer(() -> startRegistration(normalizedPhone, owner.orElse(null)))));
    }

    private Mono<Boolean> registerWrongAttempt(String otpKey, String tryKey) {
        return redis.opsForValue().increment(tryKey)
                .flatMap(count -> {
                    Mono<Boolean> ttl = count != null && count == 1L
                            ? redis.expire(tryKey, OTP_TTL) : Mono.just(true);
                    if (count != null && count >= MAX_ATTEMPTS) {
                        return ttl.then(redis.delete(otpKey, tryKey))
                                .then(Mono.error(new BadRequestException(MSG_ATTEMPTS_EXCEEDED)));
                    }
                    return ttl.then(Mono.error(new BadRequestException(MSG_CODE_WRONG)));
                });
    }

    private Mono<VerifyResult> loginExisting(BaseUser user, PhoneOwner owner, boolean mobile) {
        if (Boolean.TRUE.equals(user.getIsGuest()) || GuestUtil.isGuest(user.getId())
                || Boolean.TRUE.equals(user.getIsDefault())) {
            return Mono.error(new BadRequestException("Bu raqam bilan Telegram orqali kirib bo'lmaydi"));
        }
        Long tgId = owner == null ? null : owner.telegramUserId();
        return attachTelegramIfFree(user, tgId)
                .thenReturn(new VerifyResult(true, authService.authResponseFor(user, mobile), null, null, null));
    }

    private Mono<VerifyResult> startRegistration(String normalizedPhone, PhoneOwner owner) {
        PendingRegistration pending = new PendingRegistration(normalizedPhone,
                owner == null ? null : owner.telegramUserId(),
                owner == null ? null : owner.chatId(),
                owner == null ? null : owner.firstName(),
                owner == null ? null : owner.lastName(),
                owner == null ? null : owner.username());
        return createRegistrationToken(pending)
                .map(token -> new VerifyResult(false, null, token, pending.firstName(), pending.lastName()));
    }

    public Mono<String> createRegistrationToken(PendingRegistration pending) {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return redis.opsForValue().set(REG_PREFIX + token, toJson(pending), REG_TTL).thenReturn(token);
    }

    public Mono<AuthResponse> register(String registrationToken, String firstName, String lastName,
                                       String email, boolean mobile) {
        String first = clean(firstName);
        String last = clean(lastName);
        if (first == null || last == null) {
            return Mono.error(new BadRequestException("Ism va familiya kiritilishi shart"));
        }
        if (first.length() > 100 || last.length() > 100) {
            return Mono.error(new BadRequestException("Ism yoki familiya juda uzun"));
        }
        String mail = clean(email);
        if (mail != null) {
            mail = mail.toLowerCase(Locale.ROOT);
            if (mail.length() > 255 || !mail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
                return Mono.error(new BadRequestException("Email formati noto'g'ri"));
            }
        }
        if (!isRegistrationTokenFormat(registrationToken)) {
            return Mono.error(new BadRequestException(MSG_REG_EXPIRED));
        }

        String key = REG_PREFIX + registrationToken;
        String finalMail = mail;
        Mono<Boolean> emailCheck = finalMail == null ? Mono.just(true)
                : userRepository.findByEmailIgnoreCase(finalMail)
                        .flatMap(u -> Mono.<Boolean>error(new BadRequestException("Bu email allaqachon ro'yxatdan o'tgan")))
                        .defaultIfEmpty(true);

        return redis.opsForValue().get(key)
                .switchIfEmpty(Mono.error(new BadRequestException(MSG_REG_EXPIRED)))
                // Email bandligi tokenni sarflashdan oldin tekshiriladi (xato bo'lsa qayta urinish mumkin)
                .flatMap(json -> emailCheck.thenReturn(json))
                // Bir martalik: faqat o'chirishni bajargan so'rov davom etadi
                .flatMap(json -> redis.delete(key)
                        .flatMap(deleted -> deleted != null && deleted > 0
                                ? Mono.just(json)
                                : Mono.<String>error(new BadRequestException(MSG_REG_EXPIRED))))
                .mapNotNull(json -> fromJson(json, PendingRegistration.class))
                .switchIfEmpty(Mono.error(new BadRequestException(MSG_REG_EXPIRED)))
                .flatMap(pending -> {
                    if (pending.phone() == null) {
                        return Mono.<BaseUser>error(new BadRequestException(MSG_REG_EXPIRED));
                    }
                    String digits = PhoneNumberUtil.digits(pending.phone());
                    return userRepository.existsByPhoneDigits(digits)
                            .flatMap(exists -> exists
                                    ? Mono.<Long>error(new BadRequestException(MSG_PHONE_TAKEN))
                                    : freeTelegramId(pending.telegramUserId()))
                            .map(java.util.Optional::of)
                            .defaultIfEmpty(java.util.Optional.empty())
                            .flatMap(tgId -> userRepository.save(BaseUser.builder()
                                    .firstName(first)
                                    .lastName(last)
                                    .email(finalMail)
                                    .phone(pending.phone())
                                    .telegramUserId(tgId.orElse(null))
                                    .password(passwordEncoder.encode(UUID.randomUUID().toString()))
                                    .role(UserRole.STUDENT)
                                    .createdAt(LocalDateTime.now())
                                    .build()));
                })
                .onErrorMap(DataIntegrityViolationException.class,
                        e -> new BadRequestException("Ro'yxatdan o'tib bo'lmadi: email yoki raqam allaqachon band"))
                .map(user -> authService.authResponseFor(user, mobile));
    }

    // ------------------------------------------------------------------ Mini App tomoni

    /** Mini App natijasi (bog'lanmagan Telegram user, lekin botga kontakt ulashgan). */
    public record WebAppContactResult(String maskedPhone, AuthResponse auth, String registrationToken) {}

    /**
     * Mini App: telegram_user_id bo'yicha akkaunt topilmasa, botga ulashilgan kontakt orqali urinish.
     * Kontakt yo'q bo'lsa yoki raqam xodim/mehmon akkauntiga tegishli bo'lsa — bo'sh Mono.
     */
    public Mono<WebAppContactResult> resolveWebAppByContact(Long telegramUserId, String firstName,
                                                            String lastName, String username) {
        return findContactPhone(telegramUserId)
                .flatMap(phone -> {
                    String digits = PhoneNumberUtil.digits(phone);
                    String masked = maskPhone(phone);
                    return userRepository.findByPhoneDigits(digits)
                            .flatMap(user -> {
                                if (user.getRole() != UserRole.STUDENT
                                        || Boolean.TRUE.equals(user.getIsGuest())
                                        || GuestUtil.isGuest(user.getId())) {
                                    return Mono.<WebAppContactResult>empty();
                                }
                                return attachTelegramIfFree(user, telegramUserId)
                                        .then(authService.issueWebSession(user.getId()))
                                        .map(auth -> new WebAppContactResult(masked, auth, null));
                            })
                            .switchIfEmpty(Mono.defer(() -> userRepository.existsByPhoneDigits(digits)
                                    .flatMap(exists -> exists
                                            ? Mono.<WebAppContactResult>empty()
                                            : createRegistrationToken(new PendingRegistration(phone, telegramUserId,
                                                    null, firstName, lastName, username))
                                                    .map(token -> new WebAppContactResult(masked, null, token)))));
                });
    }

    // ------------------------------------------------------------------ yordamchilar

    /** telegram_user_id ni foydalanuvchiga yozadi — faqat unda yo'q bo'lsa va boshqa akkauntda band bo'lmasa. */
    private Mono<Void> attachTelegramIfFree(BaseUser user, Long telegramUserId) {
        if (telegramUserId == null || user.getTelegramUserId() != null) return Mono.empty();
        return freeTelegramId(telegramUserId)
                .flatMap(tgId -> userRepository.setTelegramUserId(user.getId(), tgId)
                        .doOnNext(n -> user.setTelegramUserId(tgId)))
                .onErrorResume(DataIntegrityViolationException.class, e -> Mono.empty())
                .then();
    }

    /** Telegram ID boshqa akkauntga bog'lanmagan bo'lsa — o'zini, aks holda bo'sh. */
    private Mono<Long> freeTelegramId(Long telegramUserId) {
        if (telegramUserId == null) return Mono.empty();
        return userRepository.findByTelegramUserId(telegramUserId)
                .map(u -> false)
                .defaultIfEmpty(true)
                .flatMap(free -> free ? Mono.just(telegramUserId) : Mono.empty());
    }

    private Mono<PhoneOwner> loadOwner(String digits) {
        return redis.opsForValue().get(OWNER_PREFIX + digits)
                .mapNotNull(json -> fromJson(json, PhoneOwner.class));
    }

    static String generateCode() {
        return String.format("%05d", SECURE_RANDOM.nextInt(100000));
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** 32 bayt base64url → 43 belgi. */
    static boolean isRegistrationTokenFormat(String token) {
        return token != null && token.length() == 43 && token.matches("[A-Za-z0-9_-]+");
    }

    /** +998901234567 → "+998 ** *** 45 67". */
    public static String maskPhone(String normalizedPhone) {
        if (normalizedPhone == null) return null;
        String d = normalizedPhone.replaceAll("\\D", "");
        if (d.length() != 12) return "***";
        return "+" + d.substring(0, 3) + " ** *** " + d.substring(8, 10) + " " + d.substring(10, 12);
    }

    private static String clean(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            log.warn("Telegram auth Redis qiymatini o'qib bo'lmadi: {}", e.getClass().getSimpleName());
            return null;
        }
    }
}
