package uz.sevenEdu.teacherBot.payment.common;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.payment.order.entity.PaymentOrder;
import uz.sevenEdu.teacherBot.payment.order.repository.PaymentOrderRepository;

/**
 * Masterklass obunasi to'lovlari — Book/CoursePaymentAmountService'ning obuna uchun jufti.
 *
 * <p>Obunani qayta-qayta sotib olish mumkin, shuning uchun har xarid alohida buyurtma
 * (orders, product_type = MASTERCLASS_SUBSCRIPTION, status PENDING → PAID) bo'ladi va
 * merchantTransId = "mksub_{userId}_{orderId}". Checkout havolasi yaratilganda buyurtma
 * o'sha paytdagi narx bilan yoziladi; webhook summasi aynan shu buyurtma summasi bilan
 * solishtiriladi (narx keyin o'zgarsa ham ochiq havola buzilmaydi).
 *
 * Birliklar:
 *  - expectedAmountSum   — SO'M  (Click, Uzum Nasiya, Alif Nasiya)
 *  - expectedAmountTiyin — TIYIN (Payme, Paynet)
 */
@Service
@RequiredArgsConstructor
public class MasterclassSubscriptionPaymentService {

    /** merchantTransId prefiksi (ichida "_" bo'lmasligi shart — format "type_userId_id"). */
    public static final String PREFIX = "mksub";
    /** checkout_tokens.product_type qiymati (product_id = orders.id). */
    public static final String TOKEN_TYPE = PREFIX;
    /** orders.product_type qiymati. */
    public static final String ORDER_TYPE = "MASTERCLASS_SUBSCRIPTION";
    /** Tashqi API'dagi mahsulot turi (checkout-links so'rovi, landing checkout ma'lumoti). */
    public static final String API_TYPE = "masterclass_subscription";

    private final PaymentOrderRepository paymentOrderRepository;

    public static boolean isSubscription(String merchantTransId) {
        return merchantTransId != null && merchantTransId.startsWith(PREFIX + "_");
    }

    public static String merchantTransId(Long userId, Long orderId) {
        return PREFIX + "_" + userId + "_" + orderId;
    }

    /** "mksub_{userId}_{orderId}" → {userId, orderId}; noto'g'ri bo'lsa null. */
    public static long[] parse(String merchantTransId) {
        if (!isSubscription(merchantTransId)) return null;
        String[] parts = merchantTransId.split("_");
        if (parts.length != 3) return null;
        try {
            long userId = Long.parseLong(parts[1]);
            long orderId = Long.parseLong(parts[2]);
            return userId > 0 && orderId > 0 ? new long[]{userId, orderId} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * merchantTransId'ga mos (egasi va turi to'g'ri, bekor qilinmagan) obuna buyurtmasi.
     * Topilmasa bo'sh Mono.
     */
    public Mono<PaymentOrder> findOrder(String merchantTransId) {
        long[] ids = parse(merchantTransId);
        if (ids == null) return Mono.empty();
        return paymentOrderRepository.findById(ids[1])
                .filter(o -> ORDER_TYPE.equals(o.getProductType())
                        && o.getUserId() != null && o.getUserId() == ids[0]
                        && !"CANCELLED".equals(o.getStatus())
                        && o.getAmount() != null);
    }

    /** Kutilgan summa SO'MDA (buyurtmadagi summa). */
    public Mono<Long> expectedAmountSum(String merchantTransId) {
        return findOrder(merchantTransId).map(o -> o.getAmount().longValue());
    }

    /** Kutilgan summa TIYINDA (so'm × 100). */
    public Mono<Long> expectedAmountTiyin(String merchantTransId) {
        return expectedAmountSum(merchantTransId).map(sum -> sum * 100L);
    }

    /** Payme -31051 uchun: buyurtma allaqachon to'langanmi. */
    public Mono<Boolean> isAlreadyPaid(String merchantTransId) {
        return findOrder(merchantTransId).map(o -> "PAID".equals(o.getStatus())).defaultIfEmpty(false);
    }
}
