package uz.sevenEdu.teacherBot.masterclass.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.masterclass.dto.MasterclassDto;
import uz.sevenEdu.teacherBot.masterclass.dto.MasterclassRequest;
import uz.sevenEdu.teacherBot.masterclass.dto.RecordingRequest;
import uz.sevenEdu.teacherBot.masterclass.dto.SubscriptionGrantRequest;
import uz.sevenEdu.teacherBot.masterclass.service.MasterclassService;
import uz.sevenEdu.teacherBot.masterclass.service.MasterclassSubscriptionService;

import java.util.List;
import java.util.Map;

/** Admin (ADMIN/HEAD_ADMIN): masterklasslarni boshqarish. */
@RestController
@RequestMapping("/api/v1/admin/masterclasses")
@RequiredArgsConstructor
public class AdminMasterclassController {

    private final MasterclassService masterclassService;
    private final MasterclassSubscriptionService subscriptionService;

    @GetMapping
    public Mono<ApiResponse<List<MasterclassDto>>> list(Authentication auth) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.listForAdmin())
                .map(ApiResponse::ok);
    }

    @PostMapping
    public Mono<ApiResponse<MasterclassDto>> create(Authentication auth, @RequestBody MasterclassRequest req) {
        return masterclassService.requireAdmin(auth)
                .flatMap(admin -> masterclassService.create(admin.getId(), req))
                .map(ApiResponse::ok);
    }

    @PutMapping("/{id}")
    public Mono<ApiResponse<MasterclassDto>> update(Authentication auth, @PathVariable Long id,
                                                    @RequestBody MasterclassRequest req) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.update(id, req))
                .map(ApiResponse::ok);
    }

    @DeleteMapping("/{id}")
    public Mono<ApiResponse<Map<String, Object>>> delete(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.delete(id))
                .map(ApiResponse::ok);
    }

    @PostMapping("/{id}/start")
    public Mono<ApiResponse<MasterclassDto>> start(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.start(id))
                .map(ApiResponse::ok);
    }

    @PostMapping("/{id}/end")
    public Mono<ApiResponse<MasterclassDto>> end(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.end(id))
                .map(ApiResponse::ok);
    }

    @PatchMapping("/{id}/recording")
    public Mono<ApiResponse<MasterclassDto>> recording(Authentication auth, @PathVariable Long id,
                                                       @RequestBody RecordingRequest req) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.setRecording(id, req == null ? null : req.getRecordingUrl()))
                .map(ApiResponse::ok);
    }

    /** Ustoz rasmi (JPG/PNG/WebP, ≤5 MB). Bo'lsa ustoz-user avataridan ustun turadi. */
    @PostMapping(value = "/{id}/photo", consumes = "multipart/form-data")
    public Mono<ApiResponse<MasterclassDto>> uploadPhoto(Authentication auth, @PathVariable Long id,
                                                         @RequestPart("file") FilePart file) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.setTeacherPhoto(id, file))
                .map(ApiResponse::ok);
    }

    @DeleteMapping("/{id}/photo")
    public Mono<ApiResponse<MasterclassDto>> deletePhoto(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.clearTeacherPhoto(id))
                .map(ApiResponse::ok);
    }

    @GetMapping("/{id}/participants")
    public Mono<ApiResponse<List<Map<String, Object>>>> participants(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireAdmin(auth)
                .then(masterclassService.participants(id))
                .map(ApiResponse::ok);
    }

    // ── Obunalar ────────────────────────────────────────────

    @GetMapping("/subscriptions")
    public Mono<ApiResponse<List<Map<String, Object>>>> subscriptions(Authentication auth) {
        return masterclassService.requireAdmin(auth)
                .then(subscriptionService.list())
                .map(ApiResponse::ok);
    }

    @PostMapping("/subscriptions")
    public Mono<ApiResponse<Map<String, Object>>> grantSubscription(Authentication auth,
                                                                   @RequestBody SubscriptionGrantRequest req) {
        return masterclassService.requireAdmin(auth)
                .flatMap(admin -> subscriptionService.grantByAdmin(admin.getId(),
                        req == null ? null : req.getUserId(), req == null ? null : req.getDays()))
                .map(ApiResponse::ok);
    }

    @DeleteMapping("/subscriptions/{id}")
    public Mono<ApiResponse<Map<String, Object>>> cancelSubscription(Authentication auth, @PathVariable Long id) {
        return masterclassService.requireAdmin(auth)
                .then(subscriptionService.cancel(id))
                .map(ApiResponse::ok);
    }
}
