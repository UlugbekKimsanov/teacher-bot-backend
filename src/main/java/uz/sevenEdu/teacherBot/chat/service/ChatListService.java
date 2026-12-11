package uz.sevenEdu.teacherBot.chat.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.chat.config.GroupChatWebSocketHandler;
import uz.sevenEdu.teacherBot.chat.dto.ChatListItemDto;
import uz.sevenEdu.teacherBot.chat.dto.ChatSettingsDto;
import uz.sevenEdu.teacherBot.chat.entity.ChatMessage;
import uz.sevenEdu.teacherBot.chat.entity.CourseChatMessage;
import uz.sevenEdu.teacherBot.chat.entity.CourseChatSettings;
import uz.sevenEdu.teacherBot.chat.repository.ChatMessageRepository;
import uz.sevenEdu.teacherBot.chat.repository.CourseChatMessageRepository;
import uz.sevenEdu.teacherBot.chat.repository.CourseChatSettingsRepository;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.service.FileStorageService;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.course.entity.Course;
import uz.sevenEdu.teacherBot.course.entity.UserCourse;
import uz.sevenEdu.teacherBot.course.repository.CourseRepository;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.user.enums.UserRole;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Chatlar ro'yxati (Telegram uslubida) va kurs guruh chati sozlamalari (avatar / fon).
 */
@Service
@RequiredArgsConstructor
public class ChatListService {

    public static final String KIND_AVATAR = "avatar";
    public static final String KIND_BACKGROUND = "background";
    private static final int PREVIEW_MAX = 120;

    private final ChatService chatService;
    private final CourseRepository courseRepository;
    private final UserCourseRepository userCourseRepository;
    private final CourseChatMessageRepository courseChatMessageRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final CourseChatSettingsRepository settingsRepository;
    private final FileStorageService fileStorageService;
    private final GroupChatWebSocketHandler groupChat;
    private final uz.sevenEdu.teacherBot.user.repository.UserRepository userRepository;

    // ═══════════════════════════════════════════════════════
    // Chatlar ro'yxati
    // ═══════════════════════════════════════════════════════

    public Mono<List<ChatListItemDto>> list(Long userId) {
        if (userId == null || GuestUtil.isGuest(userId)) return Mono.just(List.of());
        return chatService.roleOf(userId)
                .flatMap(role -> {
                    if (ChatService.isAdminRole(role)) {
                        return buildList(userId, courseRepository.findAll(), true, false);
                    }
                    if (role == UserRole.TEACHER) {
                        return chatService.teacherCourseIds(userId)
                                .flatMap(ids -> buildList(userId,
                                        ids.isEmpty() ? Flux.empty() : courseRepository.findAllById(ids),
                                        true, false));
                    }
                    Flux<Course> enrolled = userCourseRepository.findByUserId(userId)
                            .map(UserCourse::getCourseId)
                            .distinct()
                            .collectList()
                            .flatMapMany(ids -> ids.isEmpty() ? Flux.empty() : courseRepository.findAllById(ids));
                    return buildList(userId, enrolled, false, true);
                })
                .defaultIfEmpty(List.of());
    }

