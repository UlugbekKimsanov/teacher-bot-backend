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
                            boolean isLinked = user.getTelegramChatId() != null;
                            String username = settings.botUsername() != null ? settings.botUsername() : "";
                            Mono<String> deeplinkMono = username.isBlank() || Boolean.TRUE.equals(user.getIsGuest())
                                    ? Mono.just("")
                                    : linkTokenService.create(userId)
                                            .map(token -> "https://t.me/" + username + "?start=link_" + token);
                            return deeplinkMono.map(deeplink -> ApiResponse.<Map<String, Object>>ok(Map.of(
                                    "isLinked", isLinked,
                                    "deeplink", deeplink,
                                    "botUsername", username
                            )));
                        }));
    }

    /**
     * Telegram botni uzish (unlink)
     */
    @DeleteMapping("/link")
    public Mono<ApiResponse<String>> unlinkTelegram(Authentication auth) {
        if (auth == null) {
            return Mono.error(new UnauthorizedException("Tizimga kirish talab etiladi"));
        }
        Long userId = (Long) auth.getPrincipal();
        return userRepository.findById(userId)
                .flatMap(user -> {
                    user.setTelegramChatId(null);
                    return userRepository.save(user);
                })
                .thenReturn(ApiResponse.ok("Telegram bot uzildi", (String) null));
    }
}
