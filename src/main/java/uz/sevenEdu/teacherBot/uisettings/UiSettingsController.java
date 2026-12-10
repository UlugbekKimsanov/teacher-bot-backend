package uz.sevenEdu.teacherBot.uisettings;

import lombok.RequiredArgsConstructor;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.common.service.FileStorageService;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Ilova ko'rinish sozlamalari:
 *  - GET    /api/v1/ui-settings — public; mobil ilova "Tillar" sahifasi fonini oladi;
 *  - POST   /api/v1/admin/ui-settings/languages-background — fon rasmini yuklash (admin);
 *  - DELETE /api/v1/admin/ui-settings/languages-background — fonni olib tashlash (admin).
 */
@RestController
@RequiredArgsConstructor
public class UiSettingsController {

    private final UiSettingsRepository repository;
    private final UserRepository userRepository;
    private final FileStorageService fileStorageService;

    @GetMapping("/api/v1/ui-settings")
    public Mono<ApiResponse<UiSettings>> get() {
        return load().map(s -> ApiResponse.ok(toPublic(s)));
    }

    @PostMapping(value = "/api/v1/admin/ui-settings/languages-background",
            consumes = "multipart/form-data")
    public Mono<ApiResponse<UiSettings>> uploadLanguagesBackground(
            Authentication auth, @RequestPart("file") FilePart file) {
        return requireAdmin(auth).then(Mono.defer(() -> load()
                .flatMap(s -> fileStorageService
                        .saveUiImage("languages_bg", file, s.getLanguagesBackground())
                        .flatMap(path -> {
                            s.setLanguagesBackground(path);
                            s.setUpdatedAt(LocalDateTime.now());
                            return repository.save(s);
                        }))
                .map(saved -> ApiResponse.ok("Saqlandi", toPublic(saved)))));
    }

    @DeleteMapping("/api/v1/admin/ui-settings/languages-background")
    public Mono<ApiResponse<UiSettings>> deleteLanguagesBackground(Authentication auth) {
        return requireAdmin(auth).then(Mono.defer(() -> load()
                .flatMap(s -> {
                    String old = s.getLanguagesBackground();
                    s.setLanguagesBackground(null);
                    s.setUpdatedAt(LocalDateTime.now());
                    return repository.save(s)
                            .flatMap(saved -> (old == null
                                    ? Mono.<Void>empty()
                                    : fileStorageService.deleteStoredFiles(List.of(old)))
                                    .thenReturn(saved));
                })
                .map(saved -> ApiResponse.ok("O'chirildi", toPublic(saved)))));
    }

    /** Qator yo'q bo'lsa (migratsiya seed qiladi, lekin ehtiyot uchun) — bo'sh sozlama. */
    private Mono<UiSettings> load() {
        return repository.findById(1)
                .switchIfEmpty(Mono.fromSupplier(() -> UiSettings.builder().id(1).build()));
    }

    private UiSettings toPublic(UiSettings s) {
        return UiSettings.builder()
                .id(s.getId())
                .languagesBackground(fileStorageService.toPublicUrl(s.getLanguagesBackground()))
                .updatedAt(s.getUpdatedAt())
                .build();
    }

    private Mono<Void> requireAdmin(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long userId)) {
            return Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi"));
        }
        return userRepository.findById(userId)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi")))
                .flatMap(user -> user.getRole() != UserRole.ADMIN && user.getRole() != UserRole.HEAD_ADMIN
                        ? Mono.<Void>error(new ForbiddenException("Faqat admin uchun"))
                        : Mono.<Void>empty());
    }
}
