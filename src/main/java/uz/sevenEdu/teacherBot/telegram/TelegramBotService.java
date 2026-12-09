package uz.sevenEdu.teacherBot.telegram;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.util.Map;
import java.time.LocalDateTime;
import com.fasterxml.jackson.databind.JsonNode;
import uz.sevenEdu.teacherBot.telegram.repository.TelegramSubscriberRepository;
import uz.sevenEdu.teacherBot.settings.service.IntegrationSettingsService;

/**
 * Telegram Bot API orqali xabar yuborish servisi.
 * WebClient ishlatadi (WebFlux reactive).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelegramBotService {

    private final IntegrationSettingsService settingsService;
    private final UserRepository userRepository;
    private final WebClient.Builder webClientBuilder;
    private final TelegramSubscriberRepository subscriberRepository;
    private final TelegramProperties telegramProperties;
    private final TelegramLinkTokenService linkTokenService;

    private static final String TELEGRAM_API = "https://api.telegram.org";

    /**
     * Bitta chatId ga xabar yuborish
     */
    public Mono<Void> sendMessage(Long chatId, String text) {
        return sendMessage(chatId, text, null);
    }

    /**
     * Bitta chatId ga xabar yuborish — ixtiyoriy reply_markup (masalan, inline web_app tugmasi) bilan.
     * replyMarkup null bo'lsa — oddiy xabar (oldingi xatti-harakat).
     */
    public Mono<Void> sendMessage(Long chatId, String text, Map<String, Object> replyMarkup) {
        if (chatId == null) return Mono.empty();

        Map<String, Object> body = new java.util.HashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        body.put("parse_mode", "HTML");
        if (replyMarkup != null) body.put("reply_markup", replyMarkup);

        return settingsService.resolveTelegram()
                .flatMap(settings -> {
                    if (settings.botToken() == null || settings.botToken().isBlank()) {
                        return Mono.empty();
                    }

                    String url = TELEGRAM_API + "/bot" + settings.botToken() + "/sendMessage";
                    return webClientBuilder.clone()
                            // Tashqi xizmat osilsa zanjir bloklanmasligi uchun timeout.
                            .clientConnector(new org.springframework.http.client.reactive.ReactorClientHttpConnector(
                                    reactor.netty.http.client.HttpClient.create()
                                            .responseTimeout(java.time.Duration.ofSeconds(10))))
                            .build()
                            .post()
                            .uri(url)
                            .bodyValue(body)
                            .retrieve()
                            .bodyToMono(Map.class)
                            .doOnError(e -> log.warn("Telegram xabar yuborishda xato (chatId={}): {}",
                                    chatId, e.getClass().getSimpleName()))
                            .onErrorResume(e -> Mono.empty())
                            .then();
                });
    }

    /**
     * Telegram bot ulangan barcha admin larga xabar yuborish
     */
    public Mono<Void> notifyAdmins(String text) {
        return userRepository.findByRole(UserRole.ADMIN.name())
                .filter(user -> user.getTelegramChatId() != null)
                .concatMap(admin -> sendMessage(admin.getTelegramChatId(), text))
                .then();
    }

    /**
     * Telegram bot ulangan barcha foydalanuvchilarga (admin + teacher) xabar yuborish
     */
    public Mono<Void> notifyAdminsAndTeachers(String text) {
        return Flux.merge(
                userRepository.findByRole(UserRole.ADMIN.name()),
                userRepository.findByRole(UserRole.TEACHER.name())
        )
                .filter(user -> user.getTelegramChatId() != null)
                .concatMap(user -> sendMessage(user.getTelegramChatId(), text))
                .then();
    }

    public Mono<Void> handleUpdate(JsonNode update) {
        JsonNode message = update.path("message");
        JsonNode chat = message.path("chat");
        if (message.isMissingNode() || chat.isMissingNode() || !chat.has("id")) return Mono.empty();

        long chatId = chat.path("id").asLong();
        String firstName = textOrNull(message.path("from").path("first_name"));
        String text = textOrNull(message.path("text"));

        if ("/stop".equalsIgnoreCase(text)) {
            return setSubscriberActive(chatId, false)
                    .then(sendMessage(chatId, "Xabarlar o'chirildi. Qayta ulanish uchun /start yuboring."));
        }

        // "/start link_{token}" — ilovadan Telegram ulash (bir martalik token, tugmasiz)
        if (isStartLinkCommand(text)) {
            return handleStartCommand(chatId, text)
                    .flatMap(reply -> sendMessage(chatId, reply));
        }

        // Oddiy /start va boshqa har qanday matn — xush kelibsiz + Mini App tugmasi.
        // DIQQAT: chat hech qanday xabarnoma ro'yxatiga qo'shilmaydi — ariza/sotuv kabi
        // shaxsiy ma'lumotlar faqat ulangan (telegram_chat_id) ADMIN'larga boradi.
        return sendMessage(chatId, welcomeText(firstName), miniAppKeyboard());
    }

    private boolean isStartLinkCommand(String text) {
        if (text == null || !text.startsWith("/start")) return false;
        String[] parts = text.trim().split("\\s+");
        return parts.length >= 2 && parts[1].startsWith("link_");
    }

    private String welcomeText(String firstName) {
        String name = firstName == null || firstName.isBlank()
                ? "" : ", " + org.springframework.web.util.HtmlUtils.htmlEscape(firstName.trim());
        return "Assalomu alaykum" + name + "! 👋\n"
                + "<b>OAZIS</b> — onlayn ta'lim platformasi.\n\n"
                + "Quyidagi tugma orqali kurslar va kitoblarni ko'ring, xarid qiling "
                + "va o'z kurslaringizni kuzating.";
    }

    /** Inline klaviatura: bitta web_app tugmasi (Telegram Mini App'ni ochadi). */
    public Map<String, Object> miniAppKeyboard() {
        return Map.of("inline_keyboard", java.util.List.of(java.util.List.of(Map.of(
                "text", "📚 Kurslarni ochish",
                "web_app", Map.of("url", miniAppUrl())))));
    }

    /** Mini App manzili (TELEGRAM_MINI_APP_URL, standart https://oazisedu.uz/tg/). */
    public String miniAppUrl() {
        String url = telegramProperties.getMiniAppUrl();
        return url == null || url.isBlank() ? "https://oazisedu.uz/tg/" : url.trim();
    }

    /** /stop — eski (legacy) obunachi yozuvini nofaol qiladi. */
    private Mono<Void> setSubscriberActive(Long chatId, boolean active) {
        return subscriberRepository.findById(chatId)
                .flatMap(subscriber -> {
                    subscriber.setActive(active);
                    subscriber.setUpdatedAt(LocalDateTime.now());
                    return subscriberRepository.save(subscriber);
                })
                .then();
    }

    private String textOrNull(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    /**
     * /start deeplink dagi bir martalik tokenni userId ga almashtirib, user ga telegram chatId saqlash.
     * Deeplink formati: /start link_{token} (TelegramLinkTokenService, 15 daqiqa, bir marta).
     */
    public Mono<String> handleStartCommand(Long chatId, String text) {
        if (text == null || !text.startsWith("/start")) {
            return Mono.just("Noma'lum buyruq. /start link_{userId} formatida yuboring.");
        }

        String[] parts = text.trim().split("\\s+");
        if (parts.length < 2 || !parts[1].startsWith("link_")) {
            return Mono.just("Salom! OAZIS ilovasidan \"Telegram ulash\" tugmasini bosing.");
        }

        String token = parts[1].substring(5);
        // Eski format (link_{userId}) — xavfsiz emas, endi qabul qilinmaydi
        if (!TelegramLinkTokenService.isTokenFormat(token)) {
            return Mono.just("Bu havola eskirgan. Iltimos, ilovadan \"Telegram ulash\" tugmasini qayta bosing.");
        }
        return linkTokenService.consume(token)
                .flatMap(userRepository::findById)
                .flatMap(user -> {
                    user.setTelegramChatId(chatId);
                    return userRepository.save(user);
                })
                .map(user -> "Muvaffaqiyatli ulandi! " + org.springframework.web.util.HtmlUtils.htmlEscape(
                        user.getFirstName() == null ? "" : user.getFirstName())
                        + ", endi xabarlar shu yerga keladi.")
                .defaultIfEmpty("Havola yaroqsiz yoki muddati tugagan (15 daqiqa). "
                        + "Iltimos, ilovadan \"Telegram ulash\" tugmasini qayta bosing.");
    }
}
