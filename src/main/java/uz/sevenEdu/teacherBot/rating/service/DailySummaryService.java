package uz.sevenEdu.teacherBot.rating.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.rating.dto.RatingDto;
import uz.sevenEdu.teacherBot.rating.repository.DailySummaryRepository;
import uz.sevenEdu.teacherBot.rating.repository.DailySummaryRepository.CompletedLesson;
import uz.sevenEdu.teacherBot.rating.repository.DailySummaryRepository.SummaryRow;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.List;
import java.util.Map;

/**
 * Kunlik xulosa (mobil bosh sahifadagi streak bloki). Toshkent kuni bo'yicha o'sha kungi
 * birinchi so'rovda hisoblanadi, user_daily_summary'ga yoziladi va kun davomida o'zgarmaydi.
 * Oyna: bugundan oldingi 30 kalendar kun (bugun-30 .. bugun-1), ro'yxatdan o'tgan kun bilan kesiladi.
 */
@Service
@RequiredArgsConstructor
public class DailySummaryService {

    public static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final int WINDOW_DAYS = 30;
    private static final int DEFAULT_MINUTES_GOAL = 30;
    private static final int DEFAULT_WORDS_GOAL = 20;
    private static final int MAX_DETAIL_LESSONS = 100;

    private final DailySummaryRepository repository;

    public static LocalDate todayTashkent() {
        return LocalDate.now(TASHKENT);
    }

    public Mono<RatingDto.DailySummaryDto> getDailySummary(Long userId) {
        LocalDate today = todayTashkent();
        if (userId == null || GuestUtil.isGuest(userId)) return Mono.just(empty(today));
        return repository.userInfo(userId)
                .flatMap(info -> {
                    if (info.guest()) return Mono.just(empty(today));
                    return repository.find(userId, today)
                            .switchIfEmpty(Mono.defer(() -> compute(userId, today, info.createdAt())
                                    .flatMap(row -> repository.insertIfAbsent(row)
                                            .then(repository.find(userId, today)))))
                            .map(DailySummaryService::toDto);
                })
                .defaultIfEmpty(empty(today));
    }

    /** Bir kun (oynadagi) — xulosa va tafsilot uchun yagona hisob. */
    private record DayCalc(LocalDate date, double percent, int seconds, int wordsDone,
                           int minutesGoal, int wordsGoal, boolean cheatDay) {}

    /** Umumiy hisob natijasi: /daily-summary va /daily-summary/details aynan shundan quriladi. */
    /** days — o'rtachaga kirgan kunlar (oyna kunlari minus cheat kunlar). */
    private record Computation(LocalDate from, LocalDate end, int days, int cheatDays, int minutesGoal, int wordsGoal,
                               List<DayCalc> dayRows, long sumSeconds, int goalAvg, int minutesAvg,
                               List<CompletedLesson> allLessons, Set<CompletedLesson> usedLessons,
                               boolean fromAllTime, Integer mastery) {}

    private Mono<SummaryRow> compute(Long userId, LocalDate today, LocalDateTime registeredAt) {
        return computeAll(userId, today, registeredAt).map(c -> new SummaryRow(userId, today, c.goalAvg(),
                c.minutesAvg(), c.minutesGoal(), c.mastery(), c.days(), c.usedLessons().size(), null));
    }

