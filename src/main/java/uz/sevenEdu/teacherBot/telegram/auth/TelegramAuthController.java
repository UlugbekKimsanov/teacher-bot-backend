package uz.sevenEdu.teacherBot.telegram.auth;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.settings.service.IntegrationSettingsService;
import uz.sevenEdu.teacherBot.user.dto.AuthResponse;

/**
 * Telegram bot orqali kirish / ro'yxatdan o'tish (kontakt ulashish + 5 xonali kod).
 *  - GET  /api/v1/auth/telegram/config   — bot nomi va deeplink;
 *  - POST /api/v1/auth/telegram/verify   — telefon + kod → login yoki registrationToken;
 *  - POST /api/v1/auth/telegram/register — registrationToken + ism/familiya → yangi o'quvchi.
 */
@RestController
@RequestMapping("/api/v1/auth/telegram")
@RequiredArgsConstructor
public class TelegramAuthController {

    private final TelegramAuthService telegramAuthService;
    private final IntegrationSettingsService settingsService;

    public record TelegramAuthConfig(boolean enabled, String botUsername, String deeplink) {}

    public record VerifyRequest(String phone, String code, Boolean mobile) {}

    public record RegisterRequest(String registrationToken, String firstName, String lastName,
                                  String email, Boolean mobile) {}

    @GetMapping("/config")
    public Mono<ApiResponse<TelegramAuthConfig>> config() {
        return settingsService.resolveTelegram()
                .map(settings -> {
                    String username = settings.botUsername() == null ? "" : settings.botUsername().trim();
                    if (username.isEmpty()) {
                        return new TelegramAuthConfig(false, "", "");
                    }
                    return new TelegramAuthConfig(true, username, "https://t.me/" + username + "?start=auth");
                })
                .defaultIfEmpty(new TelegramAuthConfig(false, "", ""))
                .map(ApiResponse::ok);
    }

    @PostMapping("/verify")
    public Mono<ApiResponse<TelegramAuthService.VerifyResult>> verify(@RequestBody(required = false) VerifyRequest request) {
        if (request == null) return Mono.error(new BadRequestException("Telefon raqam va kod kiritilishi shart"));
        return Mono.defer(() -> telegramAuthService.verify(request.phone(), request.code(),
                        request.mobile() == null || request.mobile()))
                .map(ApiResponse::ok);
    }

    @PostMapping("/register")
    public Mono<ApiResponse<AuthResponse>> register(@RequestBody(required = false) RegisterRequest request) {
        if (request == null) return Mono.error(new BadRequestException("Ma'lumotlar kiritilishi shart"));
        return Mono.defer(() -> telegramAuthService.register(request.registrationToken(), request.firstName(),
                        request.lastName(), request.email(), request.mobile() == null || request.mobile()))
                .map(ApiResponse::ok);
    }
}
