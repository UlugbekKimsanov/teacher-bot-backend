package uz.sevenEdu.teacherBot.common.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Dars videolari uchun muddatli (imzolangan) havolalar — nginx {@code secure_link} moduli bilan mos.
 *
 * <p>Nginx faqat {@code /files/lessons/<papka>/video*.<mp4|m4v|mov|webm|mkv|avi>} fayllarini
 * tekshiradi (boshqa fayllar — muqova, audio, kitob — imzosiz qoladi). Imzo formati:
 * <pre>
 *   md5     = base64url( MD5( expires + uri + " " + secret ) ), padding'siz
 *   expires = unix soniya
 *   uri     = URL-dekodlangan yo'l, nginx {@code $uri} ko'rgandek, masalan /files/lessons/5/video_5_ab.mp4
 * </pre>
 *
 * <p>Muddat "chelak"larga bo'lingan: {@code expires = (floor(now / 6 soat) + 2) * 6 soat}, ya'ni havola
 * 6–12 soat amal qiladi va bir chelak ichida aynan bir xil bo'ladi (mijozlar URL bo'yicha keshlaydi).
 *
 * <p>Sir ({@code app.video-link.secret}) bo'sh bo'lsa — imzolash o'chiq, URL'lar o'zgarishsiz qaytadi
 * (lokal ishlab chiqish buzilmaydi).
 */
@Service
public class VideoLinkSigner {

    /** Muddat chelagi — 6 soat (soniyada). */
    static final long BUCKET_SEC = 21_600L;

    private static final String FILES_PREFIX = "/files/";

    /** Nginx'dagi location bilan bir xil (u yerda ham ~* — katta-kichik harf farqsiz). */
    private static final Pattern SIGNED_PATH = Pattern.compile(
            "^/files/(lessons/[^/]+/video[^/]*\\.(?:mp4|m4v|mov|webm|mkv|avi))$",
            Pattern.CASE_INSENSITIVE);

    private final String secret;
    private final Clock clock;

    @Autowired
    public VideoLinkSigner(@Value("${app.video-link.secret:}") String secret) {
        this(secret, Clock.systemUTC());
    }

    VideoLinkSigner(String secret, Clock clock) {
        this.secret = secret == null ? "" : secret.trim();
        this.clock = clock;
    }

    /** Imzolash yoqilganmi (sir berilganmi). */
    public boolean isEnabled() {
        return !secret.isEmpty();
    }

    /**
     * Ommaviy URL'ga ({@code /files/...}) imzo qo'shadi. Mos kelmaydigan (muqova, audio, ...),
     * tashqi (http/https) yoki bo'sh URL'lar o'zgarishsiz qaytadi.
     */
    public String sign(String publicUrl) {
        return sign(publicUrl, clock.instant().getEpochSecond());
    }

    /** Test uchun — vaqt aniq beriladi. */
    String sign(String publicUrl, long nowEpochSec) {
        if (!isEnabled() || publicUrl == null || publicUrl.isBlank()) return publicUrl;
        // Faqat bizning /files/ yo'llarimiz — tashqi http(s) havolalar hech qachon imzolanmaydi
        if (!publicUrl.startsWith(FILES_PREFIX)) return publicUrl;

        String path = publicUrl;
        int cut = indexOfAny(path, '?', '#');
        if (cut >= 0) path = path.substring(0, cut);

        String uri;
        try {
            // Nginx $uri dekodlangan yo'lni ko'radi — xesh ham shu ko'rinishdan hisoblanadi
            uri = UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return publicUrl;
        }
        if (!SIGNED_PATH.matcher(uri).matches()) return publicUrl;

        long expires = expiresFor(nowEpochSec);
        String md5 = hash(expires, uri, secret);

        int hashPos = publicUrl.indexOf('#');
        String base = hashPos >= 0 ? publicUrl.substring(0, hashPos) : publicUrl;
        String fragment = hashPos >= 0 ? publicUrl.substring(hashPos) : "";
        String sep = base.indexOf('?') >= 0 ? "&" : "?";
        return base + sep + "md5=" + md5 + "&expires=" + expires + fragment;
    }

    /** Chelakli muddat: 6–12 soat oldinda, chelak ichida o'zgarmas. */
    static long expiresFor(long nowEpochSec) {
        return (Math.floorDiv(nowEpochSec, BUCKET_SEC) + 2) * BUCKET_SEC;
    }

    /** base64url(MD5(expires + uri + " " + secret)), padding'siz — nginx secure_link_md5 bilan bir xil. */
    static String hash(long expires, String uri, String secret) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest((expires + uri + " " + secret).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 mavjud emas", e);
        }
    }

    private static int indexOfAny(String s, char a, char b) {
        int i = s.indexOf(a);
        int j = s.indexOf(b);
        if (i < 0) return j;
        if (j < 0) return i;
        return Math.min(i, j);
    }
}
