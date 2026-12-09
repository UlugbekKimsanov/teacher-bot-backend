package uz.sevenEdu.teacherBot.chat.service;

import io.jsonwebtoken.Jwts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Video konferensiya (Jitsi) xona havolalari.
 *
 * <p>Ikki rejim:
 * <ul>
 *   <li><b>JaaS</b> (8x8.vc, JAAS_APP_ID + JAAS_KEY_ID + JAAS_PRIVATE_KEY berilganda) — har
 *   kiruvchiga backend RS256 JWT imzolaydi: kursning ustozi {@code moderator=true} (to'g'ridan-to'g'ri
 *   kiradi, kutish zalini yoqib o'quvchilarni tasdiqlaydi), o'quvchi — oddiy ishtirokchi.</li>
 *   <li><b>Zaxira</b> (sozlanmagan) — avvalgidek ochiq meet.jit.si havolasi (u yerda moderator
 *   bo'lish uchun meet.jit.si'ning o'zida Google/GitHub orqali kirish kerak).</li>
 * </ul>
 */
@Slf4j
@Service
public class JitsiService {

    private static final String JAAS_BASE = "https://8x8.vc/";
    private static final Duration TOKEN_TTL = Duration.ofHours(4);

    private final String publicBase;
    private final String appId;
    private final String keyId;
    private final PrivateKey privateKey;

    public JitsiService(@Value("${app.jitsi.base-url:https://meet.jit.si/}") String publicBase,
                        @Value("${app.jitsi.jaas.app-id:}") String appId,
                        @Value("${app.jitsi.jaas.key-id:}") String keyId,
                        @Value("${app.jitsi.jaas.private-key:}") String privateKeyPem,
                        @Value("${app.jitsi.jaas.private-key-path:}") String privateKeyPath) {
        String base = publicBase == null || publicBase.isBlank() ? "https://meet.jit.si/" : publicBase.trim();
        this.publicBase = base.endsWith("/") ? base : base + "/";
        this.appId = appId == null ? "" : appId.trim();
        this.keyId = keyId == null ? "" : keyId.trim();
        this.privateKey = loadKey(privateKeyPem, privateKeyPath);
        if (isJaas()) {
            log.info("Jitsi: JaaS rejimi yoqilgan (app {})", this.appId);
        } else {
            log.info("Jitsi: ochiq server {} (birinchi kirgan — moderator)", this.publicBase);
        }
    }

    public boolean isJaas() {
        return !appId.isEmpty() && !keyId.isEmpty() && privateKey != null;
    }

    /** Yangi konferensiya uchun saqlanadigan xona havolasi (tokensiz). */
    public String roomUrl(String room) {
        return isJaas() ? JAAS_BASE + appId + "/" + room : publicBase + room;
    }

    /**
     * Foydalanuvchi uchun kirish havolasi. JaaS'da — shaxsiy JWT bilan (moderator bayrog'i
     * ichida); aks holda saqlangan havolaning o'zi.
     */
    public String joinUrl(String storedUrl, Long userId, String name, String email, boolean moderator) {
        if (storedUrl == null || storedUrl.isBlank()) return storedUrl;
        String jaasPrefix = JAAS_BASE + appId + "/";
        if (!isJaas() || !storedUrl.startsWith(jaasPrefix)) return storedUrl;

        String room = storedUrl.substring(jaasPrefix.length());
        Instant now = Instant.now();

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", String.valueOf(userId));
        user.put("name", name == null || name.isBlank() ? "Foydalanuvchi" : name);
        if (email != null && !email.isBlank()) user.put("email", email);
        user.put("moderator", String.valueOf(moderator));

        Map<String, Object> features = new LinkedHashMap<>();
        features.put("livestreaming", "false");
        features.put("recording", "false");
        features.put("transcription", "false");
        features.put("outbound-call", "false");

        String token = Jwts.builder()
                .header().keyId(keyId).type("JWT").and()
                .audience().add("jitsi").and()
                .issuer("chat")
                .subject(appId)
                .claim("room", room)
                .claim("context", Map.of("user", user, "features", features))
                .issuedAt(Date.from(now))
                .notBefore(Date.from(now.minusSeconds(10)))
                .expiration(Date.from(now.plus(TOKEN_TTL)))
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();

        return storedUrl + "?jwt=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private static PrivateKey loadKey(String pem, String path) {
        try {
            String text = pem == null ? "" : pem.trim();
            if (text.isEmpty() && path != null && !path.isBlank()) {
                text = Files.readString(Path.of(path.trim()));
            }
            if (text.isEmpty()) return null;
            // .env'da bir qatorda "\n" bilan yozilgan bo'lishi mumkin
            text = text.replace("\\n", "\n");
            String base64 = text
                    .replaceAll("-----BEGIN [A-Z ]*PRIVATE KEY-----", "")
                    .replaceAll("-----END [A-Z ]*PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(base64);
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            log.error("Jitsi: JaaS private key o'qilmadi (PKCS#8 PEM kutiladi): {}", e.getMessage());
            return null;
        }
    }
}
