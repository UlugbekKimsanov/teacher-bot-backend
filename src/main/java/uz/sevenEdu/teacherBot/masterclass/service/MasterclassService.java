package uz.sevenEdu.teacherBot.masterclass.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.chat.service.JitsiService;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.service.FileStorageService;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.course.entity.Language;
import uz.sevenEdu.teacherBot.course.repository.LanguageRepository;
import uz.sevenEdu.teacherBot.masterclass.dto.MasterclassDto;
import uz.sevenEdu.teacherBot.masterclass.dto.MasterclassRequest;
import uz.sevenEdu.teacherBot.masterclass.entity.Masterclass;
import uz.sevenEdu.teacherBot.masterclass.repository.MasterclassMemberRepository;
import uz.sevenEdu.teacherBot.masterclass.repository.MasterclassRepository;
import uz.sevenEdu.teacherBot.notification.service.FcmService;
import uz.sevenEdu.teacherBot.user.dto.AuthResponse;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Masterklass (jonli dars) biznes mantig'i: ro'yxatlar, eslatmalar, Jitsi xonasiga kirish va
 * admin boshqaruvi. Chat konferensiyalaridan mustaqil — faqat {@link JitsiService} qayta ishlatiladi.
 */
@Slf4j
@Service
public class MasterclassService {

    private static final int USER_ENDED_LIMIT = 30;
    private static final int TEACHER_ENDED_LIMIT = 20;
    private static final int ADMIN_ENDED_LIMIT = 100_000;
    private static final String ROOM_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MasterclassRepository masterclassRepository;
    private final MasterclassMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final LanguageRepository languageRepository;
    private final JitsiService jitsiService;
    private final FcmService fcmService;
    private final MasterclassSubscriptionService subscriptionService;
    private final FileStorageService fileStorageService;

    public MasterclassService(MasterclassRepository masterclassRepository,
                              MasterclassMemberRepository memberRepository,
                              UserRepository userRepository,
                              LanguageRepository languageRepository,
                              JitsiService jitsiService,
                              FcmService fcmService,
                              MasterclassSubscriptionService subscriptionService,
                              FileStorageService fileStorageService) {
        this.masterclassRepository = masterclassRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.languageRepository = languageRepository;
        this.jitsiService = jitsiService;
        this.fcmService = fcmService;
        this.subscriptionService = subscriptionService;
        this.fileStorageService = fileStorageService;
    }

    // ── Auth yordamchilari ──────────────────────────────────

