package uz.sevenEdu.teacherBot.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Admin panel: foydalanuvchi akkauntidagi kitob ({@code user_books} yozuvi + kitob ma'lumoti). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserBookAdminDto {
    private Long bookId;
    private String title;
    private String author;
    /** 'digital' yoki 'print' */
    private String category;
    private Boolean isFree;
    /** Narx (so'm) yoki null. */
    private Integer price;
    /** Qanday olingan: admin, gift (kurs sovg'asi), free, click, payme ... */
    private String paymentMethod;
    /** Kitob o'quvchining "Kutubxonam" ro'yxatida turibdimi. */
    private Boolean isActive;
    private LocalDateTime purchasedAt;
}
