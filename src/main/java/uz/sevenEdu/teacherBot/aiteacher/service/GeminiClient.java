package uz.sevenEdu.teacherBot.aiteacher.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.netty.channel.ChannelOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

/**
 * "AI ustoz" uchun LLM mijoz — zaxira modellar zanjiri bilan.
 *
 * <p>Modellar o'zbek tilini tushunish sifati bo'yicha tartiblangan (2026-12-16 da
 * bir xil o'zbekcha savollar bilan sinalgan). Model limiti tugasa (429), band bo'lsa
 * (503) yoki javob bermasa, so'rov avtomatik keyingisiga o'tadi; muvaffaqiyatsiz
 * model qisqa vaqt "sovutiladi" (keyingi so'rovlar uni o'tkazib yuboradi).
 *
 * <p>Formati: {@code gemini:<model>} — Google Gemini API ({@code generateContent});
 * {@code cf:<model>} — Cloudflare Workers AI (proxy Worker'ning {@code /cfai/} yo'li).
 * Server Gemini bloklangan hududda bo'lgani uchun ikkalasi ham proxy orqali ketadi.
 * API kalit faqat sarlavhada yuboriladi va hech qachon log'ga yozilmaydi.
 */
@Slf4j
@Component
public class GeminiClient {

    private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    /**
     * Faqat kuniga kamida ~100 so'rov beradigan bepul modellar (AI Studio, 2026-12-16):
     * 3.5/3.1 Flash Lite — 500/kun (har biri alohida), Gemma 4 31B/26B — 14.4K/kun,
     * Workers AI — kuniga 10K "neuron" (bu modellar uchun taxminan 150–250 savol).
     * Kuniga 20 ta beradigan modellar (3.x Flash, 4 Hydrogen, 2.5 Flash Lite) ataylab yo'q.
     */
    private static final String DEFAULT_CHAIN = String.join(",",
            // 3.1 — eng tez (~1–2 s), o'zbekchasi a'lo; 3.5 — batafsilroq, lekin ~6 s.
            "gemini:gemini-3.1-flash-lite",
            "gemini:gemini-3.5-flash-lite",
            "gemini:gemma-4-31b-it",
            "gemini:gemma-4-26b-a4b-it",
            "cf:@cf/openai/gpt-oss-120b",
            "cf:@cf/mistralai/mistral-small-3.1-24b-instruct");

    /** Bitta modelga urinish uchun vaqt. */
    private static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(15);
    /** Butun zanjir uchun umumiy vaqt (mobil ilova 60 s kutadi). */
    private static final Duration TOTAL_BUDGET = Duration.ofSeconds(50);

    private static final Duration COOLDOWN_QUOTA = Duration.ofMinutes(10);
    private static final Duration COOLDOWN_BUSY = Duration.ofSeconds(60);
    private static final Duration COOLDOWN_BAD_REQUEST = Duration.ofMinutes(30);

    /** Bu sabablar bilan to'xtagan javob foydalanuvchiga ko'rsatilmaydi (xavfsizlik filtri). */
    private static final Set<String> BLOCKED_FINISH_REASONS = Set.of(
            "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "OTHER");

    private final String apiKey;
    private final List<ModelSpec> chain;
    private final WebClient geminiWeb;
    private final WebClient cfWeb;
    private final String proxyRoot;
    private final boolean cfAvailable;
    private final Map<String, Instant> cooldownUntil = new ConcurrentHashMap<>();

    /** Oldingi suhbat bo'lagi: role — "user" yoki "model". */
    public record Turn(String role, String text) {}

    /**
     * Natija: text — javob matni; blocked — xavfsizlik filtri yoki bo'sh javob
     * (u holda chaqiruvchi xushmuomala zaxira javob qaytaradi).
     */
    public record Result(String text, boolean blocked) {}

    private record ModelSpec(String provider, String model) {
        String id() { return provider + ":" + model; }
    }

    public GeminiClient(@Value("${app.ai-teacher.gemini-api-key:}") String apiKey,
                        @Value("${app.ai-teacher.models:}") String models,
                        @Value("${app.ai-teacher.gemini-base-url:}") String baseUrl,
                        @Value("${app.ai-teacher.gemini-proxy-secret:}") String proxySecret) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.chain = parseChain(models == null || models.isBlank() ? DEFAULT_CHAIN : models);

        HttpClient http = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000)
                .responseTimeout(ATTEMPT_TIMEOUT);
        String secret = proxySecret == null ? "" : proxySecret.trim();
        String geminiBase = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.trim();

