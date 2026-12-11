package uz.sevenEdu.teacherBot.chat.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.chat.dto.ChatMessageDto;
import uz.sevenEdu.teacherBot.chat.entity.ChatMessage;
import uz.sevenEdu.teacherBot.chat.entity.CourseChatMessage;
import uz.sevenEdu.teacherBot.chat.repository.ChatMessageRepository;
import uz.sevenEdu.teacherBot.chat.repository.CourseChatMessageRepository;
import uz.sevenEdu.teacherBot.chat.repository.ConferenceParticipantRepository;
import uz.sevenEdu.teacherBot.chat.repository.CourseTeacherRepository;
import uz.sevenEdu.teacherBot.common.service.FileStorageService;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.notification.entity.Notification;
import uz.sevenEdu.teacherBot.notification.repository.NotificationRepository;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import uz.sevenEdu.teacherBot.chat.entity.CourseTeacher;
import uz.sevenEdu.teacherBot.course.entity.Course;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

@Service
@RequiredArgsConstructor
public class ChatService {

    private final ChatMessageRepository chatMessageRepository;
    private final CourseChatMessageRepository courseChatMessageRepository;
    private final CourseTeacherRepository courseTeacherRepository;
    private final UserCourseRepository userCourseRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final FileStorageService fileStorageService;
    private final uz.sevenEdu.teacherBot.course.repository.CourseRepository courseRepository;
    private final uz.sevenEdu.teacherBot.course.repository.LanguageRepository languageRepository;
    private final JitsiService jitsiService;
    private final ConferenceParticipantRepository conferenceParticipantRepository;

    // ═══════════════════════════════════════════════════════
    // SHAXSIY CHAT (o'quvchi ↔ o'qituvchi)
    // ═══════════════════════════════════════════════════════

    public Flux<ChatMessageDto> getHistory(Long courseId, Long studentId) {
        return chatMessageRepository.findByCourseAndStudent(courseId, studentId)
                .map(this::toDto);
    }

    public Mono<ChatMessageDto> saveMessage(Long courseId, Long studentId, Long senderId,
                                            String senderRole, String text,
                                            String mediaPath, String mediaType, String mediaName) {
        ChatMessage msg = ChatMessage.builder()
                .courseId(courseId)
                .studentId(studentId)
                .senderId(senderId)
                .senderRole(senderRole)
                .text(text)
                .mediaPath(mediaPath)
                .mediaType(mediaType)
                .mediaName(mediaName)
                .createdAt(LocalDateTime.now())
                .build();
        return chatMessageRepository.save(msg)
                .flatMap(saved -> {
                    ChatMessageDto dto = toDto(saved);
                    if ("teacher".equalsIgnoreCase(senderRole)) {
                        Notification n = Notification.builder()
                                .userId(studentId)
                                .title("Ustoz xabar yubordi")
                                .body(notifBody(text, mediaType, mediaName))
                                .type("CHAT")
                                .refId(saved.getCourseId())
                                .isRead(false)
                                .createdAt(LocalDateTime.now())
                                .build();
                        return notificationRepository.save(n).thenReturn(dto);
                    }
                    // O'quvchi yozganda — kursning barcha ustozlariga bildirishnoma,
                    // aks holda ustoz chatni ochmaguncha savoldan bexabar qoladi.
                    return userFullName(studentId)
                            .flatMapMany(studentName -> teacherIdsOfCourse(courseId)
                                    .flatMap(teacherId -> notificationRepository.save(Notification.builder()
                                            .userId(teacherId)
                                            .title("O'quvchidan savol: " + studentName)
                                            .body(notifBody(text, mediaType, mediaName))
                                            .type("CHAT")
                                            .refId(saved.getCourseId())
                                            .isRead(false)
                                            .createdAt(LocalDateTime.now())
                                            .build())))
                            .then(Mono.just(dto));
                });
    }

