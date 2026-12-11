package uz.sevenEdu.teacherBot.masterclass.dto;

import lombok.Data;

/** Admin: foydalanuvchiga masterklass obunasi berish/uzaytirish (days null — standart muddat). */
@Data
public class SubscriptionGrantRequest {
    private Long userId;
    private Integer days;
}
