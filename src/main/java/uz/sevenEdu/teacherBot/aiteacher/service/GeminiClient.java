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

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Google Gemini (generativelanguage) REST mijoz. API kalit faqat x-goog-api-key
 * sarlavhasida yuboriladi va hech qachon log'ga yozilmaydi.
 */
@Slf4j
@Component
public class GeminiClient {

    private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** Bu sabablar bilan to'xtagan javob foydalanuvchiga ko'rsatilmaydi (xavfsizlik filtri). */
    private static final Set<String> BLOCKED_FINISH_REASONS = Set.of(
            "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "OTHER");

    private final String apiKey;
    private final String model;
    private final WebClient webClient;

    /** Oldingi suhbat bo'lagi: role — "user" yoki "model". */
    public record Turn(String role, String text) {}

    /**
     * Natija: text — javob matni; blocked — xavfsizlik filtri yoki bo'sh javob
     * (u holda chaqiruvchi xushmuomala zaxira javob qaytaradi).
     */
    public record Result(String text, boolean blocked) {}

    public GeminiClient(@Value("${app.ai-teacher.gemini-api-key:}") String apiKey,
                        @Value("${app.ai-teacher.gemini-model:gemini-flash-lite-latest}") String model,
                        @Value("${app.ai-teacher.gemini-base-url:}") String baseUrl,
                        @Value("${app.ai-teacher.gemini-proxy-secret:}") String proxySecret) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null || model.isBlank() ? "gemini-flash-lite-latest" : model.trim();
        HttpClient http = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000)
                .responseTimeout(TIMEOUT);
        // Server Gemini qo'llab-quvvatlamaydigan hududda bo'lsa, so'rovlar proxy
        // (Cloudflare Worker) orqali yuboriladi; proxy x-proxy-secret ni tekshiradi.
        String base = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.trim();
        WebClient.Builder builder = WebClient.builder().baseUrl(base);
        if (proxySecret != null && !proxySecret.isBlank()) {
            builder.defaultHeader("x-proxy-secret", proxySecret.trim());
        }
        this.webClient = builder
                .clientConnector(new ReactorClientHttpConnector(http))
                .build();
    }

    public boolean isConfigured() {
        return !apiKey.isEmpty();
    }

    /**
     * generateContent chaqiradi. Tarmoq/HTTP xatosi yoki timeout — Mono.error
     * (chaqiruvchi 503 ga aylantiradi).
     */
    public Mono<Result> generate(String systemInstruction, List<Turn> history, String question,
                                 double temperature, int maxOutputTokens) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("system_instruction", Map.of("parts", List.of(Map.of("text", systemInstruction))));

        List<Map<String, Object>> contents = new ArrayList<>();
        for (Turn t : history) {
            if (t.text() == null || t.text().isBlank()) continue;
            contents.add(Map.of("role", t.role(), "parts", List.of(Map.of("text", t.text()))));
        }
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", question))));
        body.put("contents", contents);

        Map<String, Object> generationConfig = new LinkedHashMap<>();
        generationConfig.put("temperature", temperature);
        generationConfig.put("maxOutputTokens", maxOutputTokens);
        // Flash modellarda "thinking" sukut bo'yicha yoqiq va maxOutputTokens byudjetini
        // yeb qo'yadi (javob bo'sh/kesilgan bo'lishi mumkin) — qisqa javoblar uchun o'chiramiz.
        // (2.5-pro'da thinkingBudget=0 ruxsat etilmaydi, shuning uchun faqat flash modellar.)
        if (model.contains("flash") && !model.contains("lite")) {
            generationConfig.put("thinkingConfig", Map.of("thinkingBudget", 0));
        }
        body.put("generationConfig", generationConfig);

        return webClient.post()
                .uri("/models/{model}:generateContent", model)
                .header("x-goog-api-key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .timeout(TIMEOUT.plusSeconds(5))
                .map(GeminiClient::parse)
                .doOnError(e -> {
                    if (e instanceof WebClientResponseException w) {
                        log.warn("Gemini HTTP {} (model={})", w.getStatusCode().value(), model);
                    } else {
                        log.warn("Gemini so'rovi muvaffaqiyatsiz (model={}): {}", model, e.getClass().getSimpleName());
                    }
                });
    }

    private static Result parse(JsonNode root) {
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
}
