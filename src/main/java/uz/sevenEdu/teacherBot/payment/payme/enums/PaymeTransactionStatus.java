package uz.sevenEdu.teacherBot.payment.payme.enums;

public enum PaymeTransactionStatus {
    CREATED,                 // Yaratildi (Payme state 1)
    PERFORMING,              // Eski yozuvlar uchun qoldirilgan (state 1)
    PERFORMED,               // Muvaffaqiyatli yakunlandi (state 2)
    CANCELLED,               // To'lovdan OLDIN bekor qilindi (state -1)
    CANCELLED_AFTER_PERFORM  // To'lovdan KEYIN bekor qilindi — pul qaytarildi (state -2)
}
