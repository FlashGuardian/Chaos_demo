package com.demo.payment;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Chèn lỗi vào đường nghiệp vụ (/payments). Không đụng /admin và /actuator. */
@Component
@ConditionalOnProperty(name = "faults.enabled", havingValue = "true")
public class FaultFilter extends OncePerRequestFilter {

    private final FaultService faults;

    public FaultFilter(FaultService faults) {
        this.faults = faults;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (req.getRequestURI().startsWith("/payments")) {
            FaultService.FaultConfig f = faults.current();
            try {
                if ("hang".equals(f.mode())) {
                    Thread.sleep(300_000); // giữ kết nối, không trả lời
                }
                if (f.latencyMs() > 0) {
                    Thread.sleep(f.latencyMs());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (faults.shouldFailBefore()) {
                res.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "fault injected");
                return;
            }
        }
        chain.doFilter(req, res);
    }
}