    private Mono<List<ChatListItemDto>> buildList(Long userId, Flux<Course> coursesFlux,
                                                  boolean canEdit, boolean withTeacherRooms) {
        return coursesFlux.collectList().flatMap(courses -> {
            if (courses.isEmpty()) return Mono.just(List.<ChatListItemDto>of());
            List<Long> ids = courses.stream().map(Course::getId).toList();

            Mono<Map<Long, CourseChatSettings>> settingsMono = settingsRepository.findAllById(ids)
                    .collectMap(CourseChatSettings::getCourseId, Function.identity());
            Mono<Map<Long, CourseChatMessage>> lastGroupMono = courseChatMessageRepository.findLastPerCourse(ids)
                    .collectMap(CourseChatMessage::getCourseId, Function.identity());
            Mono<Map<Long, ChatMessage>> lastDirectMono = withTeacherRooms
                    ? chatMessageRepository.findLastPerCourseForStudent(userId)
                            .collectMap(ChatMessage::getCourseId, Function.identity())
                    : Mono.just(Map.of());

            return Mono.zip(settingsMono, lastGroupMono, lastDirectMono).map(t -> {
                Map<Long, CourseChatSettings> settings = t.getT1();
                Map<Long, CourseChatMessage> lastGroup = t.getT2();
                Map<Long, ChatMessage> lastDirect = t.getT3();

                List<ChatListItemDto> items = new ArrayList<>();
                for (Course c : courses) {
                    CourseChatSettings s = settings.get(c.getId());
                    CourseChatMessage g = lastGroup.get(c.getId());
                    items.add(ChatListItemDto.builder()
                            .type("group")
                            .courseId(c.getId())
                            .courseName(c.getName())
                            .flagEmoji(c.getFlagEmoji())
                            .avatarUrl(groupAvatarUrl(c, s))
                            .backgroundUrl(s != null ? fileStorageService.toPublicUrl(s.getBackgroundImage()) : null)
                            .lastMessage(g != null ? preview(g.getText(), g.getMediaType(), g.getMediaName(), g.getMessageType()) : null)
                            .lastSenderName(g != null ? g.getSenderName() : null)
                            .lastSenderRole(g != null ? g.getSenderRole() : null)
                            .lastTime(g != null ? iso(g.getCreatedAt()) : null)
                            .canEdit(canEdit)
                            .build());
                    if (withTeacherRooms) {
                        ChatMessage d = lastDirect.get(c.getId());
                        items.add(ChatListItemDto.builder()
                                .type("teacher")
                                .courseId(c.getId())
                                .courseName(c.getName())
                                .flagEmoji(c.getFlagEmoji())
                                .avatarUrl(null)
                                .backgroundUrl(null)
                                .lastMessage(d != null ? preview(d.getText(), d.getMediaType(), d.getMediaName(), null) : null)
                                .lastSenderName(d == null ? null
                                        : (userId.equals(d.getSenderId()) ? "Siz" : "O'qituvchi"))
                                .lastSenderRole(d != null ? d.getSenderRole() : null)
                                .lastTime(d != null ? iso(d.getCreatedAt()) : null)
                                .canEdit(false)
                                .build());
                    }
                }
                items.sort(LIST_ORDER);
                return items;
            });
        });
    }

