package uz.sevenEdu.teacherBot.telegram;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * Telegram botni ulash uchun bir martalik, qisqa muddatli token (/start link_{token}).
 * Token Redis'da userId bilan saqlanadi (TTL 15 daqiqa) va birinchi ishlatilishda o'chiriladi.
 * Eski "link_{userId}" (raqamli) havolalar qabul qilinmaydi — har kim istalgan ID'ni
 * yozib boshqa akkauntga ulanib olishi mumkin edi.
 */
@Service
@RequiredArgsConstructor
public class TelegramLinkTokenService {

    public static final Duration TTL = Duration.ofMinutes(15);
    private static final String PREFIX = "tg_link:";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ReactiveStringRedisTemplate redis;

    /** Yangi token yaratadi (24 bayt → 32 belgili base64url; Telegram start parametriga mos). */
    public Mono<String> create(Long userId) {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return redis.opsForValue().set(PREFIX + token, String.valueOf(userId), TTL)
                .thenReturn(token);
    }

    /**
     * Tokenni ishlatadi: userId qaytaradi va tokenni o'chiradi. Faqat o'chirishni bajargan
     * birinchi chaqiruv muvaffaqiyatli bo'ladi (bir vaqtda ikki marta ishlatib bo'lmaydi).
     * Token topilmasa/muddati o'tgan bo'lsa — bo'sh Mono.
     */
    public Mono<Long> consume(String token) {
        if (!isTokenFormat(token)) return Mono.empty();
        String key = PREFIX + token;
        return redis.opsForValue().get(key)
                .flatMap(value -> redis.delete(key)
                        .filter(deleted -> deleted != null && deleted > 0)
                        .flatMap(deleted -> {
                            try {
                                return Mono.just(Long.parseLong(value));
                            } catch (NumberFormatException e) {
                                return Mono.empty();
                            }
                        }));
    }

    /** Yangi token formati: 32 belgi, faqat base64url alifbosi. */
    public static boolean isTokenFormat(String token) {
        return token != null && token.length() == 32 && token.matches("[A-Za-z0-9_-]+");
    }
}
