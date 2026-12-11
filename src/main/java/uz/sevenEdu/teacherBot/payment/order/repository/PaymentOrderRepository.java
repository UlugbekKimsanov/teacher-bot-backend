package uz.sevenEdu.teacherBot.payment.order.repository;

import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.payment.order.entity.PaymentOrder;

import java.math.BigDecimal;

public interface PaymentOrderRepository extends ReactiveCrudRepository<PaymentOrder, Long> {

    /** To'langan kurs/kitob buyurtmalari summasi (so'm) */
    @Query("SELECT COALESCE(SUM(amount), 0) FROM orders WHERE status = 'PAID'")
    Mono<BigDecimal> totalPaidAmount();

    /** Pul qaytarilganda: shu kurs uchun eng oxirgi to'langan buyurtma CANCELLED bo'ladi (daromaddan chiqadi). */
    @Modifying
    @Query("""
            UPDATE orders SET status = 'CANCELLED'
            WHERE id = (SELECT id FROM orders
                        WHERE user_id = :userId AND product_id = :courseId
                          AND product_type = 'COURSE' AND status = 'PAID'
                          AND payment_method = :paymentMethod
                        ORDER BY created_at DESC LIMIT 1)
            """)
    Mono<Void> cancelLatestPaidCourseOrder(Long userId, Long courseId, String paymentMethod);

    /** To'langan buyurtmalar — yangidan eskiga */
    @Query("SELECT * FROM orders WHERE status = 'PAID' ORDER BY created_at DESC")
    Flux<PaymentOrder> findPaidOrders();

    /** Masterklass obunasi buyurtmasi to'landi (faqat PENDING'dan — takroriy webhook zarar qilmaydi). */
    @Modifying
    @Query("""
            UPDATE orders SET status = 'PAID', payment_method = :paymentMethod
            WHERE id = :orderId AND product_type = 'MASTERCLASS_SUBSCRIPTION' AND status = 'PENDING'
            """)
    Mono<Integer> markSubscriptionOrderPaid(Long orderId, String paymentMethod);

    /** Masterklass obunasi puli qaytarildi — buyurtma daromaddan chiqadi. */
    @Modifying
    @Query("""
            UPDATE orders SET status = 'CANCELLED'
            WHERE id = :orderId AND product_type = 'MASTERCLASS_SUBSCRIPTION'
            """)
    Mono<Integer> cancelSubscriptionOrder(Long orderId);
}