    /** lastTime kamayish tartibida; lastTime yo'qlar oxirida, so'ng kurs nomi bo'yicha. */
    private static final Comparator<ChatListItemDto> LIST_ORDER = Comparator
            .comparing((ChatListItemDto i) -> i.getLastTime() == null ? null : LocalDateTime.parse(i.getLastTime()),
                    Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder()))
            .thenComparing(i -> i.getCourseName() == null ? "" : i.getCourseName(), String.CASE_INSENSITIVE_ORDER);

    private static String iso(LocalDateTime t) {
        return t != null ? t.toString() : null;
    }

    private static String preview(String text, String mediaType, String mediaName, String messageType) {
        String result;
        if ("conference".equals(messageType)) {
            result = "🎥 Konferensiya";
        } else if (text != null && !text.isBlank()) {
            result = text.trim();
        } else {
            String label = ChatService.mediaLabel(mediaType, mediaName);
            result = label != null ? label : "";
        }
        return result.length() > PREVIEW_MAX ? result.substring(0, PREVIEW_MAX) : result;
    }

    private String groupAvatarUrl(Course c, CourseChatSettings s) {
        if (s != null && s.getAvatarImage() != null && !s.getAvatarImage().isBlank()) {
            return fileStorageService.toPublicUrl(s.getAvatarImage());
        }
        // Kurs muqovasi ishlatilmaydi — rasmni faqat admin/ustoz o'rnatadi;
        // bo'sh bo'lsa klient gradient + ikonka + bayroqcha ko'rsatadi.
        return null;
    }

    // ═══════════════════════════════════════════════════════
    // Guruh sozlamalari
    // ═══════════════════════════════════════════════════════

    /** Admin (ADMIN/HEAD_ADMIN) yoki shu kursning ustozi tahrirlay oladi. */
    public Mono<Boolean> canEdit(Long courseId, Long userId) {
        return chatService.roleOf(userId)
                .flatMap(role -> {
                    if (ChatService.isAdminRole(role)) return Mono.just(true);
                    if (role == UserRole.TEACHER) return chatService.isTeacherOfCourse(courseId, userId);
                    return Mono.just(false);
                })
                .defaultIfEmpty(false);
    }

    public Mono<ChatSettingsDto> getSettings(Long courseId, Long userId) {
        return requireCourse(courseId).flatMap(course -> chatService.isMemberOfCourse(courseId, userId)
                .flatMap(member -> {
                    if (!member) return Mono.error(new ForbiddenException("Siz bu kurs a'zosi emassiz"));
                    return canEdit(courseId, userId).flatMap(edit -> toDto(course, edit));
                }));
    }

    public Mono<ChatSettingsDto> updateImage(Long courseId, Long userId, String kind, FilePart file) {
        return requireEditor(courseId, userId).flatMap(course -> loadSettings(courseId)
                .flatMap(s -> {
                    String old = KIND_AVATAR.equals(kind) ? s.getAvatarImage() : s.getBackgroundImage();
                    return fileStorageService.saveChatImage(courseId, kind, file, old)
                            .flatMap(path -> KIND_AVATAR.equals(kind)
                                    ? settingsRepository.upsertAvatar(courseId, path)
                                    : settingsRepository.upsertBackground(courseId, path));
                })
                .then(Mono.defer(() -> toDto(course, true)))
                .doOnNext(dto -> groupChat.broadcastSettings(courseId, dto.getAvatarUrl(), dto.getBackgroundUrl())));
    }

    public Mono<ChatSettingsDto> deleteImage(Long courseId, Long userId, String kind) {
        return requireEditor(courseId, userId).flatMap(course -> loadSettings(courseId)
                .flatMap(s -> {
                    String old = KIND_AVATAR.equals(kind) ? s.getAvatarImage() : s.getBackgroundImage();
                    Mono<Integer> clear = KIND_AVATAR.equals(kind)
                            ? settingsRepository.clearAvatar(courseId)
                            : settingsRepository.clearBackground(courseId);
                    return clear.then(old == null || old.isBlank()
                            ? Mono.<Void>empty()
                            : fileStorageService.deleteStoredFiles(List.of(old)));
                })
                .then(Mono.defer(() -> toDto(course, true)))
                .doOnNext(dto -> groupChat.broadcastSettings(courseId, dto.getAvatarUrl(), dto.getBackgroundUrl())));
    }

    // ═══════════════════════════════════════════════════════
    // Chat media biriktirmasi (guruh va shaxsiy chat uchun umumiy)
    // ═══════════════════════════════════════════════════════

    /**
     * Kurs a'zosi (o'quvchi, ustoz yoki admin) chat uchun media yuklaydi.
     * Natija: {mediaPath, mediaUrl, mediaType, fileName, size}. Xabar WS orqali mediaPath bilan yuboriladi.
     */
    public Mono<Map<String, Object>> uploadMedia(Long courseId, Long userId, FilePart file) {
        if (userId == null || GuestUtil.isGuest(userId)) {
            return Mono.error(new ForbiddenException("Mehmon rejimida fayl yuborib bo'lmaydi"));
        }
        return requireCourse(courseId).flatMap(course -> chatService.isMemberOfCourse(courseId, userId)
                .flatMap(member -> {
                    if (!member) return Mono.error(new ForbiddenException("Siz bu kurs a'zosi emassiz"));
                    return fileStorageService.saveChatMedia(courseId, file).map(media -> {
                        Map<String, Object> out = new java.util.LinkedHashMap<>();
                        out.put("mediaPath", media.mediaPath());
                        out.put("mediaUrl", fileStorageService.toPublicUrl(media.mediaPath()));
                        out.put("mediaType", media.mediaType());
                        out.put("fileName", media.fileName());
                        out.put("size", media.size());
                        return out;
                    });
                }));
    }

    private Mono<Course> requireCourse(Long courseId) {
        return courseRepository.findById(courseId)
                .switchIfEmpty(Mono.error(new NotFoundException("Kurs topilmadi")));
    }

    private Mono<Course> requireEditor(Long courseId, Long userId) {
        return requireCourse(courseId).flatMap(course -> canEdit(courseId, userId)
                .flatMap(ok -> ok
                        ? Mono.just(course)
                        : Mono.error(new ForbiddenException("Faqat admin yoki kurs ustozi o'zgartira oladi"))));
    }

    private Mono<CourseChatSettings> loadSettings(Long courseId) {
        return settingsRepository.findById(courseId)
                .defaultIfEmpty(CourseChatSettings.builder().courseId(courseId).build());
    }

    private Mono<ChatSettingsDto> toDto(Course course, boolean canEdit) {
        return loadSettings(course.getId()).map(s -> ChatSettingsDto.builder()
                .courseId(course.getId())
                .avatarUrl(groupAvatarUrl(course, s))
                .backgroundUrl(fileStorageService.toPublicUrl(s.getBackgroundImage()))
                .canEdit(canEdit)
                .build());
    }

    // ═══════════════════════════════════════════════════════
    // Guruh a'zolari (chat ichida guruh nomiga bosilganda)
    // ═══════════════════════════════════════════════════════

    /** Tartib: ustozlar, adminlar, so'ng o'quvchilar (ism bo'yicha). Faqat a'zolar ko'ra oladi. */
    public Mono<Map<String, Object>> members(Long courseId, Long userId) {
        return requireCourse(courseId).flatMap(course -> chatService.isMemberOfCourse(courseId, userId)
                .flatMap(member -> {
                    if (!member) return Mono.error(new ForbiddenException("Siz bu kurs a'zosi emassiz"));
                    Mono<List<Map<String, Object>>> teachers = chatService.teacherIdsOfCourse(courseId)
                            .collectList()
                            .flatMapMany(userRepository::findAllById)
                            .map(u -> memberDto(u, "teacher"))
                            .collectList();
                    Mono<List<Map<String, Object>>> admins = Flux.concat(
                                    userRepository.findByRole(UserRole.ADMIN.name()),
                                    userRepository.findByRole(UserRole.HEAD_ADMIN.name()))
                            .map(u -> memberDto(u, "admin"))
                            .collectList();
                    Mono<List<Map<String, Object>>> students = userCourseRepository.findByCourseId(courseId)
                            .map(UserCourse::getUserId)
                            .filter(id -> !GuestUtil.isGuest(id))
                            .distinct()
                            .collectList()
                            .flatMapMany(userRepository::findAllById)
                            .filter(u -> !Boolean.TRUE.equals(u.getIsGuest()))
                            .map(u -> memberDto(u, "student"))
                            .collectList();
                    return Mono.zip(teachers, admins, students).map(t -> {
                        java.util.LinkedHashMap<Long, Map<String, Object>> all = new java.util.LinkedHashMap<>();
                        Comparator<Map<String, Object>> byName = Comparator.comparing(
                                m -> String.valueOf(m.get("name")).toLowerCase(java.util.Locale.ROOT));
                        for (List<Map<String, Object>> part : List.of(t.getT1(), t.getT2(), t.getT3())) {
                            part.stream().sorted(byName)
                                    .forEach(m -> all.putIfAbsent((Long) m.get("id"), m));
                        }
                        Map<String, Object> out = new java.util.LinkedHashMap<>();
                        out.put("courseId", courseId);
                        out.put("count", all.size());
                        out.put("members", new ArrayList<>(all.values()));
                        return out;
                    });
                }));
    }

    private Map<String, Object> memberDto(uz.sevenEdu.teacherBot.user.entity.BaseUser u, String role) {
        String first = u.getFirstName() == null ? "" : u.getFirstName().trim();
        String last = u.getLastName() == null ? "" : u.getLastName().trim();
        String name = (first + " " + last).trim();
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("id", u.getId());
        m.put("name", name.isEmpty() ? "Foydalanuvchi" : name);
        m.put("role", role);
        m.put("avatarUrl", u.getAvatarUrl() == null || u.getAvatarUrl().isBlank()
                ? null : fileStorageService.toPublicUrl(u.getAvatarUrl()));
        return m;
    }
}
