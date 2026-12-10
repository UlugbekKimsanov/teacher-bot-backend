package uz.sevenEdu.teacherBot.payment.payme.dto;

import lombok.Data;

import java.util.Map;

@Data
public class PaymeRequest {
    /** JSON-RPC so'rov id'si — Payme son yuboradi; javobda aynan o'sha turda qaytariladi. */
    private Object id;
    private String method;
    private Map<String, Object> params;

    // Params ichidan yordamchi getter-lar. Tur noto'g'ri bo'lsa (masalan, son o'rniga matn)
    // istisno tashlamaydi — null qaytaradi, xatoni servis Payme formatida javob qiladi.

    public String getPaymeTransId() {
        Object v = params != null ? params.get("id") : null;
        return v != null ? v.toString() : null;
    }

    public Long getAmount() {
        return longParam("amount");
    }

    public String getMerchantTransId() {
        if (params == null) return null;
        Object account = params.get("account");
        if (account instanceof Map<?, ?> map) {
            Object orderId = map.get("order_id");
            return orderId != null ? orderId.toString() : null;
        }
        return null;
    }

    public Long getCreateTime() {
        return longParam("time");
    }

    public Integer getCancelReason() {
        Long v = longParam("reason");
        return v != null ? v.intValue() : null;
    }

    public Long getFrom() {
        return longParam("from");
    }

    public Long getTo() {
        return longParam("to");
    }

    private Long longParam(String key) {
        Object v = params != null ? params.get(key) : null;
        if (v instanceof Number n) {
            // Kasr son (masalan 100.5 tiyin) yaroqsiz — yaxlitlab qabul qilinmaydi
            double d = n.doubleValue();
            return d == Math.rint(d) ? n.longValue() : null;
        }
        return null;
    }
}
