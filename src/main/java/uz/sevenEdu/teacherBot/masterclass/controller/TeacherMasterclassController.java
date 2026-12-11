package uz.sevenEdu.teacherBot.masterclass.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.masterclass.dto.MasterclassDto;
import uz.sevenEdu.teacherBot.masterclass.service.MasterclassService;

import java.util.List;

/** Ustoz paneli: menga biriktirilgan masterklasslar. */
@RestController
@RequestMapping("/api/v1/teacher/masterclasses")
@RequiredArgsConstructor
public class TeacherMasterclassController {

    private final MasterclassService masterclassService;

    @GetMapping
    public Mono<ApiResponse<List<MasterclassDto>>> mine(Authentication auth) {
        return masterclassService.requireTeacher(auth)
                .flatMap(u -> masterclassService.listForTeacher(u.getId()))
                .map(ApiResponse::ok);
    }
}