    private Mono<Computation> computeAll(Long userId, LocalDate today, LocalDateTime registeredAt) {
        LocalDate end = today.minusDays(1);
        LocalDate start = today.minusDays(WINDOW_DAYS);
        if (registeredAt != null && registeredAt.toLocalDate().isAfter(start)) {
            start = registeredAt.toLocalDate();
        }
        final LocalDate from = start;
        final int days = from.isAfter(end) ? 0 : (int) ChronoUnit.DAYS.between(from, end) + 1;

        Mono<DailySummaryRepository.GoalSettings> goalMono = repository.goalSettings(userId);
        Mono<List<DailySummaryRepository.DayPercent>> histMono = days == 0 ? Mono.just(List.of())
                : repository.goalHistory(userId, from, end).collectList();
        Mono<List<DailySummaryRepository.DaySeconds>> actMono = days == 0 ? Mono.just(List.of())
                : repository.activity(userId, from, end).collectList();
        Mono<List<CompletedLesson>> lessonsMono = repository.completedLessons(userId).collectList();

        return Mono.zip(goalMono, histMono, actMono, lessonsMono).map(t -> {
            int minutesGoal = t.getT1().minutesGoal();
            int wordsGoal = t.getT1().wordsGoal();

            Map<LocalDate, DailySummaryRepository.DayPercent> histByDay = new HashMap<>();
            t.getT2().forEach(h -> histByDay.put(h.date(), h));
            Map<LocalDate, Integer> secondsByDay = new HashMap<>();
            t.getT3().forEach(a -> secondsByDay.merge(a.date(), a.seconds(), Integer::sum));

            List<DayCalc> dayRows = new ArrayList<>();
            int goalAvg = 0;
            int minutesAvg = 0;
            long sumSeconds = 0;
            int cheatCount = 0;
            if (days > 0) {
                double sumPercent = 0;
                Set<LocalDate> cheatWeeks = new HashSet<>();
                for (LocalDate d = from; !d.isAfter(end); d = d.plusDays(1)) {
                    int secs = secondsByDay.getOrDefault(d, 0);
                    sumSeconds += secs;
                    // Cheat kun: Du–Ya haftasidagi birinchi 0 daqiqali kun — ikkala o'rtachadan chiqariladi.
                    boolean cheat = secs <= 0 && cheatWeeks.add(d.with(DayOfWeek.MONDAY));
                    DailySummaryRepository.DayPercent h = histByDay.get(d);
                    double percent;
                    if (h != null) {
                        percent = h.percent();
                    } else if (secs > 0) {
                        // Tarix yozuvi yo'q — daqiqa / joriy maqsaddan qayta hisoblaymiz (so'z = 0).
                        percent = goalPercent(secs / 60, minutesGoal);
                    } else {
                        percent = 0;
                    }
                    if (cheat) cheatCount++;
                    else sumPercent += percent;
                    dayRows.add(new DayCalc(d, percent, secs,
                            h != null ? h.wordsDone() : 0,
                            h != null ? h.minutesGoal() : minutesGoal,
                            h != null ? h.wordsGoal() : wordsGoal,
                            cheat));
                }
                int avgDays = days - cheatCount;
                if (avgDays > 0) {
                    goalAvg = (int) Math.round(sumPercent / avgDays);
                    // cheat kunlarda sekund 0 — sumSeconds o'zgarmaydi, faqat maxraj kamayadi.
                    minutesAvg = (int) Math.round(sumSeconds / 60.0 / avgDays);
                }
            }

            List<CompletedLesson> all = t.getT4().stream().filter(DailySummaryService::hasAnySection).toList();
            List<CompletedLesson> inWindow = days == 0 ? List.of() : all.stream()
                    .filter(l -> l.completedAt() != null)
                    .filter(l -> {
                        LocalDate d = l.completedAt().toLocalDate();
                        return !d.isBefore(from) && !d.isAfter(end);
                    })
                    .toList();
            boolean fromAllTime = inWindow.isEmpty();
            List<CompletedLesson> used = fromAllTime ? all : inWindow;
            Integer mastery = used.isEmpty() ? null
                    : (int) Math.round(used.stream().mapToDouble(DailySummaryService::lessonMastery)
                    .average().orElse(0));
            Set<CompletedLesson> usedSet = Collections.newSetFromMap(new IdentityHashMap<>());
            usedSet.addAll(used);

            return new Computation(from, end, days - cheatCount, cheatCount, minutesGoal, wordsGoal, dayRows, sumSeconds,
                    goalAvg, minutesAvg, all, usedSet, fromAllTime && !all.isEmpty(), mastery);
        });
    }

    /** Halqalar ortidagi tafsilot (saqlanmaydi). Raqamlar /daily-summary bilan aynan bir xil hisobdan. */
    public Mono<RatingDto.DailySummaryDetailsDto> getDetails(Long userId) {
        LocalDate today = todayTashkent();
        if (userId == null || GuestUtil.isGuest(userId)) return Mono.just(emptyDetails(today));
        return repository.userInfo(userId)
                .flatMap(info -> info.guest() ? Mono.just(emptyDetails(today))
                        : computeAll(userId, today, info.createdAt()).map(DailySummaryService::toDetails))
                .defaultIfEmpty(emptyDetails(today));
    }

