package uz.sevenEdu.teacherBot.payment.payme.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Payme JSON-RPC javobi. Bo'sh (null) "result"/"error" maydonlari chiqarilmaydi —
 * javobda faqat bittasi bo'ladi. "result" ichidagi null qiymatlar (masalan "reason": null)
 * saqlanadi, chunki ular Map ichida.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PaymeResponse {
    @Builder.Default
    private String jsonrpc = "2.0";
    private Object id;          // JSON-RPC so'rov id'si aynan o'zi qaytariladi
    private Object result;
    private PaymeError error;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class PaymeError {
        private int code;
        /** Payme talabi: xabar uch tilda — {"ru": ..., "uz": ..., "en": ...} */
        private Map<String, String> message;
        private Object data;
    }

    // ── Factory metodlar ────────────────────────────────────────────

    public static PaymeResponse ok(Object requestId, Object result) {
        return PaymeResponse.builder().id(requestId).result(result).build();
    }

    public static PaymeResponse error(Object requestId, int code, Map<String, String> message) {
        return error(requestId, code, message, null);
    }

    public static PaymeResponse error(Object requestId, int code, Map<String, String> message, Object data) {
        return PaymeResponse.builder()
                .id(requestId)
                .error(PaymeError.builder().code(code).message(message).data(data).build())
                .build();
    }
}
