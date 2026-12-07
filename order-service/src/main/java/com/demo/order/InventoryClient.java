package com.demo.order;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class InventoryClient {

    private final RestClient client;

    private final ResilienceGuard guard;

    public InventoryClient(@Qualifier("inventoryRestClient") RestClient client, ResilienceGuard guard) {
        this.client = client;
        this.guard = guard;
    }

    public ApiResponse listProducts() {
        return listProducts(true);
    }

    public ApiResponse listProductsWithoutRetry() {
        return listProducts(false);
    }

    private ApiResponse listProducts(boolean retryEnabled) {
        return call(() -> client.get().uri("/products").exchange((req, res) -> new ApiResponse(
                res.getStatusCode().value(), readBody(res))), retryEnabled);
    }

    public ApiResponse getProduct(String sku) {
        return call(() -> client.get().uri("/products/{sku}", sku).exchange((req, res) -> new ApiResponse(
                res.getStatusCode().value(), readBody(res))));
    }

    public ApiResponse reserve(String orderId, String sku, int quantity) {
        Map<String, Object> body = Map.of("orderId", orderId, "sku", sku, "quantity", quantity);
        return call(() -> client.post().uri("/reservations").contentType(MediaType.APPLICATION_JSON).body(body)
                .exchange((req, res) -> new ApiResponse(res.getStatusCode().value(), readBody(res))));
    }

    public ApiResponse release(String orderId) {
        return call(() -> client.delete().uri("/reservations/{orderId}", orderId)
                .exchange((req, res) -> new ApiResponse(res.getStatusCode().value(), null)));
    }

    private static JsonNode readBody(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse res) {
        try {
            return res.bodyTo(JsonNode.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private ApiResponse call(Supplier<ApiResponse> action) {
        return call(action, true);
    }

    private ApiResponse call(Supplier<ApiResponse> action, boolean retryEnabled) {
        Supplier<ApiResponse> upstreamCall = () -> {
            try {
                return action.get();
            } catch (RestClientException e) {
                throw new UpstreamException("INVENTORY", e);
            }
        };
        if (!retryEnabled) {
            return guard.runWithoutRetry(ResilienceGuard.Target.INVENTORY, upstreamCall);
        }
        return guard.run(ResilienceGuard.Target.INVENTORY, upstreamCall);
    }
}