        WebClient.Builder gb = WebClient.builder().baseUrl(geminiBase)
                // Cloudflare noma'lum mijozlarni (1010) bloklamasligi uchun aniq User-Agent.
                .defaultHeader("User-Agent", "oazis-backend/1.0")
                .clientConnector(new ReactorClientHttpConnector(http));
        if (!secret.isEmpty()) gb.defaultHeader("x-proxy-secret", secret);
        this.geminiWeb = gb.build();

        // Workers AI faqat proxy orqali (…/v1beta → … ildiz).
        this.proxyRoot = geminiBase.endsWith("/v1beta")
                ? geminiBase.substring(0, geminiBase.length() - "/v1beta".length()) : geminiBase;
        this.cfAvailable = !secret.isEmpty() && !geminiBase.equals(DEFAULT_BASE_URL);
        this.cfWeb = WebClient.builder()
                .defaultHeader("User-Agent", "oazis-backend/1.0")
                .defaultHeader("x-proxy-secret", secret)
                .clientConnector(new ReactorClientHttpConnector(http))
                .build();

        log.info("AI ustoz modellar zanjiri: {}", chain.stream().map(ModelSpec::id).toList());
    }

    public boolean isConfigured() {
        return !apiKey.isEmpty() || cfAvailable;
    }

    /**
     * Zanjir bo'yicha birinchi ishlagan modeldan javob. Hammasi muvaffaqiyatsiz
     * bo'lsa Mono.error (chaqiruvchi 503 ga aylantiradi).
     */
    public Mono<Result> generate(String systemInstruction, List<Turn> history, String question,
                                 double temperature, int maxOutputTokens) {
        Instant deadline = Instant.now().plus(TOTAL_BUDGET);
        return attempt(0, deadline, systemInstruction, history, question, temperature, maxOutputTokens, null);
    }

    private Mono<Result> attempt(int idx, Instant deadline, String system, List<Turn> history, String question,
                                 double temperature, int maxTokens, Throwable lastError) {
        if (idx >= chain.size() || Instant.now().isAfter(deadline)) {
            return Mono.error(lastError != null ? lastError
                    : new IllegalStateException("AI modellar mavjud emas"));
        }
        ModelSpec spec = chain.get(idx);
        Instant cd = cooldownUntil.get(spec.id());
        boolean usable = (cd == null || Instant.now().isAfter(cd))
                && ("cf".equals(spec.provider()) ? cfAvailable : !apiKey.isEmpty());
        if (!usable) {
            return attempt(idx + 1, deadline, system, history, question, temperature, maxTokens, lastError);
        }

        Duration left = Duration.between(Instant.now(), deadline);
        Duration timeout = left.compareTo(ATTEMPT_TIMEOUT) < 0 ? left : ATTEMPT_TIMEOUT;
        Mono<Result> call = "cf".equals(spec.provider())
                ? callCloudflare(spec.model(), system, history, question, temperature, maxTokens)
                : callGemini(spec.model(), system, history, question, temperature, maxTokens);

        return call.timeout(timeout)
                .doOnNext(r -> {
                    if (idx > 0) log.info("AI ustoz zaxira modeldan javob berdi: {}", spec.id());
                })
                .onErrorResume(e -> {
                    cool(spec, e);
                    return attempt(idx + 1, deadline, system, history, question, temperature, maxTokens, e);
                });
    }

    private void cool(ModelSpec spec, Throwable e) {
        Duration d;
        String why;
        if (e instanceof WebClientResponseException w) {
            int code = w.getStatusCode().value();
            why = "HTTP " + code;
            if (code == 429) d = COOLDOWN_QUOTA;
            else if (code == 400 || code == 404 || code == 403) d = COOLDOWN_BAD_REQUEST;
            else d = COOLDOWN_BUSY;
        } else {
            why = e instanceof TimeoutException ? "timeout" : e.getClass().getSimpleName();
            d = COOLDOWN_BUSY;
        }
        cooldownUntil.put(spec.id(), Instant.now().plus(d));
        log.warn("AI model ishlamadi ({}): {} — {} s ga o'tkazib yuboriladi", spec.id(), why, d.toSeconds());
    }

    // ── Google Gemini / Gemma ────────────────────────────────────────────────

    private Mono<Result> callGemini(String model, String system, List<Turn> history, String question,
                                    double temperature, int maxTokens) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("system_instruction", Map.of("parts", List.of(Map.of("text", system))));

        List<Map<String, Object>> contents = new ArrayList<>();
        for (Turn t : history) {
            if (t.text() == null || t.text().isBlank()) continue;
            contents.add(Map.of("role", t.role(), "parts", List.of(Map.of("text", t.text()))));
        }
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", question))));
        body.put("contents", contents);

        Map<String, Object> generationConfig = new LinkedHashMap<>();
        generationConfig.put("temperature", temperature);
        generationConfig.put("maxOutputTokens", maxTokens);
        body.put("generationConfig", generationConfig);

        return geminiWeb.post()
                .uri("/models/{model}:generateContent", model)
                .header("x-goog-api-key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .map(GeminiClient::parseGemini);
    }

    private static Result parseGemini(JsonNode root) {
        if (root == null) return new Result(null, true);
        String blockReason = root.path("promptFeedback").path("blockReason").asText("");
        if (!blockReason.isEmpty()) return new Result(null, true);

        JsonNode candidate = root.path("candidates").path(0);
        if (candidate.isMissingNode()) return new Result(null, true);
        String finishReason = candidate.path("finishReason").asText("");
        if (BLOCKED_FINISH_REASONS.contains(finishReason)) return new Result(null, true);

        StringBuilder sb = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (part.path("thought").asBoolean(false)) continue; // fikrlash bo'laklari ko'rsatilmaydi
            String text = part.path("text").asText("");
            if (!text.isEmpty()) sb.append(text);
        }
        String text = sb.toString().trim();
        return text.isEmpty() ? new Result(null, true) : new Result(text, false);
    }

    // ── Cloudflare Workers AI ────────────────────────────────────────────────

    private Mono<Result> callCloudflare(String model, String system, List<Turn> history, String question,
                                       double temperature, int maxTokens) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        for (Turn t : history) {
            if (t.text() == null || t.text().isBlank()) continue;
            messages.add(Map.of("role", "model".equals(t.role()) ? "assistant" : "user", "content", t.text()));
        }
        messages.add(Map.of("role", "user", "content", question));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messages", messages);
        body.put("max_tokens", maxTokens);
        body.put("temperature", temperature);

        String path = "/cfai/" + URLEncoder.encode(model, StandardCharsets.UTF_8);
        return cfWeb.post()
                .uri(java.net.URI.create(proxyRoot + path))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .flatMap(root -> {
                    String text = parseCloudflare(root.path("result"));
                    return text == null || text.isBlank()
                            ? Mono.error(new IllegalStateException("Workers AI bo'sh javob"))
                            : Mono.just(new Result(text.trim(), false));
                });
    }

    private static String parseCloudflare(JsonNode r) {
        if (r == null || r.isMissingNode()) return null;
        if (r.path("response").isTextual()) return r.path("response").asText();
        JsonNode choice = r.path("choices").path(0).path("message").path("content");
        if (choice.isTextual()) return choice.asText();
        // Responses API ko'rinishi (masalan gpt-oss): output[].content[].text, type=output_text
        StringBuilder sb = new StringBuilder();
        for (JsonNode item : r.path("output")) {
            if (!"message".equals(item.path("type").asText("message"))) continue;
            for (JsonNode c : item.path("content")) {
                if ("output_text".equals(c.path("type").asText()) && c.path("text").isTextual()) {
                    sb.append(c.path("text").asText());
                }
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static List<ModelSpec> parseChain(String raw) {
        List<ModelSpec> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            int i = s.indexOf(':');
            if (i <= 0) {
                out.add(new ModelSpec("gemini", s));
            } else {
                String p = s.substring(0, i).trim().toLowerCase();
                out.add(new ModelSpec(p.equals("cf") ? "cf" : "gemini", s.substring(i + 1).trim()));
            }
        }
        return out;
    }
}
