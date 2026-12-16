package uz.sevenEdu.teacherBot.aiteacher.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.aiteacher.dto.AiTeacherDtos.AskRequest;
import uz.sevenEdu.teacherBot.aiteacher.dto.AiTeacherDtos.AskResponse;
import uz.sevenEdu.teacherBot.aiteacher.dto.AiTeacherDtos.HistoryDto;
import uz.sevenEdu.teacherBot.aiteacher.dto.AiTeacherDtos.ReportRequest;
import uz.sevenEdu.teacherBot.aiteacher.service.AiTeacherService;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;

/** "AI ustoz": dars bo'yicha til o'rganishga oid savollarga AI javoblari. Barcha yo'llar avtorizatsiya talab qiladi. */
@RestController
@RequestMapping("/api/v1/ai-teacher")
@RequiredArgsConstructor
public class AiTeacherController {

    private final AiTeacherService aiTeacherService;

    @GetMapping("/lessons/{lessonId}/messages")
    public Mono<ApiResponse<HistoryDto>> messages(Authentication auth, @PathVariable Long lessonId) {
        return aiTeacherService.requireUser(auth)
                .flatMap(u -> aiTeacherService.history(u, lessonId))
                .map(ApiResponse::ok);
    }

    @PostMapping("/lessons/{lessonId}/ask")
    public Mono<ApiResponse<AskResponse>> ask(Authentication auth, @PathVariable Long lessonId,
                                              @RequestBody(required = false) AskRequest body) {
        String question = body == null ? null : body.getQuestion();
        return aiTeacherService.requireUser(auth)
                .flatMap(u -> aiTeacherService.ask(u, lessonId, question))
                .map(ApiResponse::ok);
    }

    @PostMapping("/messages/{id}/report")
    public Mono<ApiResponse<Void>> report(Authentication auth, @PathVariable Long id,
                                          @RequestBody(required = false) ReportRequest body) {
        String reason = body == null ? null : body.getReason();
        return aiTeacherService.requireUser(auth)
                .flatMap(u -> aiTeacherService.report(u, id, reason))
                .then(Mono.just(ApiResponse.<Void>ok("Rahmat, xabar yuborildi", null)));
    }
}
