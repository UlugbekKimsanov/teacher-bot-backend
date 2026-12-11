package uz.sevenEdu.teacherBot.payment.payme.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.books.repository.UserBookRepository;
import uz.sevenEdu.teacherBot.course.repository.UserCourseRepository;
import uz.sevenEdu.teacherBot.payment.common.BookPaymentAmountService;
import uz.sevenEdu.teacherBot.payment.common.CoursePaymentAmountService;
import uz.sevenEdu.teacherBot.payment.common.PaymentFulfillmentService;
import uz.sevenEdu.teacherBot.payment.payme.config.PaymeProperties;
import uz.sevenEdu.teacherBot.payment.payme.dto.PaymeRequest;
import uz.sevenEdu.teacherBot.payment.payme.dto.PaymeResponse;
import uz.sevenEdu.teacherBot.payment.payme.entity.PaymeTransaction;
import uz.sevenEdu.teacherBot.payment.payme.enums.PaymeTransactionStatus;
import uz.sevenEdu.teacherBot.payment.payme.repository.PaymeTransactionRepository;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Payme (Paycom) Merchant API — JSON-RPC 2.0.
 * https://developer.help.paycom.uz/protokol-merchant-api/
 *
 * account.order_id formati: "book_{userId}_{bookId}" yoki "course_{userId}_{courseId}".
 * amount: tiyin (1 so'm = 100 tiyin).
 *
 * Tranzaksiya holatlari (Payme state):
 *    1 — yaratildi, to'lov kutilmoqda (CREATED)
 *    2 — to'landi (PERFORMED)
 *   -1 — to'lovdan oldin bekor qilindi (CANCELLED)
 *   -2 — to'lovdan keyin bekor qilindi, pul qaytarildi (CANCELLED_AFTER_PERFORM)
 *
 * Har bir xato HTTP 200 bilan, {code, message{ru,uz,en}, data} ko'rinishida qaytadi.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymeService {

    private final PaymeTransactionRepository paymeTransactionRepository;
    private final PaymeProperties paymeProperties;
    private final BookPaymentAmountService bookPaymentAmountService;
    private final CoursePaymentAmountService coursePaymentAmountService;
    private final PaymentFulfillmentService paymentFulfillmentService;
    private final uz.sevenEdu.teacherBot.payment.common.MasterclassSubscriptionPaymentService subscriptionPaymentService;
    private final UserRepository userRepository;
    private final UserCourseRepository userCourseRepository;
    private final UserBookRepository userBookRepository;

    // ── Payme xato kodlari ──────────────────────────────────────────
    public static final int ERR_PARSE                   = -32700;
    public static final int ERR_INVALID_REQUEST         = -32600;
    public static final int ERR_METHOD_NOT_FOUND        = -32601;
    public static final int ERR_INSUFFICIENT_PRIVILEGE  = -32504;
    private static final int ERR_INVALID_AMOUNT         = -31001;
    private static final int ERR_TRANSACTION_NOT_FOUND  = -31003;
    private static final int ERR_COULD_NOT_CANCEL       = -31007;
    private static final int ERR_COULD_NOT_PERFORM      = -31008;
    /** -31050..-31099 — account (buyurtma) xatolari. */
    private static final int ERR_ORDER_NOT_FOUND        = -31050;
    private static final int ERR_ORDER_ALREADY_PAID     = -31051;
    /** Buyurtma boshqa tranzaksiya bilan band (Payme sandbox account diapazonini talab qiladi). */
    private static final int ERR_ORDER_BUSY             = -31052;

    /** account xatolarida "data" — xato bo'lgan account maydoni nomi. */
    private static final String ACCOUNT_FIELD = "order_id";

    /** To'lanmagan tranzaksiya yaratilganidan 12 soat o'tgach bekor bo'ladi. */
    private static final long TIMEOUT_MS = 43_200_000L;
    /** Payme "reason" kodi: vaqt tugashi sababli bekor qilish. */
    private static final int REASON_TIMEOUT = 4;

    // ── Xabarlar (ru / uz / en) ─────────────────────────────────────
    private static Map<String, String> msg(String ru, String uz, String en) {
        return Map.of("ru", ru, "uz", uz, "en", en);
    }

    public static final Map<String, String> MSG_PARSE = msg(
            "Ошибка парсинга JSON", "JSON'ni o'qib bo'lmadi", "JSON parse error");
    public static final Map<String, String> MSG_INVALID_REQUEST = msg(
            "Отсутствуют обязательные поля или неверный тип полей",
            "Majburiy maydonlar yo'q yoki turi noto'g'ri",
            "Required fields are missing or have a wrong type");
    private static final Map<String, String> MSG_METHOD_NOT_FOUND = msg(
            "Метод не найден", "Metod topilmadi", "Method not found");
    private static final Map<String, String> MSG_UNAUTHORIZED = msg(
            "Недостаточно привилегий для выполнения метода",
            "Metodni bajarish uchun ruxsat yetarli emas",
            "Insufficient privileges to perform the method");
    private static final Map<String, String> MSG_INVALID_AMOUNT = msg(
            "Неверная сумма", "Summa noto'g'ri", "Invalid amount");
    private static final Map<String, String> MSG_ORDER_NOT_FOUND = msg(
            "Заказ не найден", "Buyurtma topilmadi", "Order not found");
    private static final Map<String, String> MSG_ORDER_ALREADY_PAID = msg(
            "Заказ уже оплачен", "Buyurtma allaqachon to'langan", "Order is already paid");
    private static final Map<String, String> MSG_ORDER_BUSY = msg(
            "Заказ ожидает оплаты по другой транзакции",
            "Buyurtma boshqa tranzaksiya bo'yicha to'lovni kutmoqda",
            "Order is awaiting payment by another transaction");
    private static final Map<String, String> MSG_TX_NOT_FOUND = msg(
            "Транзакция не найдена", "Tranzaksiya topilmadi", "Transaction not found");
    private static final Map<String, String> MSG_COULD_NOT_PERFORM = msg(
            "Невозможно выполнить операцию", "Amalni bajarib bo'lmaydi", "Unable to perform the operation");
    private static final Map<String, String> MSG_COULD_NOT_CANCEL = msg(
            "Невозможно отменить транзакцию", "Tranzaksiyani bekor qilib bo'lmaydi",
            "Unable to cancel the transaction");

    // ── Kirish nuqtasi ──────────────────────────────────────────────

    public Mono<PaymeResponse> handle(PaymeRequest request, String authHeader) {
        Object id = request.getId();
        if (!isAuthorized(authHeader)) {
            return Mono.just(PaymeResponse.error(id, ERR_INSUFFICIENT_PRIVILEGE, MSG_UNAUTHORIZED));
        }
        if (request.getMethod() == null || request.getParams() == null) {
            return Mono.just(PaymeResponse.error(id, ERR_INVALID_REQUEST, MSG_INVALID_REQUEST));
        }

        Mono<PaymeResponse> result = switch (request.getMethod()) {
            case "CheckPerformTransaction"  -> checkPerformTransaction(request);
            case "CreateTransaction"        -> createTransaction(request);
            case "PerformTransaction"       -> performTransaction(request);
            case "CancelTransaction"        -> cancelTransaction(request);
            case "CheckTransaction"         -> checkTransaction(request);
            case "GetStatement"             -> getStatement(request);
            default -> Mono.just(PaymeResponse.error(
                    id, ERR_METHOD_NOT_FOUND, MSG_METHOD_NOT_FOUND, request.getMethod()));
        };
        // Kutilmagan ichki xato ham HTTP 200 + Payme xatosi bo'lib qaytadi (Payme qayta urinadi)
        return result.onErrorResume(e -> {
            log.error("Payme {} bajarilmadi", request.getMethod(), e);
            return Mono.just(PaymeResponse.error(id, ERR_COULD_NOT_PERFORM, MSG_COULD_NOT_PERFORM));
        });
    }

    // ── CheckPerformTransaction ─────────────────────────────────────
    private Mono<PaymeResponse> checkPerformTransaction(PaymeRequest req) {
        return validateOrder(req)
                .switchIfEmpty(Mono.fromSupplier(() -> {
                    Map<String, Object> result = new HashMap<>();
                    result.put("allow", true);
                    return PaymeResponse.ok(req.getId(), result);
                }));
    }

    // ── CreateTransaction ───────────────────────────────────────────
    private Mono<PaymeResponse> createTransaction(PaymeRequest req) {
        String paymeId = req.getPaymeTransId();
        Long time = req.getCreateTime();
        if (paymeId == null || time == null || req.getAmount() == null || req.getMerchantTransId() == null) {
            return Mono.just(PaymeResponse.error(req.getId(), ERR_INVALID_REQUEST, MSG_INVALID_REQUEST));
        }

        return paymeTransactionRepository.findByPaymeId(paymeId)
                .flatMap(existing -> existingCreateResult(req, existing))
                .switchIfEmpty(Mono.defer(() -> validateOrder(req)
                        .switchIfEmpty(Mono.defer(() -> createNew(req)))));
    }

    /** Shu Payme id bilan tranzaksiya allaqachon bor — holatiga qarab javob. */
    private Mono<PaymeResponse> existingCreateResult(PaymeRequest req, PaymeTransaction existing) {
        if (!isPending(existing)) {
            return Mono.just(PaymeResponse.error(req.getId(), ERR_COULD_NOT_PERFORM, MSG_COULD_NOT_PERFORM));
        }
        if (isExpired(existing)) {
            return cancelByTimeout(existing)
                    .thenReturn(PaymeResponse.error(req.getId(), ERR_COULD_NOT_PERFORM, MSG_COULD_NOT_PERFORM));
        }
        return Mono.just(PaymeResponse.ok(req.getId(), createResult(existing)));
    }

    /**
     * Yangi tranzaksiya. Bitta buyurtma uchun faqat bitta faol (to'lov kutayotgan) tranzaksiya
     * bo'lishi mumkin: boshqasi bor bo'lsa -31052. Muddati o'tgan eskilari shu yerda bekor qilinadi.
     */
    private Mono<PaymeResponse> createNew(PaymeRequest req) {
        String merchantTransId = req.getMerchantTransId();
        return paymeTransactionRepository
                .findByMerchantTransIdAndStatus(merchantTransId, PaymeTransactionStatus.CREATED)
                .concatMap(other -> isExpired(other)
                        ? cancelByTimeout(other).thenReturn(false)
                        : Mono.just(true))
                .any(stillPending -> stillPending)
                .flatMap(busy -> {
                    if (busy) {
                        return Mono.just(PaymeResponse.error(
                                req.getId(), ERR_ORDER_BUSY, MSG_ORDER_BUSY, ACCOUNT_FIELD));
                    }
                    PaymeTransaction tx = PaymeTransaction.builder()
                            .paymeId(req.getPaymeTransId())
                            .merchantTransId(merchantTransId)
                            .amount(BigDecimal.valueOf(req.getAmount()))
                            .status(PaymeTransactionStatus.CREATED)
                            .createTime(req.getCreateTime())
                            .createdAt(LocalDateTime.now())
                            .updatedAt(LocalDateTime.now())
                            .build();
                    return paymeTransactionRepository.save(tx)
                            .map(saved -> PaymeResponse.ok(req.getId(), createResult(saved)))
                            // Bir vaqtda kelgan ikki bir xil so'rov: payme_id UNIQUE — mavjudini qaytaramiz
                            .onErrorResume(DataIntegrityViolationException.class, e ->
                                    paymeTransactionRepository.findByPaymeId(req.getPaymeTransId())
                                            .flatMap(existing -> existingCreateResult(req, existing)));
                });
    }

    private Map<String, Object> createResult(PaymeTransaction tx) {
        Map<String, Object> result = new HashMap<>();
        result.put("create_time", tx.getCreateTime());
        result.put("transaction", tx.getId().toString());
        result.put("state", stateOf(tx.getStatus()));
        return result;
    }

    // ── PerformTransaction ──────────────────────────────────────────
    private Mono<PaymeResponse> performTransaction(PaymeRequest req) {
        String paymeId = req.getPaymeTransId();
        if (paymeId == null) {
            return Mono.just(PaymeResponse.error(req.getId(), ERR_INVALID_REQUEST, MSG_INVALID_REQUEST));
        }
        return paymeTransactionRepository.findByPaymeId(paymeId)
                .flatMap(tx -> {
                    if (tx.getStatus() == PaymeTransactionStatus.PERFORMED) {
                        return Mono.just(PaymeResponse.ok(req.getId(), performResult(tx)));
                    }
                    if (!isPending(tx)) {
                        return Mono.just(PaymeResponse.error(
                                req.getId(), ERR_COULD_NOT_PERFORM, MSG_COULD_NOT_PERFORM));
                    }
                    if (isExpired(tx)) {
                        return cancelByTimeout(tx).thenReturn(PaymeResponse.error(
                                req.getId(), ERR_COULD_NOT_PERFORM, MSG_COULD_NOT_PERFORM));
                    }
                    // Avval mahsulot beriladi (idempotent), keyin tranzaksiya "to'landi" deb belgilanadi:
                    // berishda xato bo'lsa holat o'zgarmaydi va Payme so'rovni takrorlaydi.
                    return paymentFulfillmentService.onPaymentSuccess(tx.getMerchantTransId(), "payme")
                            .then(Mono.defer(() -> {
                                tx.setStatus(PaymeTransactionStatus.PERFORMED);
                                tx.setPerformTime(System.currentTimeMillis());
                                tx.setUpdatedAt(LocalDateTime.now());
                                return paymeTransactionRepository.save(tx);
                            }))
                            .map(saved -> PaymeResponse.ok(req.getId(), performResult(saved)));
                })
                .switchIfEmpty(Mono.fromSupplier(() -> PaymeResponse.error(
                        req.getId(), ERR_TRANSACTION_NOT_FOUND, MSG_TX_NOT_FOUND)));
    }

    private Map<String, Object> performResult(PaymeTransaction tx) {
        Map<String, Object> result = new HashMap<>();
        result.put("perform_time", tx.getPerformTime());
        result.put("transaction", tx.getId().toString());
        result.put("state", stateOf(tx.getStatus()));
        return result;
    }

    // ── CancelTransaction ───────────────────────────────────────────
    private Mono<PaymeResponse> cancelTransaction(PaymeRequest req) {
        String paymeId = req.getPaymeTransId();
        if (paymeId == null) {
            return Mono.just(PaymeResponse.error(req.getId(), ERR_INVALID_REQUEST, MSG_INVALID_REQUEST));
        }
        Integer reason = req.getCancelReason();

        return paymeTransactionRepository.findByPaymeId(paymeId)
                .flatMap(tx -> {
                    // Allaqachon bekor qilingan — birinchi javobning aynan o'zi
                    if (tx.getStatus() == PaymeTransactionStatus.CANCELLED
                            || tx.getStatus() == PaymeTransactionStatus.CANCELLED_AFTER_PERFORM) {
                        return Mono.just(PaymeResponse.ok(req.getId(), cancelResult(tx)));
                    }
                    if (tx.getStatus() == PaymeTransactionStatus.PERFORMED) {
                        // Pul qaytarildi: avval berilgan kirish yopiladi, keyin holat -2 bo'ladi.
                        // Kirishni yopib bo'lmasa -31007 (Payme pulni qaytarmaydi, so'rovni takrorlaydi).
                        return paymentFulfillmentService.onPaymentRefund(tx.getMerchantTransId(), "payme")
                                .then(Mono.defer(() -> markCancelled(
                                        tx, PaymeTransactionStatus.CANCELLED_AFTER_PERFORM, reason)))
                                .map(saved -> PaymeResponse.ok(req.getId(), cancelResult(saved)))
                                .onErrorResume(e -> {
                                    log.error("Payme refund: kirishni yopib bo'lmadi, tx={}", tx.getPaymeId(), e);
                                    return Mono.just(PaymeResponse.error(
                                            req.getId(), ERR_COULD_NOT_CANCEL, MSG_COULD_NOT_CANCEL));
                                });
                    }
                    return markCancelled(tx, PaymeTransactionStatus.CANCELLED, reason)
                            .map(saved -> PaymeResponse.ok(req.getId(), cancelResult(saved)));
                })
                .switchIfEmpty(Mono.fromSupplier(() -> PaymeResponse.error(
                        req.getId(), ERR_TRANSACTION_NOT_FOUND, MSG_TX_NOT_FOUND)));
    }

    private Mono<PaymeTransaction> markCancelled(PaymeTransaction tx, PaymeTransactionStatus status, Integer reason) {
        tx.setStatus(status);
        tx.setCancelTime(System.currentTimeMillis());
        tx.setCancelReason(reason);
        tx.setUpdatedAt(LocalDateTime.now());
        return paymeTransactionRepository.save(tx);
    }

    private Mono<PaymeTransaction> cancelByTimeout(PaymeTransaction tx) {
        return markCancelled(tx, PaymeTransactionStatus.CANCELLED, REASON_TIMEOUT);
    }

    private Map<String, Object> cancelResult(PaymeTransaction tx) {
        Map<String, Object> result = new HashMap<>();
        result.put("cancel_time", tx.getCancelTime());
        result.put("transaction", tx.getId().toString());
        result.put("state", stateOf(tx.getStatus()));
        return result;
    }

    // ── CheckTransaction ────────────────────────────────────────────
    private Mono<PaymeResponse> checkTransaction(PaymeRequest req) {
        String paymeId = req.getPaymeTransId();
        if (paymeId == null) {
            return Mono.just(PaymeResponse.error(req.getId(), ERR_INVALID_REQUEST, MSG_INVALID_REQUEST));
        }
        return paymeTransactionRepository.findByPaymeId(paymeId)
                .map(tx -> {
                    Map<String, Object> result = new HashMap<>();
                    putTimesAndState(result, tx);
                    return PaymeResponse.ok(req.getId(), result);
                })
                .switchIfEmpty(Mono.fromSupplier(() -> PaymeResponse.error(
                        req.getId(), ERR_TRANSACTION_NOT_FOUND, MSG_TX_NOT_FOUND)));
    }

    // ── GetStatement ────────────────────────────────────────────────
    /** from <= time <= to bo'yicha (time — Payme'dagi yaratilish vaqti), o'sish tartibida. */
    private Mono<PaymeResponse> getStatement(PaymeRequest req) {
        Long from = req.getFrom();
        Long to = req.getTo();
        if (from == null || to == null) {
            return Mono.just(PaymeResponse.error(req.getId(), ERR_INVALID_REQUEST, MSG_INVALID_REQUEST));
        }
        return paymeTransactionRepository.findByCreateTimeBetweenOrderByCreateTimeAsc(from, to)
                .map(tx -> {
                    Map<String, Object> item = new HashMap<>();
                    item.put("id", tx.getPaymeId());
                    item.put("time", tx.getCreateTime());
                    item.put("amount", tx.getAmount() != null ? tx.getAmount().longValue() : 0L);
                    item.put("account", Map.of(ACCOUNT_FIELD, tx.getMerchantTransId()));
                    putTimesAndState(item, tx);
                    return item;
                })
                .collectList()
                .map(transactions -> {
                    Map<String, Object> result = new HashMap<>();
                    result.put("transactions", transactions);
                    return PaymeResponse.ok(req.getId(), result);
                });
    }

    /** create/perform/cancel vaqtlari (yo'q bo'lsa 0), transaction, state, reason (yo'q bo'lsa null). */
    private void putTimesAndState(Map<String, Object> target, PaymeTransaction tx) {
        target.put("create_time", tx.getCreateTime() != null ? tx.getCreateTime() : 0L);
        target.put("perform_time", tx.getPerformTime() != null ? tx.getPerformTime() : 0L);
        target.put("cancel_time", tx.getCancelTime() != null ? tx.getCancelTime() : 0L);
        target.put("transaction", tx.getId().toString());
        target.put("state", stateOf(tx.getStatus()));
        target.put("reason", tx.getCancelReason());
    }

    // ── Buyurtmani tekshirish ───────────────────────────────────────

    /**
     * Buyurtma (account.order_id) va summani tekshiradi.
     * Hammasi joyida bo'lsa — bo'sh Mono; aks holda tayyor xato javobi:
     *   -31050 — buyurtma formati noto'g'ri / foydalanuvchi yoki mahsulot topilmadi
     *   -31051 — foydalanuvchida bu kurs/kitob allaqachon bor
     *   -31001 — summa mahsulot narxiga teng emas
     */
    private Mono<PaymeResponse> validateOrder(PaymeRequest req) {
        Object id = req.getId();
        String merchantTransId = req.getMerchantTransId();
        long[] ids = parseOrder(merchantTransId);
        if (ids == null) {
            return Mono.just(PaymeResponse.error(id, ERR_ORDER_NOT_FOUND, MSG_ORDER_NOT_FOUND, ACCOUNT_FIELD));
        }
        boolean isCourse = merchantTransId.startsWith("course_");
        boolean isSubscription = uz.sevenEdu.teacherBot.payment.common.MasterclassSubscriptionPaymentService.isSubscription(merchantTransId);
        long userId = ids[0];
        long productId = ids[1];
        Long amount = req.getAmount();

        Mono<Long> expected = isSubscription
                ? subscriptionPaymentService.expectedAmountTiyin(merchantTransId)
                : isCourse
                ? coursePaymentAmountService.expectedAmountTiyin(merchantTransId)
                : bookPaymentAmountService.expectedAmountTiyin(merchantTransId);
        // Obuna: "egalik" = shu buyurtma allaqachon to'langan (obunani qayta sotib olish — yangi buyurtma)
        Mono<Boolean> alreadyOwned = isSubscription
                ? subscriptionPaymentService.isAlreadyPaid(merchantTransId)
                : isCourse
                ? userCourseRepository.existsByUserIdAndCourseId(userId, productId)
                : userBookRepository.findByUserIdAndBookId(userId, productId)
                        .map(ub -> Boolean.TRUE.equals(ub.getIsActive()))
                        .defaultIfEmpty(false);

        return userRepository.existsById(userId)
                .flatMap(userExists -> {
                    if (!userExists) {
                        return Mono.just(PaymeResponse.error(
                                id, ERR_ORDER_NOT_FOUND, MSG_ORDER_NOT_FOUND, ACCOUNT_FIELD));
                    }
                    return expected
                            .map(java.util.Optional::of)
                            .defaultIfEmpty(java.util.Optional.empty())
                            .flatMap(price -> {
                                if (price.isEmpty()) {
                                    return Mono.just(PaymeResponse.error(
                                            id, ERR_ORDER_NOT_FOUND, MSG_ORDER_NOT_FOUND, ACCOUNT_FIELD));
                                }
                                if (amount == null || amount <= 0 || !price.get().equals(amount)) {
                                    return Mono.just(PaymeResponse.error(
                                            id, ERR_INVALID_AMOUNT, MSG_INVALID_AMOUNT));
                                }
                                return alreadyOwned.flatMap(owned -> owned
                                        ? Mono.just(PaymeResponse.error(
                                                id, ERR_ORDER_ALREADY_PAID, MSG_ORDER_ALREADY_PAID, ACCOUNT_FIELD))
                                        : Mono.<PaymeResponse>empty());
                            });
                });
    }

    /** "book_{userId}_{bookId}" / "course_{userId}_{courseId}" → {userId, productId}; noto'g'ri bo'lsa null. */
    private long[] parseOrder(String merchantTransId) {
        if (merchantTransId == null) return null;
        String[] parts = merchantTransId.split("_");
        if (parts.length != 3 || !("book".equals(parts[0]) || "course".equals(parts[0])
                || uz.sevenEdu.teacherBot.payment.common.MasterclassSubscriptionPaymentService.PREFIX.equals(parts[0]))) return null;
        try {
            long userId = Long.parseLong(parts[1]);
            long productId = Long.parseLong(parts[2]);
            return userId > 0 && productId > 0 ? new long[]{userId, productId} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ── Yordamchi metodlar ──────────────────────────────────────────

    private boolean isPending(PaymeTransaction tx) {
        return tx.getStatus() == PaymeTransactionStatus.CREATED
                || tx.getStatus() == PaymeTransactionStatus.PERFORMING;
    }

    /** Yaratilganidan 12 soat o'tganmi (Payme bergan vaqt bo'yicha). */
    private boolean isExpired(PaymeTransaction tx) {
        Long created = tx.getCreateTime();
        return created != null && System.currentTimeMillis() - created > TIMEOUT_MS;
    }

    private int stateOf(PaymeTransactionStatus status) {
        return switch (status) {
            case CREATED, PERFORMING     -> 1;
            case PERFORMED               -> 2;
            case CANCELLED               -> -1;
            case CANCELLED_AFTER_PERFORM -> -2;
        };
    }

    /**
     * Basic auth: "Basic base64(Paycom:{kalit})".
     * Kalit sozlanmagan (bo'sh) bo'lsa HECH KIM o'tmaydi — aks holda bo'sh parol bilan
     * istalgan odam to'lovni "tasdiqlab", kurs/kitobni tekinga olishi mumkin edi.
     */
    private boolean isAuthorized(String authHeader) {
        String secretKey = paymeProperties.getSecretKey();
        if (secretKey == null || secretKey.isBlank()) return false;
        if (authHeader == null || !authHeader.startsWith("Basic ")) return false;
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(authHeader.substring(6).trim());
        } catch (IllegalArgumentException e) {
            return false;
        }
        byte[] expected = ("Paycom:" + secretKey).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, decoded);
    }
}
