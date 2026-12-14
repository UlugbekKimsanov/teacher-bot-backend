package uz.sevenEdu.teacherBot.rating.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.course.entity.Course;
import uz.sevenEdu.teacherBot.course.repository.CourseRepository;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.lesson.repository.UserLessonRepository;
import uz.sevenEdu.teacherBot.rating.dto.RatingDto;
import uz.sevenEdu.teacherBot.rating.repository.AttendanceRepository;
import uz.sevenEdu.teacherBot.rating.repository.CertificateRepository;
import uz.sevenEdu.teacherBot.rating.repository.LeaderboardRepository;
import uz.sevenEdu.teacherBot.rating.repository.PointsRepository;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RatingServiceImpl implements RatingService {
    private final AttendanceRepository attendanceRepository;
    private final PointsRepository pointsRepository;
    private final CertificateRepository certificateRepository;
    private final CourseRepository courseRepository;
    private final UserLessonRepository userLessonRepository;
    private final UserCourseRepository userCourseRepository;
    private final UserRepository userRepository;
    private final uz.sevenEdu.teacherBot.rating.repository.LeaderboardRepository leaderboardRepository;
    private final uz.sevenEdu.teacherBot.lesson.repository.VocabularyRepository vocabularyRepository;
    private final uz.sevenEdu.teacherBot.rating.repository.UserGoalSettingsRepository goalSettingsRepository;
    private final uz.sevenEdu.teacherBot.rating.repository.DailyActivityRepository dailyActivityRepository;
    private final uz.sevenEdu.teacherBot.rating.repository.DailyGoalHistoryRepository goalHistoryRepository;

    @Override
    public Mono<RatingDto.AttendanceDto> getAttendance(Long userId, Long courseId) {
        Mono<String> nameMono = courseRepository.findById(courseId)
                .map(Course::getName).defaultIfEmpty("Kurs");
        return nameMono.flatMap(courseName ->
                Mono.zip(
                        attendanceRepository.countWeekly(userId, courseId),
                        attendanceRepository.countMonthly(userId, courseId),
                        attendanceRepository.countQuarterly(userId, courseId)
                ).map(tuple -> RatingDto.AttendanceDto.builder()
                        .courseName(courseName)
                        .weeklyMissed(tuple.getT1())
                        .monthlyMissed(tuple.getT2())
                        .quarterlyMissed(tuple.getT3())
                        .build()));
    }

    @Override
    public Mono<RatingDto.PointsSummary> getPoints(Long userId) {
        Mono<java.util.List<RatingDto.PointsSummary.PointEntry>> entriesMono =
                pointsRepository.findTop100ByUserIdOrderByCreatedAtDesc(userId)
                        .map(p -> RatingDto.PointsSummary.PointEntry.builder()
                                .activity(p.getActivity()).amount(p.getAmount())
                                .createdAt(p.getCreatedAt() != null ? p.getCreatedAt().toString() : null)
                                .build())
                        .collectList();
        Mono<Long> totalMono = pointsRepository.sumByUserId(userId);
        return Mono.zip(entriesMono, totalMono)
                .map(tuple -> RatingDto.PointsSummary.builder()
                        .entries(tuple.getT1()).total(tuple.getT2()).build());
    }

    @Override
    public Mono<RatingDto.ProgressDto> getProgress(Long userId, Long courseId) {
        return courseRepository.findById(courseId)
                .map(Course::getName).defaultIfEmpty("Kurs")
                .flatMap(courseName ->
                        userLessonRepository.findByUserIdAndCourseId(userId, courseId)
                                .collectList()
                                .map(userLessons -> {
                                    int vocabTotal = userLessons.stream()
                                            .mapToInt(ul -> ul.getVocabScore() != null ? ul.getVocabScore() : 0)
                                            .sum();
                                    int testTotal = userLessons.stream()
                                            .mapToInt(ul -> ul.getTestScore() != null ? ul.getTestScore() : 0)
                                            .sum();
                                    int exerciseTotal = userLessons.stream()
                                            .mapToInt(ul -> ul.getExerciseScore() != null ? ul.getExerciseScore() : 0)
                                            .sum();
                                    int completedCount = (int) userLessons.stream()
                                            .filter(ul -> Boolean.TRUE.equals(ul.getIsCompleted()))
                                            .count();
                                    int maxScore = Math.max(userLessons.size(), 1) * 10;
                                    return RatingDto.ProgressDto.builder()
                                            .courseName(courseName)
                                            .vocabularyScore(vocabTotal)
                                            .testScore(testTotal)
                                            .questionsScore(exerciseTotal)
                                            .maxScore(maxScore)
                                            .build();
                                }));
    }

    @Override
    public Flux<RatingDto.CertificateDto> getCertificates(Long userId) {
        return certificateRepository.findByUserId(userId)
                .flatMap(cert -> courseRepository.findById(cert.getCourseId())
                        .map(Course::getName).defaultIfEmpty("Kurs")
                        .map(courseName -> RatingDto.CertificateDto.builder()
                                .id(cert.getId())
                                .courseId(cert.getCourseId())
                                .courseName(courseName)
                                .issuedAt(cert.getIssuedAt() != null ? cert.getIssuedAt().toString() : null)
                                .build()));
    }

    @Override
    public Mono<RatingDto.StreakDto> getStreak(Long userId) {
        return attendanceRepository.findDistinctDatesByUserId(userId)
                .collectList()
                .map(dates -> {
                    LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Tashkent"));
                    Set<LocalDate> dateSet = new HashSet<>(dates);
                    List<LocalDate> sorted = new ArrayList<>(dateSet);
                    sorted.sort(Comparator.naturalOrder());

                    int currentStreak = 0;
                    int longestStreak = 0;
                    LocalDate sixtyAgo = today.minusDays(60);
                    Set<LocalDate> cheatSet = new TreeSet<>();

                    if (!sorted.isEmpty()) {
                        LocalDate oldest = sorted.get(0);
                        // Joriy streak: bugun o'qilgan bo'lsa bugundan, aks holda kechadan (bugun hali tugamagan).
                        LocalDate start = dateSet.contains(today) ? today : today.minusDays(1);
                        StreakWalk current = walkBack(dateSet, start, oldest);
                        currentStreak = current.count();
                        cheatSet.addAll(current.cheats());

                        // Oxirgi 60 kundagi avvalgi (uzilgan) streaklarni ham bog'lagan cheat kunlar.
                        LocalDate cursor = current.breakDay().minusDays(1);
                        while (!cursor.isBefore(sixtyAgo) && !cursor.isBefore(oldest)) {
                            LocalDate c = cursor;
                            LocalDate nextStudied = null;
                            for (int i = sorted.size() - 1; i >= 0; i--) {
                                if (!sorted.get(i).isAfter(c)) { nextStudied = sorted.get(i); break; }
                            }
                            if (nextStudied == null || nextStudied.isBefore(sixtyAgo)) break;
                            StreakWalk w = walkBack(dateSet, nextStudied, oldest);
                            cheatSet.addAll(w.cheats());
                            cursor = w.breakDay().minusDays(1);
                        }

                        // Eng uzun streak: har bir uzluksiz blok boshidan oldinga yuramiz (haftasiga 1 cheat).
                        LocalDate newest = sorted.get(sorted.size() - 1);
                        for (LocalDate s : sorted) {
                            if (dateSet.contains(s.minusDays(1))) continue; // blok boshi emas
                            longestStreak = Math.max(longestStreak, walkForward(dateSet, s, newest));
                        }
                        longestStreak = Math.max(longestStreak, currentStreak);
                    }

                    // Last 30 studied days as ISO strings
                    LocalDate thirtyAgo = today.minusDays(30);
                    List<String> studiedDays = dates.stream()
                            .filter(d -> !d.isBefore(thirtyAgo))
                            .map(LocalDate::toString)
                            .collect(Collectors.toList());

                    // Week days bitmask [Mon..Sun]
                    LocalDate monday = today.with(DayOfWeek.MONDAY);
                    List<Boolean> weekDays = new ArrayList<>(7);
                    for (int i = 0; i < 7; i++) {
                        weekDays.add(dateSet.contains(monday.plusDays(i)));
                    }

                    List<String> cheatDays = cheatSet.stream()
                            .filter(d -> !d.isBefore(sixtyAgo))
                            .map(LocalDate::toString)
                            .collect(Collectors.toList());

                    return RatingDto.StreakDto.builder()
                            .currentStreak(currentStreak)
                            .longestStreak(longestStreak)
                            .studiedDays(studiedDays)
                            .weekDays(weekDays)
                            .cheatDays(cheatDays)
                            .build();
                });
    }

    /** Orqaga yurish natijasi: o'qilgan kunlar soni, streakni bog'lagan cheat kunlar, uzilgan kun. */
    private record StreakWalk(int count, List<LocalDate> cheats, LocalDate breakDay) {}

    /**
     * start'dan orqaga yuradi. O'qilmagan kun — o'z Du–Ya haftasidagi BIRINCHI o'tkazib yuborilgan kun
     * bo'lsa cheat (streakni bog'laydi, sanoqqa qo'shilmaydi); haftada ikkinchisi — streak uziladi.
     * Cheat kun faqat undan keyin (orqada) o'qilgan kun topilsa hisobga olinadi.
     */
    private static StreakWalk walkBack(Set<LocalDate> studied, LocalDate start, LocalDate oldest) {
        int count = 0;
        List<LocalDate> cheats = new ArrayList<>();
        List<LocalDate> pending = new ArrayList<>();
        Set<LocalDate> usedWeeks = new HashSet<>();
        LocalDate d = start;
        while (!d.isBefore(oldest)) {
            if (studied.contains(d)) {
                count++;
                cheats.addAll(pending);
                pending.clear();
            } else if (!usedWeeks.add(d.with(DayOfWeek.MONDAY))) {
                break;
            } else {
                pending.add(d);
            }
            d = d.minusDays(1);
        }
        return new StreakWalk(count, cheats, d);
    }

    /** start'dan oldinga (newest'gacha) xuddi shu qoida bilan streak uzunligi. */
    private static int walkForward(Set<LocalDate> studied, LocalDate start, LocalDate newest) {
        int count = 0;
        Set<LocalDate> usedWeeks = new HashSet<>();
        for (LocalDate d = start; !d.isAfter(newest); d = d.plusDays(1)) {
            if (studied.contains(d)) {
                count++;
            } else if (!usedWeeks.add(d.with(DayOfWeek.MONDAY))) {
                break;
            }
        }
        return count;
    }

    @Override
    public Mono<Void> recordAttendance(Long userId) {
        // Mehmon — davomat/streak qayd etilmaydi
        if (uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId)) return Mono.empty();
        return userCourseRepository.findByUserId(userId)
                .flatMap(uc -> attendanceRepository.recordToday(userId, uc.getCourseId()))
                .then();
    }

    private static final java.time.ZoneId TASHKENT = java.time.ZoneId.of("Asia/Tashkent");
    private static final java.util.regex.Pattern MONTH_PATTERN = java.util.regex.Pattern.compile("\\d{4}-\\d{2}");
    private static final int LEADERBOARD_LIMIT = 50;

    /**
     * Oylik reyting. Oy chegaralari Toshkent vaqtida olinadi va points.created_at (server
     * LocalDateTime, UTC) bilan solishtirish uchun UTC'ga o'tkaziladi.
     * courseId null — umumiy (barcha ballar, yutuqlar ham), aks holda faqat shu kurs dars ballari.
     */
    @Override
    public Mono<RatingDto.LeaderboardDto> getLeaderboard(Long currentUserId, String monthParam, Long courseId) {
        java.time.YearMonth current = java.time.YearMonth.now(TASHKENT);
        java.time.YearMonth month;
        if (monthParam == null || monthParam.isBlank()) {
            month = current;
        } else {
            String m = monthParam.trim();
            if (!MONTH_PATTERN.matcher(m).matches()) {
                return Mono.error(new uz.sevenEdu.teacherBot.common.exception.BadRequestException(
                        "Oy formati noto'g'ri (YYYY-MM)"));
            }
            try {
                month = java.time.YearMonth.parse(m);
            } catch (java.time.format.DateTimeParseException e) {
                return Mono.error(new uz.sevenEdu.teacherBot.common.exception.BadRequestException(
                        "Oy formati noto'g'ri (YYYY-MM)"));
            }
        }
        final java.time.YearMonth ym = month;
        final Long course = courseId != null && courseId > 0 ? courseId : null;
        java.time.LocalDateTime from = toUtc(ym.atDay(1));
        java.time.LocalDateTime to = toUtc(ym.plusMonths(1).atDay(1));
        Long uid = currentUserId != null ? currentUserId : 0L;

        Mono<List<LeaderboardRepository.Row>> topMono =
                leaderboardRepository.top(from, to, course, LEADERBOARD_LIMIT).collectList();
        Mono<LeaderboardRepository.MyStanding> meMono =
                leaderboardRepository.standing(uid, from, to, course);
        return Mono.zip(topMono, meMono).map(t -> {
            List<RatingDto.LeaderboardDto.LeaderboardEntry> entries = new ArrayList<>();
            List<LeaderboardRepository.Row> rows = t.getT1();
            for (int i = 0; i < rows.size(); i++) {
                var r = rows.get(i);
                String fn = r.firstName() != null ? r.firstName().trim() : "";
                String ln = r.lastName() != null ? r.lastName().trim() : "";
                String initials = ((fn.isEmpty() ? "" : fn.substring(0, 1)) +
                        (ln.isEmpty() ? "" : ln.substring(0, 1))).toUpperCase();
                entries.add(RatingDto.LeaderboardDto.LeaderboardEntry.builder()
                        .rank(i + 1)
                        .name((fn + " " + ln).trim())
                        .points((int) Math.min(Integer.MAX_VALUE, r.total()))
                        .isMe(r.id() != null && r.id().equals(uid))
                        .avatarInitials(initials)
                        .avatarUrl(uz.sevenEdu.teacherBot.user.dto.AuthResponse.publicAvatar(r.avatarUrl()))
                        .build());
            }
            var me = t.getT2();
            return RatingDto.LeaderboardDto.builder()
                    .entries(entries)
                    .myRank((int) me.rank())
                    .myPoints(me.points())
                    .month(ym.toString())
                    .courseId(course)
                    .totalParticipants(me.participants())
                    .build();
        });
    }

    /** Toshkent kunining boshlanishi → UTC LocalDateTime (points.created_at bilan bir xil). */
    private static java.time.LocalDateTime toUtc(LocalDate tashkentDate) {
        return tashkentDate.atStartOfDay(TASHKENT)
                .withZoneSameInstant(java.time.ZoneOffset.UTC)
                .toLocalDateTime();
    }

    @Override
    public Flux<RatingDto.LeaderboardCourseDto> getLeaderboardCourses(Long userId) {
        if (userId == null || uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId)) {
            return Flux.empty();
        }
        return leaderboardRepository.enrolledCourses(userId)
                .map(c -> RatingDto.LeaderboardCourseDto.builder()
                        .courseId(c.courseId())
                        .name(c.name())
                        .languageFlag(c.languageFlag())
                        .languageName(c.languageName())
                        .build());
    }

    @Override
    public Mono<RatingDto.DailyGoalsDto> getDailyGoals(Long userId) {
        return buildTodayGoals(userId);
    }

    /** Bugungi jonli maqsad: daqiqa daily_activity'dan (sekund/60), so'z vocab'dan,
     *  maqsadlar user_goal_settings'dan (yo'q bo'lsa 30/20). */
    private Mono<RatingDto.DailyGoalsDto> buildTodayGoals(Long userId) {
        Mono<Long> lessonsDone = userLessonRepository.findByUserId(userId)
                .filter(ul -> Boolean.TRUE.equals(ul.getIsCompleted()) &&
                        ul.getCompletedAt() != null &&
                        ul.getCompletedAt().toLocalDate().equals(LocalDate.now()))
                .count();
        Mono<Integer> todaySeconds = dailyActivityRepository.todaySeconds(userId).defaultIfEmpty(0);
        Mono<Long> todayWords = vocabularyRepository.countTodayLearnedByUserId(userId);
        Mono<int[]> goalsMono = goalSettingsRepository.findById(userId)
                .map(s -> new int[]{
                        s.getMinutesGoal() != null ? s.getMinutesGoal() : 30,
                        s.getWordsGoal() != null ? s.getWordsGoal() : 20})
                .defaultIfEmpty(new int[]{30, 20});

        return Mono.zip(lessonsDone, todaySeconds, todayWords, goalsMono)
                .map(t -> {
                    int lessons = t.getT1().intValue();
                    int minutes = t.getT2() / 60;
                    int words = t.getT3().intValue();
                    int[] g = t.getT4();
                    return RatingDto.DailyGoalsDto.builder()
                            .lessonsGoal(3)
                            .lessonsDone(lessons)
                            .minutesGoal(g[0])
                            .minutesDone(minutes)
                            .wordsGoal(g[1])
                            .wordsDone(words)
                            .build();
                });
    }

    /** Foiz (0..100): daqiqa% va so'z% ning o'rta arifmetigi. */
    private static double goalPercent(int minutesDone, int minutesGoal, int wordsDone, int wordsGoal) {
        double mp = minutesGoal > 0 ? Math.min(1.0, (double) minutesDone / minutesGoal) : 0;
        double wp = wordsGoal > 0 ? Math.min(1.0, (double) wordsDone / wordsGoal) : 0;
        return Math.round(((mp + wp) / 2.0) * 100.0);
    }

    @Override
    public Mono<Void> recordActivity(Long userId, int seconds) {
        if (seconds <= 0) return Mono.empty();
        if (uz.sevenEdu.teacherBot.common.util.GuestUtil.isGuest(userId)) return Mono.empty();
        return dailyActivityRepository.addSecondsToday(userId, seconds).then();
    }

    @Override
    public Mono<RatingDto.DailyGoalsDto> updateGoals(Long userId, int minutesGoal, int wordsGoal) {
        int mg = minutesGoal > 0 ? minutesGoal : 30;
        int wg = wordsGoal > 0 ? wordsGoal : 20;
        return goalSettingsRepository.upsert(userId, mg, wg).then(buildTodayGoals(userId));
    }

    @Override
    public Mono<RatingDto.GoalsHistoryDto> getGoalsHistory(Long userId) {
        Mono<RatingDto.DailyGoalsDto> todayMono = buildTodayGoals(userId);
        Mono<List<RatingDto.DailyGoalRow>> historyMono = goalHistoryRepository.findRecentByUserId(userId)
                // bugungi kun cron yozgan bo'lsa ham — uni jonlisi bilan almashtiramiz
                .filter(h -> h.getHistoryDate() == null || !h.getHistoryDate().equals(LocalDate.now()))
                .map(h -> RatingDto.DailyGoalRow.builder()
                        .date(h.getHistoryDate() != null ? h.getHistoryDate().toString() : "")
                        .minutesDone(h.getMinutesDone() != null ? h.getMinutesDone() : 0)
                        .wordsDone(h.getWordsDone() != null ? h.getWordsDone() : 0)
                        .minutesGoal(h.getMinutesGoal() != null ? h.getMinutesGoal() : 0)
                        .wordsGoal(h.getWordsGoal() != null ? h.getWordsGoal() : 0)
                        .percent(h.getPercent() != null ? h.getPercent() : 0)
                        .build())
                .collectList();
        return Mono.zip(todayMono, historyMono).map(t -> {
            RatingDto.DailyGoalsDto today = t.getT1();
            List<RatingDto.DailyGoalRow> rows = new ArrayList<>();
            double todayPercent = goalPercent(today.getMinutesDone(), today.getMinutesGoal(),
                    today.getWordsDone(), today.getWordsGoal());
            rows.add(RatingDto.DailyGoalRow.builder()
                    .date(LocalDate.now().toString())
                    .minutesDone(today.getMinutesDone())
                    .wordsDone(today.getWordsDone())
                    .minutesGoal(today.getMinutesGoal())
                    .wordsGoal(today.getWordsGoal())
                    .percent(todayPercent)
                    .build());
            rows.addAll(t.getT2()); // tarix (bugundan tashqari), sana bo'yicha kamayuvchi
            double avg = rows.isEmpty() ? 0
                    : Math.round(rows.stream().mapToDouble(RatingDto.DailyGoalRow::getPercent).average().orElse(0));
            return RatingDto.GoalsHistoryDto.builder()
                    .averagePercent(avg)
                    .today(today)
                    .days(rows)
                    .build();
        });
    }

    @Override
    public Mono<Void> snapshotAllDailyGoals() {
        // Set-based: barcha real o'quvchilar uchun bitta SQL (~500K so'rov o'rniga 1).
        return goalHistoryRepository.snapshotAllToday().then();
    }
}
