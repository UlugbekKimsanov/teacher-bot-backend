package uz.sevenEdu.teacherBot.books.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.books.repository.BooksRepository;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.course.repository.CourseRepository;
import uz.sevenEdu.teacherBot.payment.click.config.ClickProperties;
import uz.sevenEdu.teacherBot.payment.payme.config.PaymeProperties;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Har bir to'lov tizimi uchun checkout URL yaratadi.
 * merchantTransId formati:
 *  - kitob: "book_{userId}_{bookId}"
 *  - kurs:  "course_{userId}_{courseId}"
 */
@Service
@RequiredArgsConstructor
public class CheckoutService {

    private final BooksRepository booksRepository;
    private final CourseRepository courseRepository;
    private final ClickProperties clickProperties;
    private final PaymeProperties paymeProperties;

    public Mono<Map<String, String>> createCheckoutUrl(Long userId, Long bookId, String paymentMethod) {
        return createCheckoutUrl(userId, bookId, paymentMethod, null);
    }

    /**
     * returnBaseUrl — to'lovdan keyin qaytiladigan sahifa (null bo'lsa oddiy sayt).
     * FAQAT server tomonidan tanlangan (oq ro'yxat) qiymat beriladi, foydalanuvchi URL'i emas.
     */
    public Mono<Map<String, String>> createCheckoutUrl(Long userId, Long bookId, String paymentMethod,
                                                      String returnBaseUrl) {
        String merchantTransId = "book_" + userId + "_" + bookId;

        return booksRepository.findById(bookId)
                .switchIfEmpty(Mono.error(new RuntimeException("Kitob topilmadi")))
                // Sotuvdan olingan kitobga yangi to'lov boshlanmaydi (admin: saytda sotuv holati)
                .filter(book -> !Boolean.FALSE.equals(book.getOnSale()))
                .switchIfEmpty(Mono.error(new uz.sevenEdu.teacherBot.common.exception.BadRequestException(
                        "Bu kitob hozirda sotuvda emas")))
                .map(book -> {
                    int priceSum = book.getPrice() != null ? book.getPrice() : 0;
                    // Bosma kitob + pullik yetkazib berish — umumiy to'lov summasiga qo'shamiz
                    if ("print".equalsIgnoreCase(book.getCategory())
                            && "PAID".equalsIgnoreCase(book.getDeliveryType())
                            && book.getDeliveryPrice() != null) {
                        priceSum += book.getDeliveryPrice();
                    }
                    return buildResult(merchantTransId, paymentMethod, priceSum, returnBaseUrl);
                });
    }

    /**
     * Premium KURS uchun checkout URL — kitob naqshi bilan bir xil,
     * summa = kurs narxi (so'mda), Payme/Paynet'da ×100 tiyin.
     * DIQQAT: summa CoursePaymentAmountService dagi hisob bilan AYNAN bir xil.
     */
    public Mono<Map<String, String>> createCourseCheckoutUrl(Long userId, Long courseId, String paymentMethod) {
        return createCourseCheckoutUrl(userId, courseId, paymentMethod, null);
    }

    /** returnBaseUrl — createCheckoutUrl dagi kabi (null — oddiy sayt). */
    public Mono<Map<String, String>> createCourseCheckoutUrl(Long userId, Long courseId, String paymentMethod,
                                                            String returnBaseUrl) {
        String merchantTransId = "course_" + userId + "_" + courseId;

        return courseRepository.findById(courseId)
                .switchIfEmpty(Mono.error(new NotFoundException("Kurs topilmadi")))
                .map(course -> {
                    int priceSum = course.getPrice() != null ? course.getPrice() : 0;
                    return buildResult(merchantTransId, paymentMethod, priceSum, returnBaseUrl);
                });
    }

    /**
     * Masterklass obunasi uchun checkout URL — kurs naqshi bilan bir xil.
     * merchantTransId = "mksub_{userId}_{orderId}", summa = buyurtmada saqlangan summa (so'm).
     * DIQQAT: summa MasterclassSubscriptionPaymentService dagi hisob bilan AYNAN bir xil.
     */
    public Map<String, String> createMasterclassSubscriptionCheckoutUrl(Long userId, Long orderId, long amountSum,
                                                                       String paymentMethod, String returnBaseUrl) {
        String merchantTransId = uz.sevenEdu.teacherBot.payment.common.MasterclassSubscriptionPaymentService
                .merchantTransId(userId, orderId);
        return buildResult(merchantTransId, paymentMethod, Math.toIntExact(amountSum), returnBaseUrl);
    }

