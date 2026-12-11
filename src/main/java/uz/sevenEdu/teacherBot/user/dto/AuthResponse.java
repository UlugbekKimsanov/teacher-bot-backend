package uz.sevenEdu.teacherBot.user.dto;

import lombok.Builder;
import lombok.Data;
import uz.sevenEdu.teacherBot.user.enums.UserRole;

@Data
@Builder
public class AuthResponse {
    private Long id;
    private String firstName;
    private String lastName;
    private String email;
    private String phone;
    private UserRole role;
    private String token;
    private Boolean isGuest;
    /** Bosh admin (admin panelda boshqa adminlarni boshqarish huquqi). */
    private Boolean isDefault;
    /** Profil rasmi public URL'i ("/files/avatars/...") yoki null. */
    private String avatarUrl;

    /** DB'dagi nisbiy yo'l ("avatars/x.jpg") → public URL ("/files/avatars/x.jpg"). */
    public static String publicAvatar(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String p = raw.trim().replace("\\", "/");
        if (p.startsWith("http://") || p.startsWith("https://") || p.startsWith("/files/")) return p;
        while (p.startsWith("/")) p = p.substring(1);
        return "/files/" + p;
    }
}
