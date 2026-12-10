package uz.sevenEdu.teacherBot.payment.payme.repository;

import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.payment.payme.entity.PaymeTransaction;
import uz.sevenEdu.teacherBot.payment.payme.enums.PaymeTransactionStatus;

@Repository
public interface PaymeTransactionRepository extends ReactiveCrudRepository<PaymeTransaction, Long> {
    Mono<PaymeTransaction> findByPaymeId(String paymeId);
    /** Bitta buyurtma (order_id) bo'yicha berilgan holatdagi tranzaksiyalar. */
    Flux<PaymeTransaction> findByMerchantTransIdAndStatus(String merchantTransId, PaymeTransactionStatus status);
    Flux<PaymeTransaction> findByCreateTimeBetweenOrderByCreateTimeAsc(Long from, Long to);
}
