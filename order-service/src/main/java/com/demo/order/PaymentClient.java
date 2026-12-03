package com.demo.order;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class PaymentClient {

    private final RestClient client;

    private final ResilienceGuard guard;

    public PaymentClient(@Qualifier("paymentRestClient") RestClient client, ResilienceGuard guard) {
        this.client = client;
        this.guard = guard;
    }

    public ApiResponse charge(String orderId, long amount, String currency, String idempotencyKey) {
        Map<String, Object> body = Map.of("orderId", orderId, "amount", amount, "currency", currency);
        return guard.run(ResilienceGuard.Target.PAYMENT, () -> {
            try {
                return client.post().uri("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", idempotencyKey)
                        .body(body)
                        .exchange((req, res) -> new ApiResponse(res.getStatusCode().value(), readBody(res)));
            } catch (RestClientException e) {
                throw new UpstreamException("PAYMENT", e);
            }
        });
    }

    private static JsonNode readBody(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse res) {
        try {
            return res.bodyTo(JsonNode.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
