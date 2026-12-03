package com.demo.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class OrderApplication {

    private static final Logger log = LoggerFactory.getLogger(OrderApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }

    /** Ghi rõ phiên bản đang chạy để lần theo log khi chuyển v1/v2. */
    @Bean
    ApplicationRunner logMode(@Value("${resilience.mode:off}") String mode) {
        return args -> log.info("RESILIENCE_MODE={} ({})", mode, "on".equalsIgnoreCase(mode) ? "v2" : "v1");
    }
}
