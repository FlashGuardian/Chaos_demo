package com.demo.order;

import java.net.http.HttpClient;
import java.time.Duration;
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
                                   @Value("${http.connect-timeout-ms}") long connectMs,
                                   @Value("${inventory.read-timeout-ms}") long readMs) {
        return build(builder, url, connectMs, readMs);
    }

    @Bean
    @Qualifier("paymentRestClient")
    RestClient paymentRestClient(RestClient.Builder builder,
                                 @Value("${payment.url}") String url,
                                 @Value("${http.connect-timeout-ms}") long connectMs,
                                 @Value("${payment.read-timeout-ms}") long readMs) {
        return build(builder, url, connectMs, readMs);
    }

    private RestClient build(RestClient.Builder builder, String url, long connectMs, long readMs) {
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