    /** Usulga mos provayder URL'ini qurib, natija xaritasini qaytaradi. */
    private Map<String, String> buildResult(String merchantTransId, String paymentMethod, int priceSum,
                                            String returnBaseUrl) {
        long priceTiyin = priceSum * 100L;

        String checkoutUrl = switch (paymentMethod.toLowerCase()) {
            case "click" -> buildClickUrl(merchantTransId, priceSum, returnBaseUrl);
            case "payme" -> buildPaymeUrl(merchantTransId, priceTiyin, returnBaseUrl);
            case "paynet" -> buildPaynetUrl(merchantTransId, priceSum);
            case "uzum nasiya", "uzumnasiya" -> buildUzumNasiyaUrl(merchantTransId, priceSum);
            case "alif nasiya", "alifnasiya" -> buildAlifNasiyaUrl(merchantTransId, priceSum);
            default -> throw new RuntimeException("Noto'g'ri to'lov usuli: " + paymentMethod);
        };

        Map<String, String> result = new HashMap<>();
        result.put("checkoutUrl", checkoutUrl);
        result.put("merchantTransId", merchantTransId);
        return result;
    }

    /**
     * Click checkout URL
     * https://my.click.uz/services/pay?service_id=X&merchant_id=X&amount=X&transaction_param=X
     */
    private String buildClickUrl(String merchantTransId, int amountSum, String returnBaseUrl) {
        return "https://my.click.uz/services/pay"
                + "?service_id=" + clickProperties.getServiceId()
                + "&merchant_id=" + clickProperties.getMerchantId()
                + "&amount=" + amountSum
                + "&transaction_param=" + encode(merchantTransId)
                + "&return_url=" + encode(returnUrl(merchantTransId, returnBaseUrl));
    }

    /**
     * To'lov yakunida foydalanuvchi qaytariladigan sahifa. ?paid=type_id bilan
     * landing "To'lov qabul qilindi" oynasini va (telefonda) mobil ilovaga
     * qaytaruvchi deep-link tugmasini ko'rsatadi.
     */
    private String returnUrl(String merchantTransId, String returnBaseUrl) {
        String[] parts = merchantTransId.split("_");
        if (returnBaseUrl == null || returnBaseUrl.isBlank()) {
            if (parts.length != 3) return "https://oazisedu.uz";
            return "https://oazisedu.uz/?paid=" + parts[0] + "_" + parts[2];
        }
        // Telegram Mini App: https://oazisedu.uz/tg/?paid=course_5
        if (parts.length != 3) return returnBaseUrl;
        return returnBaseUrl + (returnBaseUrl.contains("?") ? "&" : "?")
                + "paid=" + parts[0] + "_" + parts[2];
    }

    /**
     * Payme checkout URL
     * https://checkout.paycom.uz/{base64_params}
     * params: m={merchantId};ac.order_id={merchantTransId};a={amount_tiyin}
     */
    private String buildPaymeUrl(String merchantTransId, long amountTiyin, String returnBaseUrl) {
        // c — to'lovdan keyin qaytariladigan sahifa (Payme checkout parametri)
        String params = "m=" + paymeProperties.getMerchantId()
                + ";ac.order_id=" + merchantTransId
                + ";a=" + amountTiyin
                + ";c=" + returnUrl(merchantTransId, returnBaseUrl);
        String encoded = Base64.getEncoder().encodeToString(params.getBytes(StandardCharsets.UTF_8));
        String base = paymeProperties.getCheckoutUrl();
        if (base == null || base.isBlank()) base = "https://checkout.paycom.uz";
        return (base.endsWith("/") ? base : base + "/") + encoded;
    }

    /**
     * Paynet checkout URL
     * https://paynet.uz/checkout?merchant_trans_id=X&amount=X
     */
    private String buildPaynetUrl(String merchantTransId, int amountSum) {
        return "https://paynet.uz/checkout"
                + "?merchant_trans_id=" + encode(merchantTransId)
                + "&amount=" + amountSum;
    }

    /**
     * Uzum Nasiya checkout URL
     * https://nasiya.uzum.uz/checkout?order_id=X&amount=X
     */
    private String buildUzumNasiyaUrl(String merchantTransId, int amountSum) {
        return "https://nasiya.uzum.uz/checkout"
                + "?order_id=" + encode(merchantTransId)
                + "&amount=" + amountSum;
    }

    /**
     * Alif Nasiya checkout URL (bePaid gateway)
     * https://alifnasiya.uz/checkout?order_id=X&amount=X
     */
    private String buildAlifNasiyaUrl(String merchantTransId, int amountSum) {
        return "https://alifnasiya.uz/checkout"
                + "?order_id=" + encode(merchantTransId)
                + "&amount=" + amountSum;
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