    public Mono<Boolean> isTeacherOfCourse(Long courseId, Long teacherId) {
        // 1) Kursga to'g'ridan-to'g'ri biriktirilgan bo'lsa
        return courseTeacherRepository.findByCourseIdAndTeacherId(courseId, teacherId)
                .map(ct -> true)
                .defaultIfEmpty(false)
                .flatMap(assigned -> assigned
                        ? Mono.just(true)
                        // 2) Yoki o'qituvchi mutaxassisligi (tillari) kurs tiliga mos kelsa
                        : specializationCoversCourse(courseId, teacherId));
    }

    /**
     * Ustozning barcha kurslari: to'g'ridan-to'g'ri biriktirilganlar VA mutaxassisligi
     * (tillari) mos keladigan kurslar. isTeacherOfCourse bilan bir xil qoida — aks holda
     * ustoz chatga kira olardi-yu, panelda kurs/o'quvchi/chatlarini ko'rmas edi.
     */
    public Mono<List<Long>> teacherCourseIds(Long teacherId) {
        Mono<Set<Long>> assigned = courseTeacherRepository.findByTeacherId(teacherId)
                .map(CourseTeacher::getCourseId)
                .collect(java.util.stream.Collectors.toSet());
        Mono<Set<Long>> bySpecialization = userRepository.findById(teacherId)
                .flatMapMany(user -> {
                    Set<String> langs = specializationLanguages(user.getSpecialization());
                    if (user.getRole() != UserRole.TEACHER || langs.isEmpty()) return Flux.<Long>empty();
                    return languageRepository.findAll()
                            .filter(l -> l.getName() != null && langs.contains(normalizeLang(l.getName())))
                            .flatMap(l -> courseRepository.findByLanguageId(l.getId()))
                            .map(Course::getId);
                })
                .collect(java.util.stream.Collectors.toSet());
        return Mono.zip(assigned, bySpecialization).map(t -> {
            Set<Long> all = new TreeSet<>(t.getT1());
            all.addAll(t.getT2());
            return (List<Long>) new ArrayList<>(all);
        });
    }

    /** Kursning barcha ustozlari (biriktirilgan + mutaxassisligi mos). */
    public Flux<Long> teacherIdsOfCourse(Long courseId) {
        Flux<Long> assigned = courseTeacherRepository.findByCourseId(courseId)
                .map(CourseTeacher::getTeacherId);
        Flux<Long> bySpecialization = courseRepository.findById(courseId)
                .filter(c -> c.getLanguageId() != null)
                .flatMap(c -> languageRepository.findById(c.getLanguageId()))
                .filter(l -> l.getName() != null)
                .flatMapMany(l -> userRepository.findByRole(UserRole.TEACHER.name())
                        .filter(u -> specializationLanguages(u.getSpecialization())
                                .contains(normalizeLang(l.getName())))
                        .map(BaseUser::getId));
        return Flux.concat(assigned, bySpecialization).distinct();
    }

    /** Rol DB'dan (JWT ichidagi rol eskirgan bo'lishi mumkin). Foydalanuvchi yo'q bo'lsa bo'sh. */
    public Mono<UserRole> roleOf(Long userId) {
        return userRepository.findById(userId)
                .filter(u -> u.getRole() != null)
                .map(BaseUser::getRole);
    }

