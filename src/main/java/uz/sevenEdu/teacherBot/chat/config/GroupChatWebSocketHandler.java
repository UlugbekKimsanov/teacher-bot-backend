package uz.sevenEdu.teacherBot.chat.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import uz.sevenEdu.teacherBot.chat.dto.ChatMessageDto;
import uz.sevenEdu.teacherBot.chat.service.ChatService;
import uz.sevenEdu.teacherBot.common.service.FileStorageService;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.security.JwtUtil;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Kurs guruh chati — bitta kursga a'zo barcha o'quvchi va o'qituvchilar
 * yagona xonada yozishadi. Xona kaliti = courseId.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GroupChatWebSocketHandler implements WebSocketHandler {

    private final JwtUtil jwtUtil;
    private final ChatService chatService;
    private final ObjectMapper objectMapper;
    private final FileStorageService fileStorageService;

    // Room key = courseId -> list of sinks
    private final Map<Long, List<Sinks.Many<Object>>> roomSinks = new ConcurrentHashMap<>();

    @Override
    public Mono<Void> handle(WebSocketSession session) {
        String query = session.getHandshakeInfo().getUri().getQuery();
        Map<String, String> params = parseQuery(query);

        String token = params.get("token");
        String courseIdStr = params.get("courseId");

        if (token == null || courseIdStr == null || !jwtUtil.isTokenValid(token)) {
            return session.close();
        }

        final Long userId = jwtUtil.extractUserId(token);
        final Long courseId;
        try {
            courseId = Long.parseLong(courseIdStr);
        } catch (NumberFormatException e) {
            return session.close();
        }
        if (userId == null) return session.close();

        // Rol DB'dan olinadi — JWT ichidagi rol o'zgargan bo'lishi mumkin.
        // Ustoz huquqi (konferensiya) faqat shu kursning ustoziga beriladi.
        return chatService.roleOf(userId)
                .map(java.util.Optional::of)
                .defaultIfEmpty(java.util.Optional.empty())
                .flatMap(roleOpt -> {
                    if (roleOpt.isEmpty()) return session.close();
                    // Admin barcha guruh chatlarining a'zosi; xabarlari "admin" roli bilan,
                    // konferensiya boshlay olmaydi (faqat "teacher").
                    if (ChatService.isAdminRole(roleOpt.get())) {
                        return chatService.userFullName(userId)
                                .flatMap(name -> setupSession(session, courseId, userId, "admin", name));
                    }
                    boolean teacherRole = roleOpt.get() == UserRole.TEACHER;
                    Mono<Boolean> teacherOfCourse = teacherRole
                            ? chatService.isTeacherOfCourse(courseId, userId)
                            : Mono.just(false);
                    return teacherOfCourse.flatMap(isTeacher -> {
                        // Faqat kurs a'zolari (o'quvchi yoki o'qituvchi) kira oladi
                        Mono<Boolean> member = isTeacher
                                ? Mono.just(true)
                                : chatService.isMemberOfCourse(courseId, userId);
                        return member.flatMap(isMember -> {
                            if (!isMember) return session.close();
                            String senderRole = isTeacher ? "teacher" : "user";
                            return chatService.userFullName(userId)
                                    .flatMap(name -> setupSession(session, courseId, userId, senderRole, name));
                        });
                    });
                });
    }

    private Mono<Void> setupSession(WebSocketSession session, Long courseId, Long senderId,
                                    String senderRole, String senderName) {
        Sinks.Many<Object> sink = Sinks.many().multicast().onBackpressureBuffer();
        roomSinks.computeIfAbsent(courseId, k -> new CopyOnWriteArrayList<>()).add(sink);

        Flux<ChatMessageDto> history = chatService.getGroupHistory(courseId);
        Flux<Object> live = sink.asFlux();

        Flux<WebSocketMessage> outbound = Flux.concat(
                history.collectList().flatMapMany(list -> {
                    ChatMessageDto historyMsg = ChatMessageDto.builder()
                            .type("history")
                            .text(toJson(list))
                            .build();
                    return Flux.just(session.textMessage(toJson(historyMsg)));
                }),
                live.map(msg -> session.textMessage(toJson(msg)))
        );

        Mono<Void> inbound = session.receive()
                .filter(msg -> msg.getType() == WebSocketMessage.Type.TEXT)
                .flatMap(msg -> handleIncoming(msg.getPayloadAsText(), courseId, senderId, senderRole, senderName))
                .then();

        return Mono.zip(session.send(outbound), inbound)
                .doFinally(sig -> {
                    List<Sinks.Many<Object>> sinks = roomSinks.get(courseId);
                    if (sinks != null) {
                        sinks.remove(sink);
                        if (sinks.isEmpty()) roomSinks.remove(courseId);
                    }
                })
                .then();
    }

    private Mono<Void> handleIncoming(String payload, Long courseId, Long senderId,
                                      String senderRole, String senderName) {
        try {
            JsonNode node = objectMapper.readTree(payload);

            String action = node.hasNonNull("action") ? node.get("action").asText() : null;
            boolean isTeacher = "teacher".equalsIgnoreCase(senderRole);

            if ("conference_start".equals(action)) {
                if (!isTeacher) return Mono.empty();
                String note = node.hasNonNull("note") ? node.get("note").asText().trim() : null;
                if (note != null && note.length() > 300) note = note.substring(0, 300);
                String scheduledAt = node.hasNonNull("scheduledAt") ? node.get("scheduledAt").asText() : null;
                return chatService.startConference(courseId, senderId, senderName, note, scheduledAt)
                        .doOnNext(saved -> broadcastToRoom(courseId, saved))
                        .then();
            }
            if ("conference_end".equals(action)) {
                if (!isTeacher) return Mono.empty();
                return chatService.endConference(courseId, senderId, senderName)
                        .doOnNext(saved -> broadcastToRoom(courseId, saved))
                        .then();
            }

            String rawText = node.hasNonNull("text") ? node.get("text").asText().trim() : "";
            final String text = rawText.length() > ChatWebSocketHandler.MAX_TEXT_LENGTH
                    ? rawText.substring(0, ChatWebSocketHandler.MAX_TEXT_LENGTH)
                    : rawText;

            return ChatWebSocketHandler.resolveMedia(fileStorageService, courseId, node)
                    .flatMap(media -> {
                        if (text.isBlank() && media.path() == null) return Mono.<ChatMessageDto>empty();
                        return chatService.saveGroupMessage(courseId, senderId, senderRole, senderName, text,
                                media.path(), media.type(), media.name());
                    })
                    .doOnNext(saved -> broadcastToRoom(courseId, saved))
                    .then();
        } catch (Exception e) {
            log.error("Error processing group chat message", e);
            return Mono.empty();
        }
    }

    /** Kurs guruh chatidagi barcha ulangan foydalanuvchilarga xabar yuboradi. */
    public void broadcastToRoom(Long courseId, ChatMessageDto msg) {
        emitToRoom(courseId, msg);
    }

    /**
     * Guruh sozlamalari o'zgardi — ulangan barchaga
     * {"type":"settings","avatarUrl":...,"backgroundUrl":...} yuboriladi.
     */
    public void broadcastSettings(Long courseId, String avatarUrl, String backgroundUrl) {
        Map<String, Object> event = new java.util.LinkedHashMap<>();
        event.put("type", "settings");
        event.put("avatarUrl", avatarUrl);
        event.put("backgroundUrl", backgroundUrl);
        emitToRoom(courseId, event);
    }

    private void emitToRoom(Long courseId, Object event) {
        List<Sinks.Many<Object>> sinks = roomSinks.get(courseId);
        if (sinks != null) {
            for (Sinks.Many<Object> sink : sinks) {
                sink.tryEmitNext(event);
            }
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private Map<String, String> parseQuery(String query) {
        Map<String, String> map = new ConcurrentHashMap<>();
        if (query == null) return map;
        for (String param : query.split("&")) {
            String[] kv = param.split("=", 2);
            if (kv.length == 2) map.put(kv[0], kv[1]);
        }
        return map;
    }
}
