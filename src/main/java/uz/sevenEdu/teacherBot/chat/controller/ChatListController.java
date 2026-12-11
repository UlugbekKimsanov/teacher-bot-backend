package uz.sevenEdu.teacherBot.chat.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.chat.dto.ChatListItemDto;
import uz.sevenEdu.teacherBot.chat.dto.ChatSettingsDto;
import uz.sevenEdu.teacherBot.chat.service.ChatListService;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;

import java.util.List;

/**
 * Chatlar ro'yxati va kurs guruh chati sozlamalari:
 *  - GET    /api/v1/chat/list
 *  - GET    /api/v1/chat/group/{courseId}/settings
 *  - POST   /api/v1/chat/group/{courseId}/avatar      (multipart "file")
 *  - DELETE /api/v1/chat/group/{courseId}/avatar
 *  - POST   /api/v1/chat/group/{courseId}/background  (multipart "file")
 *  - DELETE /api/v1/chat/group/{courseId}/background
 *  - POST   /api/v1/chat/media?courseId={id}           (multipart "file") — chat biriktirmasi
 */
@RestController
@RequestMapping("/api/v1/chat")
@RequiredArgsConstructor
public class ChatListController {

    private final ChatListService chatListService;

    @GetMapping("/list")
    public Mono<ApiResponse<List<ChatListItemDto>>> list(Authentication auth) {
        return userId(auth).flatMap(chatListService::list).map(ApiResponse::ok);
    }

    @GetMapping("/group/{courseId}/settings")
    public Mono<ApiResponse<ChatSettingsDto>> settings(Authentication auth, @PathVariable Long courseId) {
        return userId(auth).flatMap(uid -> chatListService.getSettings(courseId, uid)).map(ApiResponse::ok);
    }

    @GetMapping("/group/{courseId}/members")
    public Mono<ApiResponse<java.util.Map<String, Object>>> members(Authentication auth, @PathVariable Long courseId) {
        return userId(auth).flatMap(uid -> chatListService.members(courseId, uid)).map(ApiResponse::ok);
    }

    @PostMapping(value = "/group/{courseId}/avatar", consumes = "multipart/form-data")
    public Mono<ApiResponse<ChatSettingsDto>> uploadAvatar(Authentication auth, @PathVariable Long courseId,
                                                           @RequestPart("file") FilePart file) {
        return userId(auth)
                .flatMap(uid -> chatListService.updateImage(courseId, uid, ChatListService.KIND_AVATAR, file))
                .map(dto -> ApiResponse.ok("Saqlandi", dto));
    }

    @DeleteMapping("/group/{courseId}/avatar")
    public Mono<ApiResponse<ChatSettingsDto>> deleteAvatar(Authentication auth, @PathVariable Long courseId) {
        return userId(auth)
                .flatMap(uid -> chatListService.deleteImage(courseId, uid, ChatListService.KIND_AVATAR))
                .map(dto -> ApiResponse.ok("O'chirildi", dto));
    }

    @PostMapping(value = "/group/{courseId}/background", consumes = "multipart/form-data")
    public Mono<ApiResponse<ChatSettingsDto>> uploadBackground(Authentication auth, @PathVariable Long courseId,
                                                               @RequestPart("file") FilePart file) {
        return userId(auth)
                .flatMap(uid -> chatListService.updateImage(courseId, uid, ChatListService.KIND_BACKGROUND, file))
                .map(dto -> ApiResponse.ok("Saqlandi", dto));
    }

    @DeleteMapping("/group/{courseId}/background")
    public Mono<ApiResponse<ChatSettingsDto>> deleteBackground(Authentication auth, @PathVariable Long courseId) {
        return userId(auth)
                .flatMap(uid -> chatListService.deleteImage(courseId, uid, ChatListService.KIND_BACKGROUND))
                .map(dto -> ApiResponse.ok("O'chirildi", dto));
    }

    @PostMapping(value = "/media", consumes = "multipart/form-data")
    public Mono<ApiResponse<java.util.Map<String, Object>>> uploadMedia(Authentication auth,
                                                                       @RequestParam Long courseId,
                                                                       @RequestPart("file") FilePart file) {
        return userId(auth)
                .flatMap(uid -> chatListService.uploadMedia(courseId, uid, file))
                .map(ApiResponse::ok);
    }

    private Mono<Long> userId(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long userId)) {
            return Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi"));
        }
        return Mono.just(userId);
    }
}
