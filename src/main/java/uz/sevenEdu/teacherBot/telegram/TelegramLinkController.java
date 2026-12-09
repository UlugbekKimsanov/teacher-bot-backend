package uz.sevenEdu.teacherBot.telegram;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.settings.service.IntegrationSettingsService;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.util.Map;

/**
 * Foydalanuvchi Telegram botni ulash/uzish uchun endpointlar.
 */
@RestController
@RequestMapping("/api/v1/telegram")
@RequiredArgsConstructor
public class TelegramLinkController {

    private final UserRepository userRepository;
    private final IntegrationSettingsService settingsService;
    private final TelegramLinkTokenService linkTokenService;
    private final uz.sevenEdu.teacherBot.telegram.auth.TelegramAuthService telegramAuthService;

    /**
     * Telegram bot ulash uchun deeplink qaytaradi.
     * Deeplink: https://t.me/{botUsername}?start=link_{token}
     * token — bir martalik, 15 daqiqa amal qiladi (TelegramLinkTokenService).
     * Javob shakli o'zgarmagan: { isLinked, deeplink, botUsername }.
     */
    @GetMapping("/link")
    public Mono<ApiResponse<Map<String, Object>>> getLinkInfo(Authentication auth) {
        if (auth == null) {
            return Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi"));
        }
        Long userId = (Long) auth.getPrincipal();
        if (GuestUtil.isGuest(userId)) {
            return Mono.error(new ForbiddenException("Mehmon hisobini Telegram botga ulab bo'lmaydi"));
        }
        return settingsService.resolveTelegram()
                .flatMap(settings -> userRepository.findById(userId)
                        .switchIfEmpty(Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi")))
                        .flatMap(user -> {
                            if (Boolean.TRUE.equals(user.getIsGuest())) {
                                return Mono.<ApiResponse<Map<String, Object>>>error(
                                        new ForbiddenException("Mehmon hisobini Telegram botga ulab bo'lmaydi"));
                            }
                            boolean isLinked = user.getTelegramUserId() != null || user.getTelegramChatId() != null;
                            String username = settings.botUsername() != null ? settings.botUsername() : "";
                            Mono<String> deeplinkMono = username.isBlank()
                                    ? Mono.just("")
                                    : linkTokenService.create(userId)
                                            .map(token -> "https://t.me/" + username + "?start=link_" + token);
                            return deeplinkMono.map(deeplink -> ApiResponse.<Map<String, Object>>ok(Map.of(
                                    "linked", isLinked,
                                    "isLinked", isLinked,
                                    "telegramLoginEnabled", user.getTelegramUserId() != null,
                                    "deeplink", deeplink,
                                    "botUsername", username
                            )));
                        }));
    }

    /**
     * Telegram botni uzish (unlink)
     */
    @DeleteMapping("/link")
    public Mono<ApiResponse<Map<String, Object>>> unlinkTelegram(Authentication auth) {
        if (auth == null) {
            return Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi"));
        }
        Long userId = (Long) auth.getPrincipal();
        if (GuestUtil.isGuest(userId)) {
            return Mono.error(new ForbiddenException("Mehmon hisobini Telegram botga ulab bo'lmaydi"));
        }
        // Bot xabarlari (telegram_chat_id) va Telegram orqali kirish (telegram_user_id) — ikkalasi uziladi
        return userRepository.findById(userId)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi")))
                .flatMap(user -> {
                    Long oldTelegramUserId = user.getTelegramUserId();
                    user.setTelegramChatId(null);
                    user.setTelegramUserId(null);
                    // Mini App kontakt orqali avtomatik qayta bog'lamasligi uchun tg_contact ham o'chiriladi
                    return userRepository.save(user)
                            .then(telegramAuthService.forgetContact(oldTelegramUserId));
                })
                .thenReturn(ApiResponse.ok("Telegram uzildi", Map.<String, Object>of("linked", false)));
    }
}