    private static RatingDto.DailySummaryDetailsDto toDetails(Computation c) {
        List<RatingDto.DailySummaryDetailsDto.Day> days = c.dayRows().stream()
                .map(d -> RatingDto.DailySummaryDetailsDto.Day.builder()
                        .date(d.date().toString())
                        .goalPercent((int) Math.round(d.percent()))
                        .minutes((int) Math.round(d.seconds() / 60.0))
                        .words(d.wordsDone())
                        .minutesGoal(d.minutesGoal())
                        .wordsGoal(d.wordsGoal())
                        .cheatDay(d.cheatDay())
                        .build())
                .toList();
        List<RatingDto.DailySummaryDetailsDto.Lesson> lessons = c.allLessons().stream()
                .sorted(Comparator.comparing(CompletedLesson::completedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(MAX_DETAIL_LESSONS)
                .map(l -> {
                    List<RatingDto.DailySummaryDetailsDto.Section> sections = new ArrayList<>();
                    if (l.hasVocab()) sections.add(section("vocab", l.vocabScore()));
                    if (l.hasTest()) sections.add(section("test", l.testScore()));
                    if (l.hasExercise()) sections.add(section("exercise", l.exerciseScore()));
                    return RatingDto.DailySummaryDetailsDto.Lesson.builder()
                            .lessonId(l.lessonId())
                            .lessonTitle(l.lessonTitle())
                            .lessonOrder(l.lessonOrder())
                            .courseName(l.courseName())
                            .languageFlag(l.languageFlag())
                            .completedAt(isoUtc(l.completedAt()))
                            .masteryPercent((int) Math.round(lessonMastery(l)))
                            .inAverage(c.usedLessons().contains(l))
                            .sections(sections)
                            .build();
                })
                .toList();
        return RatingDto.DailySummaryDetailsDto.builder()
                .windowFrom(c.from().toString())
                .windowTo(c.end().toString())
                .daysCounted(c.days())
                .minutesGoal(c.minutesGoal())
                .wordsGoal(c.wordsGoal())
                .goalAvgPercent(c.goalAvg())
                .totalMinutes((int) Math.round(c.sumSeconds() / 60.0))
                .minutesAvg(c.minutesAvg())
                .cheatDaysCount(c.cheatDays())
                .days(days)
                .masteryAvgPercent(c.mastery())
                .masteryFromAllTime(c.fromAllTime())
                .lessonsCounted(c.usedLessons().size())
                .lessons(lessons)
                .build();
    }

    private static RatingDto.DailySummaryDetailsDto.Section section(String type, Integer score) {
        return RatingDto.DailySummaryDetailsDto.Section.builder().type(type).score(clamp(score)).build();
    }

    /** Server vaqti UTC deb olinadi (masterklass DTO'lari bilan bir xil format: soniyagacha, ...Z). */
    private static String isoUtc(LocalDateTime t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.SECONDS).toInstant(ZoneOffset.UTC).toString();
    }

    /** Mehmon / topilmagan foydalanuvchi: bo'sh ro'yxatlar va nollar. */
    public static RatingDto.DailySummaryDetailsDto emptyDetails(LocalDate today) {
        LocalDate end = today.minusDays(1);
        return RatingDto.DailySummaryDetailsDto.builder()
                .windowFrom(today.toString())
                .windowTo(end.toString())
                .daysCounted(0)
                .minutesGoal(DEFAULT_MINUTES_GOAL)
                .wordsGoal(DEFAULT_WORDS_GOAL)
                .goalAvgPercent(0)
                .totalMinutes(0)
                .minutesAvg(0)
                .cheatDaysCount(0)
                .days(List.of())
                .masteryAvgPercent(null)
                .masteryFromAllTime(false)
                .lessonsCounted(0)
                .lessons(List.of())
                .build();
    }

    /** RatingServiceImpl.goalPercent bilan bir xil formula, so'z ulushi = 0 (so'z ma'lumoti yo'q). */
    private static double goalPercent(int minutesDone, int minutesGoal) {
        double mp = minutesGoal > 0 ? Math.min(1.0, (double) minutesDone / minutesGoal) : 0;
        double wp = 0;
        return Math.round(((mp + wp) / 2.0) * 100.0);
    }

    private static boolean hasAnySection(CompletedLesson l) {
        return l.hasVocab() || l.hasTest() || l.hasExercise();
    }

    /** Darsda MAVJUD (majburiy) bo'limlar ballarining o'rtachasi; null ball = 0. */
    private static double lessonMastery(CompletedLesson l) {
        int n = 0;
        double sum = 0;
        if (l.hasVocab()) { n++; sum += clamp(l.vocabScore()); }
        if (l.hasTest()) { n++; sum += clamp(l.testScore()); }
        if (l.hasExercise()) { n++; sum += clamp(l.exerciseScore()); }
        return n == 0 ? 0 : sum / n;
    }

    private static int clamp(Integer v) {
        if (v == null) return 0;
        return Math.max(0, Math.min(100, v));
    }

    private static RatingDto.DailySummaryDto toDto(SummaryRow r) {
        LocalDateTime c = r.computedAt() != null ? r.computedAt() : LocalDateTime.now(ZoneOffset.UTC);
        return RatingDto.DailySummaryDto.builder()
                .summaryDate(r.summaryDate().toString())
                .goalAvgPercent(r.goalAvgPercent())
                .minutesAvg(r.minutesAvg())
                .minutesGoal(r.minutesGoal())
                .masteryAvgPercent(r.masteryAvgPercent())
                .daysCounted(r.daysCounted())
                .lessonsCounted(r.lessonsCounted())
                .computedAt(c.toInstant(ZoneOffset.UTC).toString())
                .build();
    }

    /** Mehmon / topilmagan foydalanuvchi uchun saqlanmaydigan nol javob. */
    public static RatingDto.DailySummaryDto empty(LocalDate today) {
        return RatingDto.DailySummaryDto.builder()
                .summaryDate(today.toString())
                .goalAvgPercent(0)
                .minutesAvg(0)
                .minutesGoal(DEFAULT_MINUTES_GOAL)
                .masteryAvgPercent(null)
                .daysCounted(0)
                .lessonsCounted(0)
                .computedAt(LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
                        .toInstant(ZoneOffset.UTC).toString())
                .build();
    }
}
