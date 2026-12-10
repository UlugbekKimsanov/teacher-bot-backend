package uz.sevenEdu.teacherBot.payment.payme.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.payment.payme.dto.PaymeRequest;
import uz.sevenEdu.teacherBot.payment.payme.dto.PaymeResponse;
import uz.sevenEdu.teacherBot.payment.payme.service.PaymeService;

@RestController
@RequestMapping("/api/v1/payme")
@RequiredArgsConstructor
public class PaymeController {

    private final PaymeService paymeService;
    private final ObjectMapper objectMapper;

    /**
     * Payme barcha metodlarini shu bitta POST endpointga yuboradi.
     * Authorization: Basic base64(Paycom:{kalit})
     *
     * Javob DOIM HTTP 200 (Payme boshqa statusni -32400 xato deb qabul qiladi), shuning uchun
     * tana matn sifatida olinadi va shu yerda o'qiladi: buzuq JSON ham 400 emas,
     * Payme formatidagi -32700 xato bo'lib qaytadi.
     */
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<PaymeResponse> handle(
            @RequestBody(required = false) Mono<String> body,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        return body.defaultIfEmpty("")
                .flatMap(raw -> {
                    JsonNode node;
                    try {
                        node = objectMapper.readTree(raw);
                    } catch (Exception e) {
                        return Mono.just(PaymeResponse.error(
                                null, PaymeService.ERR_PARSE, PaymeService.MSG_PARSE));
                    }
                    if (node == null || node.isMissingNode() || node.isNull()) {
                        return Mono.just(PaymeResponse.error(
                                null, PaymeService.ERR_PARSE, PaymeService.MSG_PARSE));
                    }
                    PaymeRequest request = new PaymeRequest();
                    if (node.isObject()) {
                        try {
                            request = objectMapper.treeToValue(node, PaymeRequest.class);
                        } catch (Exception e) {
                            // Maydon turi noto'g'ri (masalan params obyekt emas): id'ni saqlab,
                            // method/params'siz so'rov sifatida servisga beramiz → -32600
                            JsonNode idNode = node.get("id");
                            if (idNode != null && idNode.isValueNode() && !idNode.isNull()) {
                                request.setId(idNode.isNumber() ? idNode.numberValue() : idNode.asText());
                            }
                        }
                    }
                    // Avtorizatsiya har doim birinchi tekshiriladi (servis ichida)
                    return paymeService.handle(request, authHeader);
                });
    }
}
