package com.demo.order;

import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * HTTP client tới Inventory và Payment. Địa chỉ và timeout lấy từ biến môi trường.
 * v1 dùng timeout dài (mặc định connect 30 s, read 60 s) như cấu hình "để mặc định" ngoài thực tế;
 * v2 sẽ đặt ngắn bằng biến môi trường, không cần sửa code.
 */
@Configuration
public class HttpClientConfig {

    private static final Logger log = LoggerFactory.getLogger(HttpClientConfig.class);

    /** Chuyển tiếp X-Correlation-Id của request đang xử lý sang service được gọi. */
    private static final ClientHttpRequestInterceptor CORRELATION = (request, body, execution) -> {
        String id = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (id != null) {
            request.getHeaders().set(CorrelationIdFilter.HEADER, id);
        }
        return execution.execute(request, body);
    };

    @Bean
    @Qualifier("inventoryRestClient")
    RestClient inventoryRestClient(RestClient.Builder builder,
                                   @Value("${inventory.url}") String url,
                                   @Value("${http.connect-timeout-ms:}") String connectRaw,
                                   @Value("${inventory.read-timeout-ms:}") String readRaw,
                                   @Value("${resilience.mode:off}") String mode) {
        boolean on = "on".equalsIgnoreCase(mode);
        return build("inventory", builder, url, pick(connectRaw, 30000, 200, on), pick(readRaw, 60000, 1000, on));
    }

    @Bean
    @Qualifier("paymentRestClient")
    RestClient paymentRestClient(RestClient.Builder builder,
                                 @Value("${payment.url}") String url,
                                 @Value("${http.connect-timeout-ms:}") String connectRaw,
                                 @Value("${payment.read-timeout-ms:}") String readRaw,
                                 @Value("${resilience.mode:off}") String mode) {
        boolean on = "on".equalsIgnoreCase(mode);
        return build("payment", builder, url, pick(connectRaw, 30000, 200, on), pick(readRaw, 60000, 2000, on));
    }

    /** Biến môi trường để trống thì dùng mặc định theo phiên bản (v1 dài, v2 ngắn). */
    private static long pick(String raw, long v1, long v2, boolean on) {
        if (raw == null || raw.isBlank()) {
            return on ? v2 : v1;
        }
        return Long.parseLong(raw.trim());
    }

    private RestClient build(String name, RestClient.Builder builder, String url, long connectMs, long readMs) {
        log.info("HTTP client {} -> {} (connect {} ms, read {} ms)", name, url, connectMs, readMs);
        // HTTP/1.1 để tránh nâng cấp h2c; JDK HttpClient không tự retry POST.
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectMs))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofMillis(readMs));
        return builder.baseUrl(url).requestFactory(factory).requestInterceptor(CORRELATION).build();
    }
}
