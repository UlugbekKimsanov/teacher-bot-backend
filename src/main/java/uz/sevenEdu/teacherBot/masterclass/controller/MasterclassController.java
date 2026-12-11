package uz.sevenEdu.teacherBot.masterclass.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.masterclass.dto.MasterclassDto;
import uz.sevenEdu.teacherBot.masterclass.service.MasterclassService;

import java.util.List;
import java.util.Map;

/** Foydalanuvchi uchun masterklasslar: ro'yxat, eslatma, Jitsi xonasiga kirish. */
@RestController
@RequestMapping("/api/v1/masterclasses")
@RequiredArgsConstructor
public class MasterclassController {

    private final MasterclassService masterclassService;

    @GetMapping
    public Mono<ApiResponse<List<MasterclassDto>>> list(Authentication auth,
                                                        @RequestParam(required = false, defaultValue = "all") String filter) {
        return masterclassService.requireUser(auth)
                .flatMap(u -> masterclassService.listForUser(u, filter))
                .map(ApiResponse::ok);
    }

    /** Avtorizatsiyasiz ham ishlaydi (landing): u holda subscribed=false, expiresAt=null. */
    @GetMapping("/info")
    public Mono<ApiResponse<Map<String, Object>>> info(Authentication auth) {
        Mono<java.util.Optional<uz.sevenEdu.teacherBot.user.entity.BaseUser>> user =
                auth != null && auth.getPrincipal() instanceof Long
                        ? masterclassService.requireUser(auth).map(java.util.Optional::of)
                                .onErrorReturn(java.util.Optional.empty())
                        : Mono.just(java.util.Optional.empty());
        return user.flatMap(u -> masterclassService.info(u.orElse(null)))
                .map(ApiResponse::ok);
    }

    @GetMapping("/{id}/recording")
    public Mono<ApiResponse<Map<String, Object>>> recording(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireUser(auth)
                .flatMap(u -> masterclassService.recording(u, id))
                .map(ApiResponse::ok);
    }

    @PostMapping("/{id}/reminder")
    public Mono<ApiResponse<Map<String, Object>>> addReminder(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireUser(auth)
                .flatMap(u -> masterclassService.setReminder(u, id, true))
                .map(ApiResponse::ok);
    }

    @DeleteMapping("/{id}/reminder")
    public Mono<ApiResponse<Map<String, Object>>> removeReminder(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireUser(auth)
                .flatMap(u -> masterclassService.setReminder(u, id, false))
                .map(ApiResponse::ok);
    }

    @GetMapping("/{id}/join")
    public Mono<ApiResponse<Map<String, Object>>> join(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireUser(auth)
                .flatMap(u -> masterclassService.join(u, id))
                .map(ApiResponse::ok);
    }
}
