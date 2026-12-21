package uz.sevenEdu.teacherBot.lesson.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.service.FileStorageService;
import uz.sevenEdu.teacherBot.lesson.dto.*;
import uz.sevenEdu.teacherBot.lesson.entity.Exercise;
import uz.sevenEdu.teacherBot.lesson.entity.ExerciseBlank;
import uz.sevenEdu.teacherBot.lesson.entity.Lesson;
import uz.sevenEdu.teacherBot.lesson.entity.TeacherQuestion;
import uz.sevenEdu.teacherBot.lesson.entity.UserLesson;
import uz.sevenEdu.teacherBot.lesson.repository.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class LessonServiceImpl implements LessonService {
    /** Bo'limni o'tgan hisoblash uchun minimal foiz. */
    private static final int PASS_PERCENT = 50;

    private final LessonRepository lessonRepository;
    private final VocabularyRepository vocabularyRepository;
    private final QuestionRepository questionRepository;
    private final ExerciseRepository exerciseRepository;
    private final ExerciseBlankRepository exerciseBlankRepository;
    private final TeacherQuestionRepository teacherQuestionRepository;
    private final UserLessonRepository userLessonRepository;
    private final AudiobookRepository audiobookRepository;
    private final FileStorageService fileStorageService;
    private final uz.sevenEdu.teacherBot.common.service.VideoLinkSigner videoLinkSigner;
    private final uz.sevenEdu.teacherBot.rating.repository.PointsRepository pointsRepository;
    private final uz.sevenEdu.teacherBot.rating.service.AchievementService achievementService;
    private final uz.sevenEdu.teacherBot.chat.repository.CourseTeacherRepository courseTeacherRepository;
    private final uz.sevenEdu.teacherBot.user.repository.UserRepository userRepository;
    private final uz.sevenEdu.teacherBot.course.repository.CourseRepository courseRepository;
    private final LessonAccessService lessonAccessService;

    /**
     * Darslar ro'yxati va qulflar ({@link LessonAccessService} qoidasi):
     * premium kursda dastlabki N ta dars hammaga ochiq ({@code preview=true} — kurs akkauntda
     * bo'lmasa), qolganlari kurs akkauntda bo'lgunicha {@code lockReason=PURCHASE}.
     * Progressi saqlanadigan foydalanuvchi uchun ochiq darslar ketma-ket ochiladi
     * (oldingisi tugatilmagan bo'lsa {@code lockReason=PREVIOUS}); mehmon/anonim progressi
     * saqlanmaydi — ularga ketma-ketlik qo'llanmaydi.
     */
    @Override
    public Flux<LessonDetailDto> getLessonsByCourse(Long courseId, Long userId) {
        boolean tracked = userId != null && !uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId);
        Mono<List<UserLesson>> userLessonsMono = tracked
                ? userLessonRepository.findByUserIdAndCourseId(userId, courseId).collectList()
                : Mono.just(List.of());
        return Mono.zip(
                        lessonRepository.findByCourseIdOrderByOrderIndex(courseId).collectList(),
                        lessonAccessService.courseAccess(userId, courseId),
                        userLessonsMono)
                .flatMapMany(t -> {
                    List<Lesson> lessons = t.getT1();
                    LessonAccessService.CourseAccess access = t.getT2();
                    Map<Long, UserLesson> byLesson = new java.util.HashMap<>();
                    for (UserLesson ul : t.getT3()) byLesson.put(ul.getLessonId(), ul);
                    int free = lessonAccessService.freeLessons();

                    List<LessonDetailDto> result = new ArrayList<>(lessons.size());
                    for (int i = 0; i < lessons.size(); i++) {
                        Lesson lesson = lessons.get(i);
                        UserLesson ul = byLesson.get(lesson.getId());
                        boolean completed = ul != null && Boolean.TRUE.equals(ul.getIsCompleted());
                        String lockReason = null;
                        boolean preview = false;
                        if (!access.contentOpen(i + 1, free)) {
                            lockReason = LessonAccessService.LOCK_PURCHASE;
                        } else {
                            preview = access.premium() && !access.owned();
                            if (tracked && i > 0) {
                                UserLesson prev = byLesson.get(lessons.get(i - 1).getId());
                                if (prev == null || !Boolean.TRUE.equals(prev.getIsCompleted())) {
                                    lockReason = LessonAccessService.LOCK_PREVIOUS;
                                }
                            }
                        }
                        LessonDetailDto dto = buildBasicDto(lesson, lockReason == null, completed, ul);
                        dto.setLockReason(lockReason);
                        dto.setPreview(preview);
                        result.add(dto);
                    }
                    return Flux.fromIterable(result);
                });
    }

    /** Dars kontentiga kirish yo'q bo'lsa 403 (topshiriqlar va savol uchun). */
    private Mono<Void> requireLessonAccess(Long lessonId, Long userId) {
        return lessonRepository.findById(lessonId)
                .switchIfEmpty(Mono.error(new NotFoundException("Dars topilmadi")))
                .flatMap(lesson -> lessonAccessService.requireContentAccess(userId, lesson));
    }

    @Override
    public Mono<LessonDetailDto> getLessonById(Long lessonId, Long userId) {
        return lessonRepository.findById(lessonId)
                .switchIfEmpty(Mono.error(new NotFoundException("Dars topilmadi")))
                // Kontent (video havolasi, lug'at, test, mashq) faqat kirish huquqi borga beriladi
                .flatMap(lesson -> lessonAccessService.gate(userId, null, lesson)
                        .flatMap(gate -> gate.open()
                                ? Mono.just(reactor.util.function.Tuples.of(lesson, gate))
                                : Mono.error(new uz.sevenEdu.teacherBot.common.exception.ForbiddenException(
                                        LessonAccessService.LOCKED_MESSAGE))))
                .flatMap(lessonAndGate -> {
                    Lesson lesson = lessonAndGate.getT1();
                    boolean nextLocked = lessonAndGate.getT2().nextLocked();
                    Mono<UserLesson> ulMono = userId != null
                            ? userLessonRepository.findByUserIdAndLessonId(userId, lessonId)
                                .defaultIfEmpty(UserLesson.builder().build())
                            : Mono.just(UserLesson.builder().build());

                    Mono<Long> nextLessonIdMono = lessonRepository
                            .findNextLessonInCourse(lesson.getCourseId(), lesson.getOrderIndex())
                            .map(Lesson::getId)
                            .defaultIfEmpty(0L);

                    // Video muallifi: avval kursning author maydoni, bo'lmasa
                    // kursga biriktirilgan birinchi ustozning ismi.
                    Mono<String> teacherNameMono = courseRepository
                            .findById(lesson.getCourseId())
                            .flatMap(course -> {
                                if (course.getAuthor() != null && !course.getAuthor().isBlank()) {
                                    return Mono.just(course.getAuthor().trim());
                                }
                                return courseTeacherRepository
                                        .findByCourseId(lesson.getCourseId())
                                        .next()
                                        .flatMap(ct -> userRepository.findById(ct.getTeacherId()))
                                        .map(u -> ((u.getFirstName() != null ? u.getFirstName() : "") + " "
                                                + (u.getLastName() != null ? u.getLastName() : "")).trim());
                            })
                            .defaultIfEmpty("");

                    // Video fayl hajmlari (stat — bloklovchi, shuning uchun boundedElastic'da)
                    Mono<VideoFiles> videoFilesMono = Mono.fromCallable(() -> videoFiles(lesson))
                            .subscribeOn(Schedulers.boundedElastic())
                            .onErrorReturn(VideoFiles.EMPTY);

                    return Mono.zip(
                            vocabularyRepository.findByLessonIdOrderByOrderIndex(lessonId).collectList(),
                            questionRepository.findByLessonId(lessonId).collectList(),
                            loadExerciseDtos(lessonId),
                            ulMono,
                            nextLessonIdMono,
                            audiobookRepository.findByLessonIdOrderByOrderIndex(lessonId).collectList(),
                            teacherNameMono
                    ).zipWith(videoFilesMono).map(withFiles -> {
                        var tuple = withFiles.getT1();
                        VideoFiles files = withFiles.getT2();
                        Long nextId = tuple.getT5() == 0L ? null : tuple.getT5();
                        UserLesson ul = tuple.getT4();
                        boolean completed = ul.getIsCompleted() != null && ul.getIsCompleted();
                        // Kirish huquqi yuqorida tekshirildi — youtubeId ham, video havolasi ham beriladi.
                        String youtubeId = lesson.getYoutubeId();
                        return LessonDetailDto.builder()
                            .id(lesson.getId())
                            .courseId(lesson.getCourseId())
                            .title(lesson.getName())
                            .description(lesson.getDescription())
                            .coverImage(fileStorageService.toPublicUrl(lesson.getCoverImage()))
                            // Video havolasi muddatli imzo bilan (nginx secure_link); tashqi URL o'zgarmaydi
                            .videoUrl(videoLinkSigner.sign(fileStorageService.toPublicUrl(lesson.getVideoUrl())))
                            .videoUrlLow(files.lowUrl())
                            .videoSize(files.videoSize())
                            .videoLowSize(files.lowSize())
                            .youtubeId(youtubeId)
                            .orderIndex(lesson.getOrderIndex())
                            .durationSec(lesson.getDurationSec())
                            .completed(completed)
                            .vocabScore(ul.getVocabScore())
                            .testScore(ul.getTestScore())
                            .exerciseScore(ul.getExerciseScore())
                            .nextLessonId(completed ? nextId : null)
                            // Keyingi dars kurs akkauntda bo'lmagani uchun yopiq (bepul darslar tugadi)
                            .nextLessonLocked(completed && nextId != null && nextLocked)
                            .teacherName(tuple.getT7().isBlank() ? null : tuple.getT7())
                            .vocabulary(tuple.getT1().stream().map(v -> LessonDetailDto.VocabDto.builder()
                                    .id(v.getId()).phraseUz(v.getTranslationUz()).phraseEn(v.getTranslationTarget()).build()).toList())
                            .questions(tuple.getT2().stream().map(q -> LessonDetailDto.QuestionDto.builder()
                                    .id(q.getId()).questionText(q.getQuestionText())
                                    .optionA(q.getOptionA()).optionB(q.getOptionB()).optionC(q.getOptionC()).optionD(q.getOptionD()).build()).toList())
                            .exercises(tuple.getT3())
                            .audiobooks(tuple.getT6().stream().map(a -> LessonDetailDto.AudiobookDto.builder()
                                    .id(a.getId()).title(a.getTitle())
                                    .description(a.getDescription())
                                    .url(fileStorageService.toPublicUrl(a.getFilePath()))
                                    .pdfUrl(fileStorageService.toPublicUrl(a.getPdfPath()))
                                    .build()).toList())
                            .build();
                    });
                });
    }

    @Override
    public Mono<SubmitResultDto> submitTest(Long lessonId, Long userId, TestSubmitRequest request) {
        return requireLessonAccess(lessonId, userId)
                .then(questionRepository.findByLessonId(lessonId).collectList())
                .flatMap(questions -> {
                    int correct = 0;
                    List<SubmitResultDto.ItemResult> items = new java.util.ArrayList<>();
                    for (var q : questions) {
                        String selected = request.getAnswers().get(q.getId());
                        boolean ok = normalizeAnswer(q.getCorrectOption())
                                .equals(normalizeAnswer(selected));
                        if (ok) correct++;
                        items.add(SubmitResultDto.ItemResult.builder()
                                .id(q.getId()).correct(ok)
                                .correctAnswer(q.getCorrectOption())
                                .build());
                    }
                    int total = questions.size();
                    int pct = total > 0 ? (int) Math.round(correct * 100.0 / total) : 0;
                    // Mehmon — natija hisoblanadi, lekin qayd etilmaydi
                    if (uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId)) {
                        return Mono.just(SubmitResultDto.from(pct, List.of(), items));
                    }
                    return getOrCreateUserLesson(userId, lessonId)
                            .flatMap(ul -> {
                                int prev = ul.getTestScore() != null ? ul.getTestScore() : 0;
                                int best = Math.max(prev, pct);
                                ul.setTestScore(best);
                                return checkAndComplete(ul, lessonId, userId)
                                        .then(awardPoints(userId, lessonId, "Test — Dars", best / 10 - prev / 10))
                                        .then(buildResult(pct, userId, items));
                            });
                });
    }

    /**
     * Mashqlar + bo'shliqlari → student DTO.
     * {@code options} eski ilovalar ham ishlashi uchun to'g'ri javoblarni ham o'z ichiga oladi.
     */
    private Mono<List<LessonDetailDto.ExerciseDto>> loadExerciseDtos(Long lessonId) {
        return exerciseRepository.findByLessonIdOrderByOrderIndex(lessonId).collectList()
                .flatMap(exercises -> exerciseBlankRepository
                        .findGroupedByExerciseIds(exercises.stream().map(Exercise::getId).toList())
                        .map(byEx -> exercises.stream().map(e -> {
                            List<ExerciseBlank> blanks = byEx.getOrDefault(e.getId(), List.of());
                            return LessonDetailDto.ExerciseDto.builder()
                                    .id(e.getId())
                                    .sentence(e.getSentence())
                                    .options(ExerciseAdminService.studentOptions(e.getOptions(), blanks))
                                    .correctAnswer(blanks.isEmpty() ? "" : blanks.get(0).getCorrectAnswer())
                                    .orderIndex(e.getOrderIndex())
                                    .blanks(blanks.stream().map(ExerciseBlankDto::from).toList())
                                    .build();
                        }).toList()));
    }

    /** Mashq baholash natijasi: foiz + har bo'shliq bo'yicha natija. */
    private record ExerciseGrade(int pct, List<SubmitResultDto.ItemResult> items) {}

    /**
     * Har bo'shliq alohida baholanadi. Yangi mijoz {@code blankAnswers} (blankId → javob),
     * eski mijoz {@code answers} (exerciseId → javob, faqat birinchi bo'shliq) yuboradi.
     */
    private ExerciseGrade gradeExercises(List<Exercise> exercises,
                                         Map<Long, List<ExerciseBlank>> byEx,
                                         ExerciseSubmitRequest request) {
        Map<Long, String> byBlank = request.getBlankAnswers() != null ? request.getBlankAnswers() : Map.of();
        Map<Long, String> byExercise = request.getAnswers() != null ? request.getAnswers() : Map.of();
        int correct = 0;
        int total = 0;
        List<SubmitResultDto.ItemResult> items = new ArrayList<>();
        for (var ex : exercises) {
            for (var b : byEx.getOrDefault(ex.getId(), List.of())) {
                total++;
                String userAnswer = byBlank.get(b.getId());
                if (userAnswer == null && Integer.valueOf(0).equals(b.getPosition())) {
                    userAnswer = byExercise.get(ex.getId());
                }
                boolean ok = normalizeAnswer(b.getCorrectAnswer()).equals(normalizeAnswer(userAnswer));
                if (ok) correct++;
                items.add(SubmitResultDto.ItemResult.builder()
                        .id(b.getId())
                        .exerciseId(ex.getId())
                        .position(b.getPosition())
                        .correct(ok)
                        .correctAnswer(b.getCorrectAnswer())
                        .build());
            }
        }
        int pct = total > 0 ? (int) Math.round(correct * 100.0 / total) : 0;
        return new ExerciseGrade(pct, items);
    }

    @Override
    public Mono<SubmitResultDto> submitExercise(Long lessonId, Long userId, ExerciseSubmitRequest request) {
        return requireLessonAccess(lessonId, userId)
                .then(exerciseRepository.findByLessonIdOrderByOrderIndex(lessonId).collectList())
                .flatMap(exercises -> exerciseBlankRepository
                        .findGroupedByExerciseIds(exercises.stream().map(Exercise::getId).toList())
                        .map(byEx -> gradeExercises(exercises, byEx, request)))
                .flatMap(grade -> {
                    int pct = grade.pct();
                    List<SubmitResultDto.ItemResult> items = grade.items();
                    // Mehmon — natija hisoblanadi, lekin qayd etilmaydi
                    if (uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId)) {
                        return Mono.just(SubmitResultDto.from(pct, List.of(), items));
                    }
                    return getOrCreateUserLesson(userId, lessonId)
                            .flatMap(ul -> {
                                int prev = ul.getExerciseScore() != null ? ul.getExerciseScore() : 0;
                                int best = Math.max(prev, pct);
                                ul.setExerciseScore(best);
                                return checkAndComplete(ul, lessonId, userId)
                                        .then(awardPoints(userId, lessonId, "Mashq — Dars", best / 10 - prev / 10))
                                        .then(buildResult(pct, userId, items));
                            });
                });
    }

    @Override
    public Mono<SubmitResultDto> submitVocab(Long lessonId, Long userId, VocabSubmitRequest request) {
        return requireLessonAccess(lessonId, userId)
                .then(vocabularyRepository.findByLessonIdOrderByOrderIndex(lessonId).count())
                .flatMap(total -> {
                    int pct = total > 0 ? (int) Math.round(request.getScore() * 100.0 / total) : 0;
                    // Mehmon — natija hisoblanadi, lekin qayd etilmaydi
                    if (uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId)) {
                        return Mono.just(SubmitResultDto.from(pct, List.of()));
                    }
                    return getOrCreateUserLesson(userId, lessonId)
                            .flatMap(ul -> {
                                int prev = ul.getVocabScore() != null ? ul.getVocabScore() : 0;
                                int best = Math.max(prev, pct);
                                ul.setVocabScore(best);
                                return checkAndComplete(ul, lessonId, userId)
                                        .then(awardPoints(userId, lessonId, "Lug'at — Dars", best / 10 - prev / 10))
                                        .then(buildResult(pct, userId));
                            });
                });
    }

    @Override
    public Mono<Void> askTeacher(Long lessonId, Long userId, String question) {
        TeacherQuestion tq = TeacherQuestion.builder()
                .userId(userId).lessonId(lessonId).question(question).createdAt(LocalDateTime.now()).build();
        return requireLessonAccess(lessonId, userId).then(teacherQuestionRepository.save(tq)).then();
    }

    // ── Private helpers ──────────────────────────────────────────

    /**
     * Javoblarni solishtirishdan oldin normalizatsiya: bosh/oxiridagi probellar,
     * ichki ko'p probellar, turli apostrof belgilar (' ʻ ʼ ') va katta-kichik harf
     * farqlari e'tiborga olinmaydi — admin kiritgan kontentdagi mayda farqlar
     * o'quvchining to'g'ri javobini xato qilib yubormasin.
     */
    private static String normalizeAnswer(String s) {
        if (s == null) return "";
        return s.trim()
                .replaceAll("\\s+", " ")
                .replace('‘', '\'')
                .replace('’', '\'')
                .replace('ʻ', '\'')
                .replace('ʼ', '\'')
                .replace('`', '\'')
                .toLowerCase();
    }

    private Mono<UserLesson> getOrCreateUserLesson(Long userId, Long lessonId) {
        return userLessonRepository.findByUserIdAndLessonId(userId, lessonId)
                .switchIfEmpty(Mono.defer(() ->
                        userLessonRepository.save(UserLesson.builder()
                                .userId(userId).lessonId(lessonId)
                                .isCompleted(false).build())
                        .onErrorResume(e ->
                                userLessonRepository.findByUserIdAndLessonId(userId, lessonId))
                ));
    }

    /**
     * Score'lar 0-100 foiz formatda saqlanadi.
     * Faqat darsda MAVJUD bo'limlar talab qilinadi: bo'lim biriktirilmagan bo'lsa
     * u shartga kirmaydi (masalan faqat test bor darsda testni 50%+ ishlash kifoya).
     * Hech bo'lmaganda bitta bo'lim mavjud bo'lishi kerak — bo'sh dars avto-tugamaydi.
     */
    private Mono<Void> checkAndComplete(UserLesson ul, Long lessonId, Long userId) {
        if (Boolean.TRUE.equals(ul.getIsCompleted())) {
            return userLessonRepository.save(ul).then();
        }
        return Mono.zip(
                        vocabularyRepository.findByLessonIdOrderByOrderIndex(lessonId).count(),
                        questionRepository.findByLessonId(lessonId).count(),
                        exerciseRepository.findByLessonIdOrderByOrderIndex(lessonId).count())
                .flatMap(counts -> {
                    long vocabCount = counts.getT1();
                    long testCount = counts.getT2();
                    long exerciseCount = counts.getT3();

                    boolean vocabPassed = vocabCount == 0
                            || (ul.getVocabScore() != null && ul.getVocabScore() >= PASS_PERCENT);
                    boolean testPassed = testCount == 0
                            || (ul.getTestScore() != null && ul.getTestScore() >= PASS_PERCENT);
                    boolean exercisePassed = exerciseCount == 0
                            || (ul.getExerciseScore() != null && ul.getExerciseScore() >= PASS_PERCENT);
                    boolean hasAnySection = vocabCount + testCount + exerciseCount > 0;

                    if (hasAnySection && vocabPassed && testPassed && exercisePassed) {
                        ul.setIsCompleted(true);
                        ul.setCompletedAt(LocalDateTime.now());
                    }
                    return userLessonRepository.save(ul);
                })
                .then();
    }

    /**
     * Ball faqat natija YAXSHILANGANDA beriladi: delta = yangiBest/10 - eskiBest/10.
     * Shu bilan bitta modulni qayta-qayta topshirib ball yig'ish (farming) yopiladi —
     * modul bo'yicha jami ball hech qachon eng yaxshi natija ballidan oshmaydi.
     */
    private Mono<Void> awardPoints(Long userId, Long lessonId, String activity, int points) {
        if (points <= 0) return Mono.empty();
        // Kurs bo'yicha oylik reyting uchun ball dars va kursga bog'lanadi.
        return lessonRepository.findById(lessonId)
                .map(l -> java.util.Optional.ofNullable(l.getCourseId()))
                .defaultIfEmpty(java.util.Optional.empty())
                .flatMap(courseId -> pointsRepository.save(uz.sevenEdu.teacherBot.rating.entity.Points.builder()
                        .userId(userId)
                        .lessonId(lessonId)
                        .courseId(courseId.orElse(null))
                        .activity(activity)
                        .amount(points)
                        .createdAt(LocalDateTime.now())
                        .build()))
                .then();
    }

    private Mono<SubmitResultDto> buildResult(int pct, Long userId) {
        return buildResult(pct, userId, List.of());
    }

    private Mono<SubmitResultDto> buildResult(int pct, Long userId,
                                              List<SubmitResultDto.ItemResult> items) {
        return achievementService.checkAndUnlock(userId)
                .map(achievements -> {
                    var achDtos = achievements.stream().map(a ->
                            SubmitResultDto.UnlockedAchievement.builder()
                                    .id(a.getId())
                                    .code(a.getCode())
                                    .title(a.getTitle())
                                    .description(a.getDescription())
                                    .icon(a.getIcon())
                                    .bonusPoints(a.getBonusPoints() != null ? a.getBonusPoints() : 0)
                                    .build()
                    ).toList();
                    return SubmitResultDto.from(pct, achDtos, items);
                });
    }

    /** Video fayllari haqida: asl hajm, tejamkor variant URL va hajmi. */
    private record VideoFiles(Long videoSize, String lowUrl, Long lowSize) {
        static final VideoFiles EMPTY = new VideoFiles(null, null, null);
    }

    /** BLOKLOVCHI (Files.size) — faqat boundedElastic'da chaqiriladi. */
    private VideoFiles videoFiles(Lesson lesson) {
        Long videoSize = fileStorageService.storedFileSize(lesson.getVideoUrl());
        String lowUrl = null;
        Long lowSize = null;
        if (Lesson.LOW_READY.equals(lesson.getVideoLowStatus()) && lesson.getVideoUrlLow() != null) {
            lowSize = fileStorageService.storedFileSize(lesson.getVideoUrlLow());
            if (lowSize != null) lowUrl = videoLinkSigner.sign(fileStorageService.toPublicUrl(lesson.getVideoUrlLow()));
        }
        return new VideoFiles(videoSize, lowUrl, lowSize);
    }

    private LessonDetailDto buildBasicDto(Lesson l, boolean unlocked, boolean completed, UserLesson ul) {
        return LessonDetailDto.builder()
                .id(l.getId()).courseId(l.getCourseId()).title(l.getName())
                .description(l.getDescription())
                .coverImage(fileStorageService.toPublicUrl(l.getCoverImage()))
                .orderIndex(l.getOrderIndex()).durationSec(l.getDurationSec())
                .locked(!unlocked).completed(completed)
                .vocabScore(ul != null ? ul.getVocabScore() : null)
                .testScore(ul != null ? ul.getTestScore() : null)
                .exerciseScore(ul != null ? ul.getExerciseScore() : null)
                .build();
    }
}
