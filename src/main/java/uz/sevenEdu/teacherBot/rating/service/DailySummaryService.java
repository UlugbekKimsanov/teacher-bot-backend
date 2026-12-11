package uz.sevenEdu.teacherBot.rating.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.rating.dto.RatingDto;
import uz.sevenEdu.teacherBot.rating.repository.DailySummaryRepository;
import uz.sevenEdu.teacherBot.rating.repository.DailySummaryRepository.CompletedLesson;
import uz.sevenEdu.teacherBot.rating.repository.DailySummaryRepository.SummaryRow;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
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

    private Mono<SummaryRow> compute(Long userId, LocalDate today, LocalDateTime registeredAt) {
        LocalDate end = today.minusDays(1);
        LocalDate start = today.minusDays(WINDOW_DAYS);
        if (registeredAt != null && registeredAt.toLocalDate().isAfter(start)) {
            start = registeredAt.toLocalDate();
        }
        final LocalDate from = start;
        final int days = from.isAfter(end) ? 0 : (int) ChronoUnit.DAYS.between(from, end) + 1;

        Mono<Integer> goalMono = repository.minutesGoal(userId)
                .filter(g -> g > 0)
                .defaultIfEmpty(DEFAULT_MINUTES_GOAL);
        Mono<List<DailySummaryRepository.DayPercent>> histMono = days == 0 ? Mono.just(List.of())
                : repository.goalHistory(userId, from, end).collectList();
        Mono<List<DailySummaryRepository.DaySeconds>> actMono = days == 0 ? Mono.just(List.of())
                : repository.activity(userId, from, end).collectList();
        Mono<List<CompletedLesson>> lessonsMono = repository.completedLessons(userId).collectList();

        return Mono.zip(goalMono, histMono, actMono, lessonsMono).map(t -> {
            int minutesGoal = t.getT1();

            Map<LocalDate, Double> histByDay = new HashMap<>();
            t.getT2().forEach(h -> histByDay.put(h.date(), h.percent()));
            Map<LocalDate, Integer> secondsByDay = new HashMap<>();
            t.getT3().forEach(a -> secondsByDay.merge(a.date(), a.seconds(), Integer::sum));

            int goalAvg = 0;
            int minutesAvg = 0;
            if (days > 0) {
                double sumPercent = 0;
                long sumSeconds = 0;
                for (LocalDate d = from; !d.isAfter(end); d = d.plusDays(1)) {
                    int secs = secondsByDay.getOrDefault(d, 0);
                    sumSeconds += secs;
                    Double hp = histByDay.get(d);
                    if (hp != null) {
                        sumPercent += hp;
                    } else if (secs > 0) {
                        // Tarix yozuvi yo'q — daqiqa / joriy maqsaddan qayta hisoblaymiz (so'z = 0).
                        sumPercent += goalPercent(secs / 60, minutesGoal);
                    }
                }
                goalAvg = (int) Math.round(sumPercent / days);
                minutesAvg = (int) Math.round(sumSeconds / 60.0 / days);
            }

            List<CompletedLesson> all = t.getT4().stream().filter(DailySummaryService::hasAnySection).toList();
            List<CompletedLesson> inWindow = days == 0 ? List.of() : all.stream()
                    .filter(l -> l.completedAt() != null)
                    .filter(l -> {
                        LocalDate d = l.completedAt().toLocalDate();
                        return !d.isBefore(from) && !d.isAfter(end);
                    })
                    .toList();
            List<CompletedLesson> used = inWindow.isEmpty() ? all : inWindow;
            Integer mastery = used.isEmpty() ? null
                    : (int) Math.round(used.stream().mapToDouble(DailySummaryService::lessonMastery)
                    .average().orElse(0));

            return new SummaryRow(userId, today, goalAvg, minutesAvg, minutesGoal, mastery,
                    days, used.size(), null);
        });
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