    private static String normalizeLang(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    private static Set<String> specializationLanguages(String specialization) {
        Set<String> result = new HashSet<>();
        if (specialization == null) return result;
        for (String s : specialization.split(",")) {
            if (!s.isBlank()) result.add(normalizeLang(s));
        }
        return result;
    }

    /** O'qituvchi mutaxassisligidagi tillar kursning tiliga mos keladimi. */
    private Mono<Boolean> specializationCoversCourse(Long courseId, Long teacherId) {
        return courseRepository.findById(courseId)
                .flatMap(course -> {
                    if (course.getLanguageId() == null) return Mono.just(false);
                    return Mono.zip(
                            languageRepository.findById(course.getLanguageId()),
                            userRepository.findById(teacherId)
                    ).map(t -> {
                        String langName = t.getT1().getName();
                        String spec = t.getT2().getSpecialization();
                        if (langName == null || spec == null || spec.isBlank()) return false;
                        for (String s : spec.split(",")) {
                            if (s.trim().equalsIgnoreCase(langName.trim())) return true;
                        }
                        return false;
                    });
                })
                .defaultIfEmpty(false);
    }

    // ═══════════════════════════════════════════════════════
    // KURS GURUH CHAT (barcha o'quvchi + o'qituvchilar)
    // ═══════════════════════════════════════════════════════

    public Flux<ChatMessageDto> getGroupHistory(Long courseId) {
        // Faqat oxirgi 100 ta xabar — WS ulanishida butun tarix yuborilmaydi
        // Konferensiya qatnashchilari soni bitta guruhlangan so'rov bilan qo'shiladi (N+1 emas)
        return courseChatMessageRepository.findLast100ByCourseId(courseId)
                .map(this::toGroupDto)
                .collectList()
                .flatMapMany(list -> {
                    List<Long> confIds = list.stream()
                            .filter(d -> "conference".equals(d.getMessageType()) && d.getId() != null)
                            .map(ChatMessageDto::getId)
                            .toList();
                    if (confIds.isEmpty()) return Flux.fromIterable(list);
                    return conferenceParticipantRepository.countByMessageIds(confIds)
                            .flatMapMany(counts -> {
                                for (ChatMessageDto d : list) {
                                    if ("conference".equals(d.getMessageType())) {
                                        d.setParticipantCount(counts.getOrDefault(d.getId(), 0));
                                    }
                                }
                                return Flux.fromIterable(list);
                            });
                });
    }

    /** Bitta konferensiya xabari DTO'si — qatnashchilar soni bilan. */
    private Mono<ChatMessageDto> toGroupDtoWithCount(CourseChatMessage m) {
        ChatMessageDto dto = toGroupDto(m);
        if (!"conference".equals(dto.getMessageType()) || dto.getId() == null) return Mono.just(dto);
        return conferenceParticipantRepository.countByMessageId(dto.getId())
                .map(count -> {
                    dto.setParticipantCount(count);
                    return dto;
                });
    }

    /** O'quvchining konferensiyaga qo'shilganini yozadi (takroriy qo'shilish — bitta qator). */
    public Mono<Void> recordConferenceParticipant(Long messageId, Long userId) {
        return conferenceParticipantRepository.addParticipant(messageId, userId);
    }

    /**
     * Kursning barcha faol konferensiyalarini tugatadi: conferenceActive=false, pinned=false,
     * conferenceEndedAt=now. Har bir yangilangan xabar DTO'si qaytadi (xonaga tarqatish uchun).
     */
    public Flux<ChatMessageDto> endActiveConferences(Long courseId) {
        LocalDateTime now = LocalDateTime.now();
        return courseChatMessageRepository.findActiveConferences(courseId)
                .concatMap(conf -> {
                    conf.setConferenceActive(false);
                    conf.setPinned(false);
                    if (conf.getConferenceEndedAt() == null) conf.setConferenceEndedAt(now);
                    conf.setText("📹 Konferensiya tugadi");
                    return courseChatMessageRepository.save(conf).flatMap(this::toGroupDtoWithCount);
                });
    }

    public Mono<ChatMessageDto> saveGroupMessage(Long courseId, Long senderId, String senderRole,
                                                 String senderName, String text,
                                                 String mediaPath, String mediaType, String mediaName) {
        CourseChatMessage msg = CourseChatMessage.builder()
                .courseId(courseId)
                .senderId(senderId)
                .senderRole(senderRole)
                .senderName(senderName)
                .text(text)
                .mediaPath(mediaPath)
                .mediaType(mediaType)
                .mediaName(mediaName)
                .messageType("message")
                .pinned(false)
                .conferenceActive(false)
                .createdAt(LocalDateTime.now())
                .build();
        return courseChatMessageRepository.save(msg).map(this::toGroupDto);
    }

    // ═══════════════════════════════════════════════════════
    // VIDEO KONFERENSIYA (Jitsi Meet)
    // ═══════════════════════════════════════════════════════

    /**
     * Ustoz kurs guruh chatida yangi video konferensiya boshlaydi.
     * Avval o'sha kursning barcha faol konferensiyalari tugatiladi (ended_at=now) — ular ham
     * qaytariladi (xonaga tarqatish uchun), so'ng noyob Jitsi xona linki bilan pinned
     * konferensiya xabari yaratiladi (oxirgi element).
     */
    public Flux<ChatMessageDto> startConference(Long courseId, Long senderId, String senderName,
                                                String note, String scheduledAt) {
        return Flux.concat(endActiveConferences(courseId), Mono.defer(() -> {
                    String room = "OazisCourse" + courseId + "-"
                            + java.util.UUID.randomUUID().toString().substring(0, 8);
                    // JaaS sozlangan bo'lsa 8x8.vc xonasi (ustoz JWT bilan moderator), aks holda meet.jit.si
                    String url = jitsiService.roomUrl(room);
                    String text = (note != null && !note.isBlank())
                            ? note.trim()
                            : "📹 Video konferensiya e'lon qilindi";
                    LocalDateTime startAt;
                    if (scheduledAt != null && !scheduledAt.isBlank()) {
                        try {
                            startAt = LocalDateTime.parse(scheduledAt.trim());
                        } catch (Exception e) {
                            startAt = LocalDateTime.now();
                        }
                    } else {
                        startAt = LocalDateTime.now();
                    }
                    CourseChatMessage msg = CourseChatMessage.builder()
                            .courseId(courseId)
                            .senderId(senderId)
                            .senderRole("teacher")
                            .senderName(senderName)
                            .text(text)
                            .messageType("conference")
                            .pinned(true)
                            .conferenceActive(true)
                            .conferenceUrl(url)
                            .conferenceStartAt(startAt)
                            .createdAt(LocalDateTime.now())
                            .build();
                    return courseChatMessageRepository.save(msg).flatMap(this::toGroupDtoWithCount);
                }));
    }

    /**
     * Ustoz faol konferensiyani tugatadi: conferenceActive=false, pinned=false,
     * conferenceEndedAt=now qilib yangilanadi va DTO(lar) qaytariladi.
     * Faol konferensiya bo'lmasa bo'sh.
     */
    public Flux<ChatMessageDto> endConference(Long courseId, Long senderId, String senderName) {
        return endActiveConferences(courseId);
    }

    /** Kursning hozirgi faol konferensiyasini qaytaradi (bo'lmasa Mono.empty()). */
    public Mono<ChatMessageDto> getActiveConference(Long courseId) {
        return courseChatMessageRepository
                .findFirstByCourseIdAndConferenceActiveTrueAndMessageType(courseId, "conference")
                .flatMap(this::toGroupDtoWithCount);
    }

    /**
     * Foydalanuvchi kurs a'zosimi: ro'yxatdan o'tgan o'quvchi, admin YOKI shu kursning o'qituvchisi.
     */
    public Mono<Boolean> isMemberOfCourse(Long courseId, Long userId) {
        return userCourseRepository.existsByUserIdAndCourseId(userId, courseId)
                .flatMap(enrolled -> enrolled
                        ? Mono.just(true)
                        // Admin (ADMIN/HEAD_ADMIN) barcha kurs guruh chatlarining a'zosi
                        : roleOf(userId).map(ChatService::isAdminRole).defaultIfEmpty(false)
                                .flatMap(admin -> admin
                                        ? Mono.just(true)
                                        : isTeacherOfCourse(courseId, userId)));
    }

    public static boolean isAdminRole(UserRole role) {
        return role == UserRole.ADMIN || role == UserRole.HEAD_ADMIN;
    }

    /**
     * Foydalanuvchining to'liq ismini qaytaradi (xabar ustida ko'rsatish uchun).
     */
    public Mono<String> userFullName(Long userId) {
        return userRepository.findById(userId)
                .map(u -> {
                    String fn = u.getFirstName() != null ? u.getFirstName() : "";
                    String ln = u.getLastName() != null ? u.getLastName() : "";
                    String full = (fn + " " + ln).trim();
                    return full.isEmpty() ? "Foydalanuvchi" : full;
                })
                .defaultIfEmpty("Foydalanuvchi");
    }

    // ═══════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════

    private String notifBody(String text, String mediaType, String mediaName) {
        if (text != null && !text.isBlank()) {
            return text.length() > 100 ? text.substring(0, 100) + "..." : text;
        }
        String label = mediaLabel(mediaType, mediaName);
        return label != null ? label : "";
    }

    /**
     * Matnsiz media xabar uchun qisqa yorliq (chatlar ro'yxati / bildirishnoma):
     * "📷 Rasm", "🎬 Video", "🎵 Audio", "📎 {fayl nomi yoki Fayl}". Media bo'lmasa null.
     */
    public static String mediaLabel(String mediaType, String mediaName) {
        if (mediaType == null || mediaType.isBlank()) return null;
        return switch (mediaType) {
            case "image" -> "📷 Rasm";
            case "video" -> "🎬 Video";
            case "audio" -> "🎵 Audio";
            default -> "📎 " + (mediaName != null && !mediaName.isBlank() ? mediaName.trim() : "Fayl");
        };
    }

    private ChatMessageDto toDto(ChatMessage m) {
        return ChatMessageDto.builder()
                .id(m.getId())
                .courseId(m.getCourseId())
                .studentId(m.getStudentId())
                .senderId(m.getSenderId())
                .senderRole(m.getSenderRole())
                .text(m.getText())
                .mediaUrl(fileStorageService.toPublicUrl(m.getMediaPath()))
                .mediaType(m.getMediaType())
                .mediaName(m.getMediaName())
                .createdAt(m.getCreatedAt() != null ? m.getCreatedAt().toString() : null)
                .type("message")
                .build();
    }

    private ChatMessageDto toGroupDto(CourseChatMessage m) {
        return ChatMessageDto.builder()
                .id(m.getId())
                .courseId(m.getCourseId())
                .senderId(m.getSenderId())
                .senderRole(m.getSenderRole())
                .senderName(m.getSenderName())
                .text(m.getText())
                .mediaUrl(fileStorageService.toPublicUrl(m.getMediaPath()))
                .mediaType(m.getMediaType())
                .mediaName(m.getMediaName())
                .createdAt(m.getCreatedAt() != null ? m.getCreatedAt().toString() : null)
                .type("message")
                .messageType(m.getMessageType() != null ? m.getMessageType() : "message")
                .pinned(m.getPinned() != null ? m.getPinned() : false)
                .conferenceUrl(m.getConferenceUrl())
                .conferenceActive(m.getConferenceActive() != null ? m.getConferenceActive() : false)
                .conferenceStartAt(m.getConferenceStartAt() != null ? m.getConferenceStartAt().toString() : null)
                .conferenceHostJoined(m.getConferenceHostJoinedAt() != null)
                .conferenceEndedAt(m.getConferenceEndedAt() != null ? m.getConferenceEndedAt().toString() : null)
                .participantCount("conference".equals(m.getMessageType()) ? 0 : null)
                .build();
    }

    /**
     * Ustoz konferensiyaga kirdi deb belgilaydi (faqat birinchi marta). Yangi belgilangan
     * bo'lsa yangilangan DTO qaytadi (xonaga tarqatish uchun), avval belgilangan bo'lsa — empty.
     */
    public Mono<ChatMessageDto> markConferenceHostJoined(CourseChatMessage m) {
        if (m.getConferenceHostJoinedAt() != null) return Mono.empty();
        m.setConferenceHostJoinedAt(LocalDateTime.now());
        return courseChatMessageRepository.save(m).flatMap(this::toGroupDtoWithCount);
    }
}
