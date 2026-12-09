package uz.sevenEdu.teacherBot.telegram.webapp;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.telegram.auth.TelegramAuthService;
import uz.sevenEdu.teacherBot.user.dto.AuthResponse;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;
import uz.sevenEdu.teacherBot.user.service.AuthService;

import java.util.Map;

/**
 * Telegram Mini App (https://oazisedu.uz/tg/) uchun endpointlar.
 *  - POST /api/v1/auth/telegram-webapp — public: initData bo'yicha bog'langan akkauntga kirish;
 *  - POST /api/v1/telegram/webapp/link — JWT (mehmon emas): Telegram akkauntini joriy userga bog'lash.
 */
@RestController
@RequiredArgsConstructor
public class TelegramWebAppController {

    private final TelegramInitDataValidator initDataValidator;
    private final UserRepository userRepository;
    private final AuthService authService;
    private final TelegramAuthService telegramAuthService;

    public record InitDataRequest(String initData) {}

    public record TelegramUserDto(Long id, String firstName, String lastName, String username) {
        static TelegramUserDto of(TelegramInitDataValidator.TelegramWebAppUser u) {
            return new TelegramUserDto(u.id(), u.firstName(), u.lastName(), u.username());
        }
    }

    /**
     * linked=false bo'lsa auth=null (JSON'da "auth": null bo'lib keladi).
     * phoneVerified=true — foydalanuvchi botga o'z raqamini ulashgan, lekin akkaunt yo'q:
     * Mini App faqat ism/familiyani so'rab, registrationToken bilan /auth/telegram/register'ni chaqiradi.
     */
    public record TelegramAuthResult(boolean linked, AuthResponse auth, TelegramUserDto telegramUser,
                                     boolean phoneVerified, String phone, String registrationToken) {
        TelegramAuthResult(boolean linked, AuthResponse auth, TelegramUserDto telegramUser) {
            this(linked, auth, telegramUser, false, null, null);
        }
    }

    @PostMapping("/api/v1/auth/telegram-webapp")
    public Mono<ApiResponse<TelegramAuthResult>> login(@RequestBody(required = false) InitDataRequest request) {
        return initDataValidator.validate(request == null ? null : request.initData())
                .flatMap(tgUser -> {
                    TelegramUserDto dto = TelegramUserDto.of(tgUser);
                    TelegramAuthResult notLinked = new TelegramAuthResult(false, null, dto);
                    return userRepository.findByTelegramUserId(tgUser.id())
                            // Faqat O'QUVCHI avtomatik kiradi. ADMIN/TEACHER (va mehmon) — linked=false,
                            // ular oddiy login orqali kiradi (bot tokeni sizsa ham xodim akkaunti ochilmaydi).
                            .filter(user -> user.getRole() == UserRole.STUDENT
                                    && !Boolean.TRUE.equals(user.getIsGuest())
                                    && !GuestUtil.isGuest(user.getId()))
                            // issueWebSession — boshqa web loginlar bilan bir xil AuthResponse
                            .flatMap(user -> authService.issueWebSession(user.getId()))
                            .map(auth -> new TelegramAuthResult(true, auth, dto))
                            // Bog'lanmagan: botga ulashilgan kontakt (tg_contact) bo'lsa — raqam bo'yicha
                            .switchIfEmpty(Mono.defer(() -> telegramAuthService.resolveWebAppByContact(
                                            tgUser.id(), tgUser.firstName(), tgUser.lastName(), tgUser.username())
                                    .map(r -> r.auth() != null
                                            ? new TelegramAuthResult(true, r.auth(), dto, true, r.maskedPhone(), null)
                                            : new TelegramAuthResult(false, null, dto, true, r.maskedPhone(),
                                                    r.registrationToken()))))
                            .defaultIfEmpty(notLinked);
                })
                .map(ApiResponse::ok);
    }

    @PostMapping("/api/v1/telegram/webapp/link")
    public Mono<ApiResponse<Map<String, Boolean>>> link(
            @RequestBody(required = false) InitDataRequest request, Authentication auth) {
        if (auth == null) {
            return Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi"));
        }
        Long userId = (Long) auth.getPrincipal();
        if (GuestUtil.isGuest(userId)) {
            return Mono.error(new ForbiddenException("Mehmon hisobini Telegram'ga bog'lab bo'lmaydi"));
        }
        return userRepository.findById(userId)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi")))
                .flatMap(user -> {
                    if (Boolean.TRUE.equals(user.getIsGuest())) {
                        return Mono.<TelegramInitDataValidator.TelegramWebAppUser>error(
                                new ForbiddenException("Mehmon hisobini Telegram'ga bog'lab bo'lmaydi"));
                    }
                    if (user.getRole() != UserRole.STUDENT) {
                        return Mono.<TelegramInitDataValidator.TelegramWebAppUser>error(new ForbiddenException(
                                "Telegram Mini App orqali kirish faqat o'quvchilar uchun. "
                                        + "Xodimlar oddiy login orqali kiradi."));
                    }
                    return initDataValidator.validate(request == null ? null : request.initData());
                })
                .flatMap(tgUser -> userRepository.clearTelegramUserIdExcept(tgUser.id(), userId)
                        .then(userRepository.setTelegramUserId(userId, tgUser.id())))
                .onErrorMap(DataIntegrityViolationException.class,
                        e -> new BadRequestException("Telegram akkauntini bog'lab bo'lmadi, qayta urinib ko'ring"))
                .thenReturn(ApiResponse.ok("Telegram akkaunt bog'landi", Map.of("linked", true)));
    }
}
