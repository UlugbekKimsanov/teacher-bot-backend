package uz.sevenEdu.teacherBot.telegram.webapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.settings.service.IntegrationSettingsService;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * Telegram Mini App (WebApp) initData imzosini tekshiradi.
 * Telegram hujjati bo'yicha:
 *  secret_key = HMAC_SHA256(key="WebAppData", msg=bot_token)
 *  hash       = hex(HMAC_SHA256(key=secret_key, msg=data_check_string))
 * data_check_string — "hash" dan tashqari barcha maydonlar, kalit bo'yicha
 * alifbo tartibida, "key=value" ko'rinishida "\n" bilan birlashtirilgan.
 * auth_date 24 soatdan eski bo'lsa rad etiladi (qayta ishlatishdan himoya).
 */
@Service
@RequiredArgsConstructor
public class TelegramInitDataValidator {

    public static final Duration MAX_AGE = Duration.ofHours(24);
    /** Soat farqi uchun kichik ruxsat (auth_date kelajakda bo'lsa). */
    private static final long FUTURE_SKEW_SECONDS = 60;
    private static final int MAX_INIT_DATA_LENGTH = 8192;
    private static final String INVALID = "Telegram ma'lumotlari yaroqsiz. Mini ilovani bot orqali qayta oching.";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final IntegrationSettingsService settingsService;

    /** Telegram foydalanuvchisi (initData.user). */
    public record TelegramWebAppUser(Long id, String firstName, String lastName, String username) {}

    /** Bot tokenini sozlamalardan (DB, env fallback) olib, initData ni tekshiradi. */
    public Mono<TelegramWebAppUser> validate(String initData) {
        return settingsService.resolveTelegram()
                .flatMap(settings -> {
                    String token = settings.botToken();
                    if (token == null || token.isBlank()) {
                        return Mono.error(new UnauthorizedException("Telegram bot sozlanmagan"));
                    }
                    return Mono.fromCallable(() -> validate(initData, token, Instant.now()));
                });
    }

    /** Sof tekshiruv (tashqi holatsiz) — unit test uchun ham ishlatiladi. */
    public static TelegramWebAppUser validate(String initData, String botToken, Instant now) {
        if (initData == null || initData.isBlank() || initData.length() > MAX_INIT_DATA_LENGTH
                || botToken == null || botToken.isBlank()) {
            throw new UnauthorizedException(INVALID);
        }

        Map<String, String> fields = parse(initData);
        String receivedHash = fields.remove("hash");
        if (receivedHash == null || receivedHash.isBlank()) {
            throw new UnauthorizedException(INVALID);
        }

        StringBuilder dataCheck = new StringBuilder();
        for (Map.Entry<String, String> e : fields.entrySet()) { // TreeMap — alifbo tartibida
            if (dataCheck.length() > 0) dataCheck.append('\n');
            dataCheck.append(e.getKey()).append('=').append(e.getValue());
        }

        byte[] secretKey = hmacSha256("WebAppData".getBytes(StandardCharsets.UTF_8),
                botToken.getBytes(StandardCharsets.UTF_8));
        byte[] expected = hmacSha256(secretKey, dataCheck.toString().getBytes(StandardCharsets.UTF_8));
        byte[] received;
        try {
            received = HexFormat.of().parseHex(receivedHash.trim().toLowerCase());
        } catch (IllegalArgumentException e) {
            throw new UnauthorizedException(INVALID);
        }
        if (!MessageDigest.isEqual(expected, received)) { // doimiy vaqtli taqqoslash
            throw new UnauthorizedException(INVALID);
        }

        long authDate;
        try {
            authDate = Long.parseLong(fields.getOrDefault("auth_date", ""));
        } catch (NumberFormatException e) {
            throw new UnauthorizedException(INVALID);
        }
        long nowSec = now.getEpochSecond();
        if (authDate > nowSec + FUTURE_SKEW_SECONDS || nowSec - authDate > MAX_AGE.toSeconds()) {
            throw new UnauthorizedException("Telegram sessiyasi eskirgan. Mini ilovani qayta oching.");
        }

        String userJson = fields.get("user");
        if (userJson == null) throw new UnauthorizedException(INVALID);
        try {
            JsonNode user = MAPPER.readTree(userJson);
            JsonNode id = user.path("id");
            if (!id.canConvertToLong() || id.asLong() <= 0) throw new UnauthorizedException(INVALID);
            return new TelegramWebAppUser(id.asLong(),
                    text(user.path("first_name")), text(user.path("last_name")), text(user.path("username")));
        } catch (UnauthorizedException e) {
            throw e;
        } catch (Exception e) {
            throw new UnauthorizedException(INVALID);
        }
    }

    private static Map<String, String> parse(String initData) {
        Map<String, String> fields = new TreeMap<>();
        String raw = initData.trim();
        if (raw.startsWith("?")) raw = raw.substring(1);
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq <= 0) throw new UnauthorizedException(INVALID);
            try {
                String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                if (fields.put(key, value) != null) { // takroriy kalit — soxtalashtirish urinishi
                    throw new UnauthorizedException(INVALID);
                }
            } catch (IllegalArgumentException e) {
                throw new UnauthorizedException(INVALID);
            }
        }
        return fields;
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 mavjud emas", e);
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asText();
    }
}