    public Mono<BaseUser> requireUser(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long userId)) {
            return Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi"));
        }
        return userRepository.findById(userId)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi")));
    }

    /** ADMIN yoki HEAD_ADMIN. */
    public Mono<BaseUser> requireAdmin(Authentication auth) {
        return requireUser(auth).flatMap(u -> isAdminRole(u.getRole())
                ? Mono.just(u)
                : Mono.error(new ForbiddenException("Faqat admin uchun")));
    }

    /** TEACHER (admin ham ruxsat etiladi — o'ziga biriktirilganlarini ko'radi). */
    public Mono<BaseUser> requireTeacher(Authentication auth) {
        return requireUser(auth).flatMap(u -> u.getRole() == UserRole.TEACHER || isAdminRole(u.getRole())
                ? Mono.just(u)
                : Mono.error(new ForbiddenException("Faqat ustoz uchun")));
    }

    private static boolean isAdminRole(UserRole role) {
        return role == UserRole.ADMIN || role == UserRole.HEAD_ADMIN;
    }

    private static boolean isGuest(BaseUser u) {
        return Boolean.TRUE.equals(u.getIsGuest()) || GuestUtil.isGuest(u.getId());
    }

    // ── Foydalanuvchi ───────────────────────────────────────

    /** user null — avtorizatsiyasiz (landing): subscribed=false, expiresAt=null. */
    public Mono<Map<String, Object>> info(BaseUser user) {
        Mono<Boolean> entitled = user == null ? Mono.just(false) : subscriptionService.isEntitled(user);
        Mono<java.util.Optional<LocalDateTime>> until = user == null
                ? Mono.just(java.util.Optional.empty())
                : subscriptionService.activeUntil(user).map(java.util.Optional::of)
                        .defaultIfEmpty(java.util.Optional.empty());
        return Mono.zip(entitled, until).map(t -> {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("subscriptionPrice", subscriptionService.price());
            res.put("subscriptionDays", subscriptionService.days());
            res.put("subscribed", t.getT1());
            res.put("expiresAt", t.getT2().map(MasterclassSubscriptionService::iso).orElse(null));
            return res;
        });
    }

    /** Yozuv havolasi — faqat huquqi borlarga. */
    public Mono<Map<String, Object>> recording(BaseUser user, Long id) {
        return findVisible(id).flatMap(m -> {
            if (m.getRecordingUrl() == null || m.getRecordingUrl().isBlank()) {
                return Mono.error(new NotFoundException("Yozuv topilmadi"));
            }
            return subscriptionService.isEntitled(user).flatMap(ok -> ok
                    ? Mono.just(Map.<String, Object>of("url", m.getRecordingUrl()))
                    : Mono.error(new BadRequestException(MasterclassSubscriptionService.SUBSCRIPTION_REQUIRED)));
        });
    }

    public Mono<List<MasterclassDto>> listForUser(BaseUser user, String filter) {
        String f = filter == null ? "all" : filter.trim().toLowerCase();
        Flux<Masterclass> source = switch (f) {
            case "scheduled" -> masterclassRepository.findUpcoming();
            case "ended" -> masterclassRepository.findEnded(USER_ENDED_LIMIT);
            default -> masterclassRepository.findUpcoming()
                    .concatWith(masterclassRepository.findEnded(USER_ENDED_LIMIT));
        };
        return Mono.zip(source.collectList(), subscriptionService.isEntitled(user))
                .flatMap(t -> toDtos(t.getT1(), user.getId(), false)
                        .map(list -> {
                            // Huquqsiz foydalanuvchiga yozuv havolasi berilmaydi (hasRecording qoladi)
                            if (!t.getT2()) list.forEach(d -> d.setRecordingUrl(null));
                            return list;
                        }));
    }

    public Mono<Map<String, Object>> setReminder(BaseUser user, Long id, boolean on) {
        if (isGuest(user)) {
            return Mono.error(new ForbiddenException("Eslatma uchun ro'yxatdan o'ting"));
        }
        return findVisible(id).flatMap(m -> {
            if (!on) {
                return memberRepository.removeReminder(id, user.getId())
                        .then(Mono.fromSupplier(() -> Map.<String, Object>of("reminded", false)));
            }
            if (Masterclass.ENDED.equals(m.getStatus())) {
                return Mono.error(new BadRequestException("Masterklass tugagan"));
            }
            return memberRepository.addReminder(id, user.getId())
                    .then(Mono.fromSupplier(() -> Map.<String, Object>of("reminded", true)));
        });
    }

    public Mono<Map<String, Object>> join(BaseUser user, Long id) {
        Long userId = user.getId();
        return findVisible(id).flatMap(m -> {
            if (Masterclass.ENDED.equals(m.getStatus())) {
                return Mono.error(new BadRequestException("Masterklass tugagan"));
            }
            if (!Masterclass.LIVE.equals(m.getStatus())) {
                return Mono.error(new BadRequestException("Masterklass hali boshlanmagan"));
            }
            boolean moderator = isAdminRole(user.getRole()) || Objects.equals(m.getTeacherId(), userId);
            Mono<Boolean> entitled = moderator ? Mono.just(true) : subscriptionService.isEntitled(user);
            return entitled.flatMap(ok -> {
                if (!ok) {
                    return Mono.error(new BadRequestException(MasterclassSubscriptionService.SUBSCRIPTION_REQUIRED));
                }
                return joinEntitled(user, m, moderator);
            });
        });
    }

    private Mono<Map<String, Object>> joinEntitled(BaseUser user, Masterclass m, boolean moderator) {
        Long userId = user.getId();
        Long id = m.getId();
        if (!moderator && m.getHostJoinedAt() == null) {
            return Mono.error(new BadRequestException("Ustoz hali kirmadi. U kirgach, tugma ochiladi."));
        }
        Mono<Void> markHost = moderator && m.getHostJoinedAt() == null
                ? masterclassRepository.markHostJoined(id, nowUtc()).then()
                : Mono.empty();
        // Davomat: faqat o'quvchilar (mehmon emas); takroriy kirishda ham bitta qator.
        Mono<Void> attendance = !moderator && user.getRole() == UserRole.STUDENT && !isGuest(user)
                ? memberRepository.addParticipant(id, userId)
                : Mono.empty();
        return markHost.then(attendance).then(Mono.fromCallable(() -> {
            String name = ((user.getFirstName() == null ? "" : user.getFirstName()) + " "
                    + (user.getLastName() == null ? "" : user.getLastName())).trim();
            String url = jitsiService.joinUrl(m.getRoomUrl(), userId, name, user.getEmail(), moderator);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("url", url);
            res.put("moderator", moderator);
            res.put("jaas", jitsiService.isJaas());
            return res;
        }));
    }

    // ── Ustoz ───────────────────────────────────────────────

    public Mono<List<MasterclassDto>> listForTeacher(Long teacherId) {
        return masterclassRepository.findUpcomingByTeacher(teacherId)
                .concatWith(masterclassRepository.findEndedByTeacher(teacherId, TEACHER_ENDED_LIMIT))
                .collectList()
                .flatMap(list -> toDtos(list, null, false));
    }

    // ── Admin ───────────────────────────────────────────────

    public Mono<List<MasterclassDto>> listForAdmin() {
        return masterclassRepository.findUpcoming()
                .concatWith(masterclassRepository.findEnded(ADMIN_ENDED_LIMIT))
                .collectList()
                .flatMap(list -> toDtos(list, null, true));
    }

    public Mono<MasterclassDto> create(Long adminId, MasterclassRequest req) {
        return validate(req).flatMap(v -> {
            LocalDateTime now = nowUtc();
            Masterclass m = Masterclass.builder()
                    .title(v.title)
                    .description(v.description)
                    .languageId(v.languageId)
                    .teacherId(v.teacherId)
                    .teacherName(v.teacherName)
                    .teacherBio(v.teacherBio)
                    .scheduledAt(v.scheduledAt)
                    .durationMinutes(v.durationMinutes)
                    .status(Masterclass.SCHEDULED)
                    .createdBy(adminId)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            return masterclassRepository.save(m);
        }).flatMap(this::toAdminDto);
    }

    public Mono<MasterclassDto> update(Long id, MasterclassRequest req) {
        return findVisible(id).flatMap(m -> {
            if (Masterclass.ENDED.equals(m.getStatus())) {
                return Mono.error(new BadRequestException("Tugagan masterklassni tahrirlab bo'lmaydi"));
            }
            return validate(req).flatMap(v -> {
                m.setTitle(v.title);
                m.setDescription(v.description);
                m.setLanguageId(v.languageId);
                m.setTeacherId(v.teacherId);
                m.setTeacherName(v.teacherName);
                m.setTeacherBio(v.teacherBio);
                m.setScheduledAt(v.scheduledAt);
                m.setDurationMinutes(v.durationMinutes);
                m.setUpdatedAt(nowUtc());
                return masterclassRepository.save(m);
            });
        }).flatMap(this::toAdminDto);
    }

    public Mono<Map<String, Object>> delete(Long id) {
        return findVisible(id).flatMap(m -> switch (m.getStatus()) {
            case Masterclass.LIVE -> Mono.error(new BadRequestException("Avval masterklassni tugating"));
            case Masterclass.ENDED -> masterclassRepository.deleteById(id)
                    .then(fileStorageService.deleteStoredFiles(photoPaths(m.getTeacherPhoto())))
                    .then(Mono.fromSupplier(() -> Map.<String, Object>of("deleted", true)));
            default -> masterclassRepository.markCancelled(id, nowUtc()).flatMap(n -> n > 0
                    ? Mono.just(Map.<String, Object>of("deleted", true))
                    : Mono.error(new BadRequestException("Masterklass holati o'zgardi, sahifani yangilang")));
        });
    }

    /** Ustoz rasmini yuklash/almashtirish (eski fayl muvaffaqiyatdan keyin o'chiriladi). */
    public Mono<MasterclassDto> setTeacherPhoto(Long id, FilePart file) {
        return findVisible(id)
                .flatMap(m -> fileStorageService.saveMasterclassPhoto(id, file, m.getTeacherPhoto())
                        .flatMap(path -> {
                            m.setTeacherPhoto(path);
                            m.setUpdatedAt(nowUtc());
                            return masterclassRepository.save(m);
                        }))
                .flatMap(this::toAdminDto);
    }

    /** Ustoz rasmini olib tashlash — DTO ustoz-user avatariga (bo'lsa) qaytadi. */
    public Mono<MasterclassDto> clearTeacherPhoto(Long id) {
        return findVisible(id).flatMap(m -> {
            String old = m.getTeacherPhoto();
            m.setTeacherPhoto(null);
            m.setUpdatedAt(nowUtc());
            return masterclassRepository.save(m)
                    .flatMap(saved -> fileStorageService.deleteStoredFiles(photoPaths(old)).thenReturn(saved));
        }).flatMap(this::toAdminDto);
    }

    private static List<String> photoPaths(String path) {
        return path == null || path.isBlank() ? List.of() : List.of(path);
    }

    public Mono<MasterclassDto> start(Long id) {
        return findVisible(id).flatMap(m -> {
            if (!Masterclass.SCHEDULED.equals(m.getStatus())) {
                return Mono.error(new BadRequestException(Masterclass.LIVE.equals(m.getStatus())
                        ? "Masterklass allaqachon boshlangan"
                        : "Masterklass tugagan"));
            }
            String roomUrl = jitsiService.roomUrl("oazis-mk-" + id + "-" + randomSuffix());
            return masterclassRepository.markLive(id, roomUrl, nowUtc()).flatMap(n -> {
                if (n == 0) {
                    return Mono.error(new BadRequestException("Masterklass holati o'zgardi, sahifani yangilang"));
                }
                notifyReminders(id, m.getTitle());
                return masterclassRepository.findById(id);
            });
        }).flatMap(this::toAdminDto);
    }

    public Mono<MasterclassDto> end(Long id) {
        return findVisible(id).flatMap(m -> {
            if (!Masterclass.LIVE.equals(m.getStatus())) {
                return Mono.error(new BadRequestException(Masterclass.ENDED.equals(m.getStatus())
                        ? "Masterklass allaqachon tugagan"
                        : "Masterklass hali boshlanmagan"));
            }
            return masterclassRepository.markEnded(id, nowUtc()).flatMap(n -> n > 0
                    ? masterclassRepository.findById(id)
                    : Mono.error(new BadRequestException("Masterklass holati o'zgardi, sahifani yangilang")));
        }).flatMap(this::toAdminDto);
    }

    public Mono<MasterclassDto> setRecording(Long id, String recordingUrl) {
        String url = recordingUrl == null ? null : recordingUrl.trim();
        if (url != null && url.isEmpty()) url = null;
        if (url != null) {
            if (url.length() > 1000) {
                return Mono.error(new BadRequestException("Yozuv havolasi juda uzun"));
            }
            if (!(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("/"))) {
                return Mono.error(new BadRequestException("Yozuv havolasi http(s):// bilan boshlanishi kerak"));
            }
        }
        final String finalUrl = url;
        return findVisible(id).flatMap(m -> {
            if (!Masterclass.ENDED.equals(m.getStatus())) {
                return Mono.error(new BadRequestException("Yozuv faqat tugagan masterklassga qo'shiladi"));
            }
            m.setRecordingUrl(finalUrl);
            m.setUpdatedAt(nowUtc());
            return masterclassRepository.save(m);
        }).flatMap(this::toAdminDto);
    }

    public Mono<List<Map<String, Object>>> participants(Long id) {
        return findVisible(id).flatMap(m -> memberRepository.findParticipants(id).map(p -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("userId", p.userId());
            String name = ((p.firstName() != null ? p.firstName().trim() : "") + " "
                    + (p.lastName() != null ? p.lastName().trim() : "")).trim();
            row.put("name", name.isEmpty() ? "Foydalanuvchi" : name);
            row.put("avatarUrl", AuthResponse.publicAvatar(p.avatarUrl()));
            row.put("joinedAt", iso(p.joinedAt()));
            return row;
        }).collectList());
    }

    // ── Ichki yordamchilar ──────────────────────────────────

    /** Topilmasa yoki CANCELLED bo'lsa — 404. */
    private Mono<Masterclass> findVisible(Long id) {
        return masterclassRepository.findById(id)
                .filter(m -> !Masterclass.CANCELLED.equals(m.getStatus()))
                .switchIfEmpty(Mono.error(new NotFoundException("Masterklass topilmadi")));
    }

    /** Eslatma qo'yganlarga push — fon rejimida, xatolar faqat log qilinadi. */
    private void notifyReminders(Long id, String title) {
        Map<String, String> data = Map.of("type", "masterclass", "masterclassId", String.valueOf(id));
        memberRepository.reminderTokens(id)
                .flatMap(token -> fcmService.send(token, "Masterklass boshlandi", title, data), 8)
                .then()
                .subscribe(
                        ignored -> { },
                        e -> log.warn("Masterklass {} push xatosi: {}", id, e.getMessage()));
    }

    private Mono<MasterclassDto> toAdminDto(Masterclass m) {
        return toDtos(List.of(m), null, true).map(list -> list.get(0));
    }

    private Mono<List<MasterclassDto>> toDtos(List<Masterclass> list, Long userId, boolean admin) {
        if (list.isEmpty()) return Mono.just(new ArrayList<>());
        List<Long> ids = list.stream().map(Masterclass::getId).toList();
        Set<Long> languageIds = new HashSet<>();
        Set<Long> teacherIds = new HashSet<>();
        for (Masterclass m : list) {
            if (m.getLanguageId() != null) languageIds.add(m.getLanguageId());
            if (m.getTeacherId() != null) teacherIds.add(m.getTeacherId());
        }
        Mono<Map<Long, Language>> languages = languageIds.isEmpty()
                ? Mono.just(Map.of())
                : languageRepository.findAllById(languageIds).collectMap(Language::getId);
        Mono<Map<Long, BaseUser>> teachers = teacherIds.isEmpty()
                ? Mono.just(Map.of())
                : userRepository.findAllById(teacherIds).collectMap(BaseUser::getId);
        Mono<Map<Long, Integer>> participants = memberRepository.participantCounts(ids);
        Mono<Map<Long, Integer>> reminders = admin
                ? memberRepository.reminderCounts(ids)
                : Mono.just(Map.of());
        Mono<Set<Long>> reminded = userId != null
                ? memberRepository.remindedIds(userId, ids)
                : Mono.just(Set.of());

        return Mono.zip(languages, teachers, participants, reminders, reminded).map(t -> {
            List<MasterclassDto> out = new ArrayList<>(list.size());
            for (Masterclass m : list) {
                Language lang = m.getLanguageId() == null ? null : t.getT1().get(m.getLanguageId());
                BaseUser teacher = m.getTeacherId() == null ? null : t.getT2().get(m.getTeacherId());
                String teacherName = m.getTeacherName();
                String teacherAvatar = null;
                if (teacher != null) {
                    String full = ((teacher.getFirstName() == null ? "" : teacher.getFirstName().trim()) + " "
                            + (teacher.getLastName() == null ? "" : teacher.getLastName().trim())).trim();
                    if (!full.isEmpty()) teacherName = full;
                    teacherAvatar = AuthResponse.publicAvatar(teacher.getAvatarUrl());
                }
                String photo = AuthResponse.publicAvatar(m.getTeacherPhoto());
                if (photo != null) teacherAvatar = photo;
                out.add(MasterclassDto.builder()
                        .id(m.getId())
                        .title(m.getTitle())
                        .description(m.getDescription())
                        .languageId(m.getLanguageId())
                        .languageName(lang == null ? null : lang.getName())
                        .languageFlag(lang == null ? null : lang.getFlagEmoji())
                        .teacherId(m.getTeacherId())
                        .teacherName(teacherName)
                        .teacherBio(m.getTeacherBio())
                        .teacherAvatarUrl(teacherAvatar)
                        .scheduledAt(iso(m.getScheduledAt()))
                        .durationMinutes(m.getDurationMinutes())
                        .status(m.getStatus())
                        .startedAt(iso(m.getStartedAt()))
                        .endedAt(iso(m.getEndedAt()))
                        .recordingUrl(m.getRecordingUrl())
                        .hasRecording(m.getRecordingUrl() != null && !m.getRecordingUrl().isBlank())
                        .reminded(t.getT5().contains(m.getId()))
                        .participantCount(t.getT3().getOrDefault(m.getId(), 0))
                        .reminderCount(t.getT4().getOrDefault(m.getId(), 0))
                        .build());
            }
            return out;
        });
    }

    private record Validated(String title, String description, Long languageId, Long teacherId,
                             String teacherName, String teacherBio, LocalDateTime scheduledAt,
                             int durationMinutes) {}

    private Mono<Validated> validate(MasterclassRequest req) {
        if (req == null) return Mono.error(new BadRequestException("So'rov bo'sh"));
        String title = req.getTitle() == null ? "" : req.getTitle().trim();
        if (title.length() < 3 || title.length() > 200) {
            return Mono.error(new BadRequestException("Sarlavha 3–200 belgidan iborat bo'lishi kerak"));
        }
        if (req.getScheduledAt() == null || req.getScheduledAt().isBlank()) {
            return Mono.error(new BadRequestException("Boshlanish vaqti (scheduledAt) majburiy"));
        }
        LocalDateTime scheduledAt;
        try {
            scheduledAt = parseUtc(req.getScheduledAt().trim());
        } catch (Exception e) {
            return Mono.error(new BadRequestException("Boshlanish vaqti noto'g'ri formatda"));
        }
        int duration = req.getDurationMinutes() == null ? 60 : req.getDurationMinutes();
        if (duration <= 0 || duration > 1440) {
            return Mono.error(new BadRequestException("Davomiylik 1–1440 daqiqa bo'lishi kerak"));
        }
        String description = req.getDescription() == null || req.getDescription().isBlank()
                ? null : req.getDescription().trim();
        String teacherName = req.getTeacherName() == null || req.getTeacherName().isBlank()
                ? null : req.getTeacherName().trim();
        if (teacherName != null && teacherName.length() > 150) {
            return Mono.error(new BadRequestException("Ustoz ismi 150 belgidan oshmasligi kerak"));
        }
        String teacherBio = req.getTeacherBio() == null || req.getTeacherBio().isBlank()
                ? null : req.getTeacherBio().trim();
        if (teacherBio != null && teacherBio.length() > 2000) {
            return Mono.error(new BadRequestException("Ustoz haqida matn 2000 belgidan oshmasligi kerak"));
        }
        Mono<Boolean> languageOk = req.getLanguageId() == null
                ? Mono.just(true)
                : languageRepository.existsById(req.getLanguageId());
        Mono<Boolean> teacherOk = req.getTeacherId() == null
                ? Mono.just(true)
                : userRepository.existsById(req.getTeacherId());
        return Mono.zip(languageOk, teacherOk).flatMap(t -> {
            if (!t.getT1()) return Mono.error(new NotFoundException("Til topilmadi"));
            if (!t.getT2()) return Mono.error(new NotFoundException("Ustoz topilmadi"));
            return Mono.just(new Validated(title, description, req.getLanguageId(), req.getTeacherId(),
                    teacherName, teacherBio, scheduledAt, duration));
        });
    }

    /** Zonali ISO-8601 → UTC LocalDateTime. Zonasiz qiymat UTC deb qabul qilinadi. */
    private static LocalDateTime parseUtc(String s) {
        try {
            return LocalDateTime.ofInstant(Instant.parse(s), ZoneOffset.UTC);
        } catch (Exception ignored) {
            // davom etamiz
        }
        try {
            return OffsetDateTime.parse(s).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (Exception ignored) {
            // davom etamiz
        }
        return LocalDateTime.parse(s);
    }

    /** UTC LocalDateTime → "2026-12-20T14:00:00Z". */
    private static String iso(LocalDateTime t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.SECONDS).toInstant(ZoneOffset.UTC).toString();
    }

    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static String randomSuffix() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) sb.append(ROOM_ALPHABET.charAt(RANDOM.nextInt(ROOM_ALPHABET.length())));
        return sb.toString();
    }
}
