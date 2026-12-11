package uz.sevenEdu.teacherBot.payment.common;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.books.service.BooksService;
import uz.sevenEdu.teacherBot.course.entity.UserCourse;
import uz.sevenEdu.teacherBot.course.repository.CourseRepository;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.payment.order.entity.PaymentOrder;
import uz.sevenEdu.teacherBot.payment.order.repository.PaymentOrderRepository;
import uz.sevenEdu.teacherBot.payment.checkout.repository.CheckoutTokenRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * To'lov MUVAFFAQIYATLI yakunlanganda bajariladigan umumiy oqim —
 * barcha provider webhook'lari (Payme, Paynet, Click, Uzum, Alif) shu
 * servisni chaqiradi:
 *  - "book_{userId}_{bookId}"     → kitobni faollashtirish (BooksService.purchaseBook)
 *  - "course_{userId}_{courseId}" → kursga avtomatik yozish (UserCourse to'g'ridan-to'g'ri,
 *    CourseServiceImpl.enrollCourse chaqirilmaydi — u premium gate bilan 403 qaytaradi)
 *    va daromad hisobi uchun orders jadvaliga PAID yozuv qo'shish
 * Ikkala holatda ham tegishli checkout_tokens.used_at belgilanadi
 * (web checkout havolasi qayta ishlatilmasligi uchun).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentFulfillmentService {

    private final BooksService booksService;
    private final UserCourseRepository userCourseRepository;
    private final CheckoutTokenRepository checkoutTokenRepository;
    private final CourseRepository courseRepository;
    private final PaymentOrderRepository paymentOrderRepository;
    private final uz.sevenEdu.teacherBot.course.repository.CourseGiftBookRepository courseGiftBookRepository;
    private final uz.sevenEdu.teacherBot.books.repository.UserBookRepository userBookRepository;
    private final uz.sevenEdu.teacherBot.books.repository.SaleRecordRepository saleRecordRepository;
    private final uz.sevenEdu.teacherBot.masterclass.service.MasterclassSubscriptionService masterclassSubscriptionService;

    /**
     * merchantTransId prefiksiga qarab mos oqimni bajaradi.
     * Format noto'g'ri bo'lsa hech narsa qilmaydi (webhook javobini buzmaslik uchun).
     */
    public Mono<Void> onPaymentSuccess(String merchantTransId, String paymentMethod) {
        if (merchantTransId == null) return Mono.empty();
        String[] parts = merchantTransId.split("_");
        if (parts.length != 3) return Mono.empty();

        Long userId;
        Long productId;
        try {
            userId = Long.parseLong(parts[1]);
            productId = Long.parseLong(parts[2]);
        } catch (NumberFormatException e) {
            return Mono.empty();
        }

        if ("book".equals(parts[0])) {
            Long bookId = productId;
            return booksService.purchaseBook(userId, bookId, paymentMethod, merchantTransId)
                    .then(consumeTokens(userId, "book", bookId));
        }
        if ("course".equals(parts[0])) {
            Long courseId = productId;
            return enrollPaidCourse(userId, courseId)
                    // Faqat YANGI yozilishda: webhook qayta kelsa daromad ikki marta hisoblanmaydi
                    .flatMap(newlyEnrolled -> newlyEnrolled
                            ? recordCourseOrder(userId, courseId, paymentMethod)
                            : Mono.<Void>empty())
                    .then(grantGiftBooks(userId, courseId))
                    .then(consumeTokens(userId, "course", courseId));
        }
        if (MasterclassSubscriptionPaymentService.PREFIX.equals(parts[0])) {
            return fulfilMasterclassSubscription(userId, productId, paymentMethod);
        }
        return Mono.empty();
    }

    /**
     * "mksub_{userId}_{orderId}" → masterklass obunasini qo'shish/uzaytirish (order_ref = orderId,
     * takroriy webhook'da yangi yozuv yaratilmaydi), buyurtmani PAID qilish va tokenni yopish.
     */
    private Mono<Void> fulfilMasterclassSubscription(Long userId, Long orderId, String paymentMethod) {
        return paymentOrderRepository.findById(orderId)
                .filter(o -> MasterclassSubscriptionPaymentService.ORDER_TYPE.equals(o.getProductType())
                        && userId.equals(o.getUserId())
                        && !"CANCELLED".equals(o.getStatus()))
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("Masterklass obunasi buyurtmasi topilmadi: userId={}, orderId={}", userId, orderId);
                    return Mono.empty();
                }))
                .flatMap(o -> masterclassSubscriptionService.grantForOrder(userId, orderId)
                        .then(paymentOrderRepository.markSubscriptionOrderPaid(orderId, paymentMethod))
                        .then(consumeTokens(userId, MasterclassSubscriptionPaymentService.TOKEN_TYPE, orderId)));
    }

    /**
     * To'lov QAYTARILGANDA (refund) berilgan kirishni yopadi — onPaymentSuccess'ning teskarisi:
     *  - "book_{userId}_{bookId}"     → kitob nofaol qilinadi (o'qish joyi saqlanadi), sotuv yozuvi o'chiriladi
     *  - "course_{userId}_{courseId}" → kursga yozilish o'chiriladi, orders yozuvi CANCELLED bo'ladi
     * Kurs bilan birga berilgan sovg'a kitoblar qaytarib olinmaydi.
     * Takror chaqirilsa zarar qilmaydi. Xato bo'lsa xatoni uzatadi — chaqiruvchi provayderga
     * "bekor qilib bo'lmadi" deb javob beradi va pul qaytarilmaydi.
     */
    public Mono<Void> onPaymentRefund(String merchantTransId, String paymentMethod) {
        if (merchantTransId == null) return Mono.empty();
        String[] parts = merchantTransId.split("_");
        if (parts.length != 3) return Mono.empty();

        Long userId;
        Long productId;
        try {
            userId = Long.parseLong(parts[1]);
            productId = Long.parseLong(parts[2]);
        } catch (NumberFormatException e) {
            return Mono.empty();
        }

        if ("book".equals(parts[0])) {
            return userBookRepository.setActive(userId, productId, false)
                    .then(saleRecordRepository.deleteLatestByTransaction(merchantTransId, paymentMethod));
        }
        if ("course".equals(parts[0])) {
            return userCourseRepository.findByUserIdAndCourseId(userId, productId)
                    .flatMap(userCourseRepository::delete)
                    .then(paymentOrderRepository.cancelLatestPaidCourseOrder(userId, productId, paymentMethod));
        }
        if (MasterclassSubscriptionPaymentService.PREFIX.equals(parts[0])) {
            // Obuna shu zahoti to'xtatiladi (expires_at = now), buyurtma daromaddan chiqadi
            return masterclassSubscriptionService.revokeForOrder(productId)
                    .then(paymentOrderRepository.cancelSubscriptionOrder(productId))
                    .then();
        }
        return Mono.empty();
    }

    /**
     * To'langan kursga yozish — duplikat oldini oladi (mavjud bo'lsa qayta yaratmaydi).
     * Natija: true — foydalanuvchi hozir yozildi, false — avvaldan yozilgan edi.
     */
    private Mono<Boolean> enrollPaidCourse(Long userId, Long courseId) {
        return userCourseRepository.existsByUserIdAndCourseId(userId, courseId)
                .flatMap(exists -> exists
                        ? Mono.just(false)
                        : userCourseRepository.save(UserCourse.builder()
                                .userId(userId)
                                .courseId(courseId)
                                .progress(BigDecimal.ZERO)
                                .createdAt(LocalDateTime.now())
                                .build())
                            .thenReturn(true));
    }

    /**
     * Kursga biriktirilgan sovg'a kitoblarni o'quvchining kutubxonasiga qo'shadi.
     * Idempotent (webhook qayta kelsa takror qo'shilmaydi); xato bo'lsa to'lov oqimini buzmaydi.
     */
    private Mono<Void> grantGiftBooks(Long userId, Long courseId) {
        return courseGiftBookRepository.grantCourseGiftsToUser(userId, courseId)
                .doOnError(e -> log.error("Sovg'a kitoblarni berib bo'lmadi: userId={}, courseId={}",
                        userId, courseId, e))
                .onErrorResume(e -> Mono.empty())
                .then();
    }

    /**
     * Kurs to'lovini admin daromadi uchun qayd etadi (orders, status=PAID, summa — kurs narxi;
     * provider servislari webhook summasini aynan shu narx bilan solishtirib bo'lgan).
     * Xato bo'lsa to'lov oqimini buzmaydi — foydalanuvchi kursga allaqachon yozilgan.
     */
    private Mono<Void> recordCourseOrder(Long userId, Long courseId, String paymentMethod) {
        return courseRepository.findById(courseId)
                .flatMap(course -> paymentOrderRepository.save(PaymentOrder.builder()
                        .userId(userId)
                        .productId(courseId)
                        .productType("COURSE")
                        .amount(BigDecimal.valueOf(course.getPrice() != null ? course.getPrice() : 0L))
                        .status("PAID")
                        .paymentMethod(paymentMethod)
                        .createdAt(LocalDateTime.now())
                        .build()))
                .doOnError(e -> log.error("Kurs to'lovini orders jadvaliga yozib bo'lmadi: userId={}, courseId={}",
                        userId, courseId, e))
                .onErrorResume(e -> Mono.empty())
                .then();
    }

    /**
     * User+mahsulot bo'yicha faol checkout tokenlarni ishlatilgan deb belgilaydi.
     * Xato bo'lsa to'lov oqimini buzmaydi (token belgilash — ikkilamchi amal).
     */
    private Mono<Void> consumeTokens(Long userId, String productType, Long productId) {
        return checkoutTokenRepository.markUsedByUserAndProduct(userId, productType, productId)
                .doOnError(e -> log.warn("checkout_tokens.used_at belgilashda xato: {}", e.getMessage()))
                .onErrorResume(e -> Mono.empty())
                .then();
    }
}
