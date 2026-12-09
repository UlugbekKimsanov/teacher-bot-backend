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
import uz.sevenEdu.teacherBot.telegram.auth.TelegramAuthService;
import uz.sevenEdu.teacherBot.user.util.PhoneNumberUtil;
import org.springframework.web.util.HtmlUtils;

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
    private final TelegramAuthService telegramAuthService;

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

        // Bot faqat shaxsiy chatlarda javob beradi — guruh/kanallarga hech narsa yuborilmaydi.
        if (!"private".equals(textOrNull(chat.path("type")))) return Mono.empty();

        long chatId = chat.path("id").asLong();
        String text = textOrNull(message.path("text"));

        if ("/stop".equalsIgnoreCase(text)) {
            return setSubscriberActive(chatId, false)
                    .then(sendMessage(chatId, "Xabarlar o'chirildi. Qayta ulanish uchun /start yuboring."));
        }

        // "/start link_{token}" — ilovadan Telegram ulash (bir martalik token, tugmasiz)
        JsonNode from = message.path("from");
        if (!from.has("id")) return Mono.empty();
        long fromId = from.path("id").asLong();

        if (isStartLinkCommand(text)) {
            return handleStartCommand(chatId, fromId, text)
                    .flatMap(reply -> sendMessage(chatId, reply));
        }

        // Kontakt ulashildi (tugma yoki Mini App'dagi requestContact orqali)
        JsonNode contact = message.path("contact");
        if (!contact.isMissingNode() && !contact.isNull()) {
            return handleContact(chatId, from, contact);
        }

        // Oddiy /start, "/start auth" va boshqa har qanday xabar — kod yoki kontakt so'rovi.
        // DIQQAT: chat hech qanday xabarnoma ro'yxatiga qo'shilmaydi — ariza/sotuv kabi
        // shaxsiy ma'lumotlar faqat ulangan (telegram_chat_id) ADMIN'larga boradi.
        return telegramAuthService.findContactPhone(fromId)
                .flatMap(phone -> telegramAuthService.rememberContact(phone, ownerOf(chatId, from))
                        .then(sendCode(chatId, phone, null)).thenReturn(true))
                .switchIfEmpty(Mono.defer(() -> sendMessage(chatId,
                        "OAZIS'ga kirish yoki ro'yxatdan o'tish uchun telefon raqamingizni ulashing 👇",
                        contactKeyboard()).thenReturn(true)))
                .then();
    }

    private Mono<Void> handleContact(long chatId, JsonNode from, JsonNode contact) {
        long fromId = from.path("id").asLong();
        // Faqat o'z raqami: contact.user_id foydalanuvchining o'zi bo'lishi shart
        if (!contact.has("user_id") || contact.path("user_id").asLong() != fromId) {
            return sendMessage(chatId, "Faqat o'zingizning telefon raqamingizni ulashing. "
                    + "Pastdagi «📱 Raqamni ulashish» tugmasini bosing.", contactKeyboard());
        }
        String normalized;
        try {
            normalized = PhoneNumberUtil.normalizeUzbekPhone(textOrNull(contact.path("phone_number")));
        } catch (RuntimeException e) {
            return sendMessage(chatId, "Hozircha faqat O'zbekiston (+998) raqamlari qo'llab-quvvatlanadi.",
                    REMOVE_KEYBOARD);
        }
        return telegramAuthService.rememberContact(normalized, ownerOf(chatId, from))
                .then(sendCode(chatId, normalized, REMOVE_KEYBOARD));
    }

    private Mono<Void> sendCode(long chatId, String normalizedPhone, Map<String, Object> replyMarkup) {
        return telegramAuthService.issueCode(normalizedPhone)
                .flatMap(issue -> issue.issued()
                        ? sendMessage(chatId, codeText(issue.code()), replyMarkup)
                        : sendMessage(chatId, "Kod yaqinda yuborildi, biroz kuting va qayta urinib ko'ring.",
                                replyMarkup));
    }

    static String codeText(String code) {
        return "🔐 OAZIS tasdiqlash kodi: <code>" + HtmlUtils.htmlEscape(code) + "</code>\n\n"
                + "Kodni ilovaga yoki saytga kiriting. Kod 5 daqiqa amal qiladi. Hech kimga bermang!\n\n"
                + "Kurslarni ko'rish uchun pastdagi «OAZIS» tugmasini bosing.";
    }

    private TelegramAuthService.PhoneOwner ownerOf(long chatId, JsonNode from) {
        return new TelegramAuthService.PhoneOwner(
                from.path("id").asLong(), chatId,
                textOrNull(from.path("first_name")),
                textOrNull(from.path("last_name")),
                textOrNull(from.path("username")));
    }

    /** Reply klaviatura: bitta "raqamni ulashish" (request_contact) tugmasi. */
    static Map<String, Object> contactKeyboard() {
        return Map.of(
                "keyboard", java.util.List.of(java.util.List.of(Map.of(
                        "text", "📱 Raqamni ulashish",
                        "request_contact", true))),
                "resize_keyboard", true,
                "one_time_keyboard", true);
    }

    static final Map<String, Object> REMOVE_KEYBOARD = Map.of("remove_keyboard", true);

    private boolean isStartLinkCommand(String text) {
        if (text == null || !text.startsWith("/start")) return false;
        String[] parts = text.trim().split("\\s+");
        return parts.length >= 2 && parts[1].startsWith("link_");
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
     * /start deeplink dagi bir martalik tokenni userId ga almashtirib, user ga telegram chatId va
     * telegram_user_id (from.id) saqlash. Deeplink formati: /start link_{token}
     * (TelegramLinkTokenService, 15 daqiqa, bir marta). Har qanday mehmon bo'lmagan rol ulay oladi;
     * xabarnomalar (ariza/sotuv) baribir faqat ADMIN'larga boradi (notifyAdmins rol bo'yicha filtrlaydi).
     */
    public Mono<String> handleStartCommand(Long chatId, Long telegramUserId, String text) {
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
        String expired = "Havola yaroqsiz yoki muddati tugagan (15 daqiqa). "
                + "Iltimos, ilovadan \"Telegram ulash\" tugmasini qayta bosing.";
        return linkTokenService.consume(token)
                .flatMap(userRepository::findById)
                .filter(user -> !Boolean.TRUE.equals(user.getIsGuest())
                        && !uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(user.getId()))
                .flatMap(user -> userRepository.findByTelegramUserId(telegramUserId)
                        .filter(other -> !other.getId().equals(user.getId()))
                        .map(other -> "Bu Telegram akkaunt boshqa OAZIS akkauntiga ulangan. "
                                + "Avval o'sha akkauntdan Telegram'ni uzing.")
                        .switchIfEmpty(Mono.defer(() -> {
                            user.setTelegramChatId(chatId);
                            user.setTelegramUserId(telegramUserId);
                            return userRepository.save(user)
                                    .thenReturn("✅ Telegram OAZIS akkauntingizga ulandi. "
                                            + "Endi ilovaga Telegram orqali ham kira olasiz.");
                        })))
                .onErrorResume(org.springframework.dao.DataIntegrityViolationException.class,
                        e -> Mono.just("Bu Telegram akkaunt boshqa OAZIS akkauntiga ulangan."))
                .defaultIfEmpty(expired);
    }
}
