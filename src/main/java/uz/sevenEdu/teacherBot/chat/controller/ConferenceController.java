package uz.sevenEdu.teacherBot.chat.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.chat.config.GroupChatWebSocketHandler;
import uz.sevenEdu.teacherBot.chat.repository.CourseChatMessageRepository;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.chat.service.ChatService;
import uz.sevenEdu.teacherBot.chat.service.JitsiService;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.util.Map;

/**
 * Video konferensiyaga kirish havolasi. Har foydalanuvchiga alohida beriladi:
 * kursning ustozi moderator bo'lib kiradi, o'quvchi — oddiy ishtirokchi (JaaS rejimida).
 */
@RestController
@RequestMapping("/api/v1/chat/conference")
@RequiredArgsConstructor
public class ConferenceController {

    private final CourseChatMessageRepository courseChatMessageRepository;
    private final ChatService chatService;
    private final JitsiService jitsiService;
    private final UserRepository userRepository;
    private final GroupChatWebSocketHandler groupChat;

    @GetMapping("/{messageId}/join")
    public Mono<ApiResponse<Map<String, Object>>> join(Authentication auth, @PathVariable Long messageId) {
        if (auth == null || !(auth.getPrincipal() instanceof Long userId)) {
            return Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi"));
        }
        return courseChatMessageRepository.findById(messageId)
                .filter(m -> "conference".equals(m.getMessageType()))
                .switchIfEmpty(Mono.error(new NotFoundException("Konferensiya topilmadi")))
                .flatMap(m -> {
                    if (!Boolean.TRUE.equals(m.getConferenceActive())) {
                        return Mono.error(new NotFoundException("Konferensiya tugagan"));
                    }
                    Long courseId = m.getCourseId();
                    Mono<Boolean> isTeacher = chatService.roleOf(userId)
                            .defaultIfEmpty(UserRole.STUDENT)
                            .flatMap(role -> role == UserRole.TEACHER
                                    ? chatService.isTeacherOfCourse(courseId, userId)
                                    : Mono.just(false));
                    return isTeacher.flatMap(teacher -> {
                        Mono<Boolean> allowed = teacher
                                ? Mono.just(true)
                                : chatService.isMemberOfCourse(courseId, userId);
                        return allowed.flatMap(ok -> {
                            if (!ok) return Mono.error(new ForbiddenException("Siz bu kurs a'zosi emassiz"));
                            // O'quvchi ustozdan oldin kira olmaydi: Jitsi'da birinchi kirgan moderator
                            // bo'ladi, shuning uchun xonani doim ustoz ochishi kerak.
                            if (!teacher && m.getConferenceHostJoinedAt() == null) {
                                return Mono.error(new BadRequestException(
                                        "Ustoz hali konferensiyaga kirmadi. U kirgach, tugma ochiladi."));
                            }
                            Mono<Void> markHost = teacher
                                    ? chatService.markConferenceHostJoined(m)
                                        .doOnNext(dto -> groupChat.broadcastToRoom(courseId, dto))
                                        .then()
                                    : Mono.empty();
                            return markHost.then(userRepository.findById(userId)).flatMap(u -> {
                                // Davomat: faqat o'quvchilar hisoblanadi (ustoz/admin/mehmon emas);
                                // takroriy kirishda ham bitta qator (ON CONFLICT DO NOTHING).
                                Mono<Void> attendance = !teacher && u.getRole() == UserRole.STUDENT
                                        && !GuestUtil.isGuest(userId)
                                        ? chatService.recordConferenceParticipant(m.getId(), userId)
                                        : Mono.empty();
                                return attendance.then(Mono.fromCallable(() -> {
                                    String name = ((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                                            + (u.getLastName() == null ? "" : u.getLastName())).trim();
                                    String url = jitsiService.joinUrl(m.getConferenceUrl(), userId, name,
                                            u.getEmail(), teacher);
                                    return Map.<String, Object>of(
                                            "url", url,
                                            "moderator", teacher,
                                            "jaas", jitsiService.isJaas());
                                }));
                            });
                        });
                    });
                })
                .map(ApiResponse::ok);
    }
}
