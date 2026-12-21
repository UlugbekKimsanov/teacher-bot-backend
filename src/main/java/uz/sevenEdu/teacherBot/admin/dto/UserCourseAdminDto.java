package uz.sevenEdu.teacherBot.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Admin panel: foydalanuvchi akkauntidagi kurs ({@code user_courses} yozuvi + kurs ma'lumoti). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserCourseAdminDto {
    private Long courseId;
    private String name;
    private Long languageId;
    /** Premium kurs (bo'sh qiymat premium hisoblanadi — LessonAccessService bilan bir xil). */
    private Boolean isPremium;
    /** Narx (so'm) yoki null. */
    private Integer price;
    /** Kurs akkauntga qo'shilgan vaqt (to'lov, admin yoki bepul kursga yozilish). */
    private LocalDateTime enrolledAt;
}
