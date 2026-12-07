package com.demo.order;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Lớp bảo vệ v2 quanh mỗi lần gọi Inventory/Payment: Retry( CircuitBreaker( Bulkhead( gọi HTTP ) ) ).
 * RESILIENCE_MODE=off: chỉ gọi thẳng (v1). Chỉ lỗi kỹ thuật (UpstreamException, gồm HTTP 5xx) mới được
 * retry và tính vào breaker; 404/409 và DECLINED là kết quả nghiệp vụ nên đi qua nguyên vẹn.
 */
@Component
public class ResilienceGuard {

    public enum Target { INVENTORY, PAYMENT }

    private record Parts(String name, CircuitBreaker breaker, Bulkhead bulkhead, Retry retry,
                         Counter breakerRejected, Counter bulkheadRejected) {}

    private static final Logger log = LoggerFactory.getLogger(ResilienceGuard.class);

    private final boolean enabled;
    private final Map<Target, Parts> parts = new EnumMap<>(Target.class);

    public ResilienceGuard(Environment env, MeterRegistry meters) {
        this.enabled = "on".equalsIgnoreCase(env.getProperty("resilience.mode", "off"));
        if (!enabled) {
            return;
        }
        int attempts = env.getProperty("resilience.retry.max-attempts", Integer.class, 3);
        long baseMs = env.getProperty("resilience.retry.base-ms", Long.class, 100L);
        double multiplier = env.getProperty("resilience.retry.multiplier", Double.class, 2.0);
        double jitter = env.getProperty("resilience.retry.jitter", Double.class, 0.5);

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(env.getProperty("resilience.breaker.window", Integer.class, 10))
                .minimumNumberOfCalls(env.getProperty("resilience.breaker.min-calls", Integer.class, 5))
                .failureRateThreshold(env.getProperty("resilience.breaker.failure-rate", Float.class, 50f))
                .waitDurationInOpenState(Duration.ofMillis(
                        env.getProperty("resilience.breaker.open-ms", Long.class, 10000L)))
                .permittedNumberOfCallsInHalfOpenState(
                        env.getProperty("resilience.breaker.half-open-calls", Integer.class, 3))
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(e -> e instanceof UpstreamException)
                .ignoreExceptions(BulkheadFullException.class)
                .build();
        CircuitBreakerRegistry cbRegistry = CircuitBreakerRegistry.of(cbConfig);
        BulkheadRegistry bhRegistry = BulkheadRegistry.ofDefaults();
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(cbRegistry).bindTo(meters);
        TaggedBulkheadMetrics.ofBulkheadRegistry(bhRegistry).bindTo(meters);

        for (Target t : Target.values()) {
            String name = t.name().toLowerCase();
            int maxConcurrent = env.getProperty("resilience.bulkhead." + name, Integer.class,
                    t == Target.PAYMENT ? 10 : 20);
            CircuitBreaker breaker = cbRegistry.circuitBreaker(name);
            Bulkhead bulkhead = bhRegistry.bulkhead(name, BulkheadConfig.custom()
                    .maxConcurrentCalls(maxConcurrent)
                    .maxWaitDuration(Duration.ZERO)   // đầy là từ chối ngay, không xếp hàng
                    .build());
            Retry retry = Retry.of(name, RetryConfig.custom()
                    .maxAttempts(attempts)
                    .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(baseMs, multiplier, jitter))
                    .retryOnException(e -> e instanceof UpstreamException u && !u.rejected())
                    .build());

            Counter retries = meters.counter("resilience.retries", "target", name);
            retry.getEventPublisher().onRetry(ev -> retries.increment());
            breaker.getEventPublisher().onStateTransition(ev -> log.warn("circuit breaker {}: {} -> {}",
                    name, ev.getStateTransition().getFromState(), ev.getStateTransition().getToState()));

            parts.put(t, new Parts(name, breaker, bulkhead, retry,
                    meters.counter("resilience.breaker.rejected", "target", name),
                    meters.counter("resilience.bulkhead.rejected", "target", name)));
        }
        log.info("Resilience v2: attempts={}, backoff={}ms x{} jitter±{}, bulkhead inventory/payment={}/{}",
                attempts, baseMs, multiplier, jitter,
                env.getProperty("resilience.bulkhead.inventory", "20"),
                env.getProperty("resilience.bulkhead.payment", "10"));
    }

    public boolean enabled() {
        return enabled;
    }

    public ApiResponse run(Target target, Supplier<ApiResponse> call) {
        return execute(target, call, true);
    }

    public ApiResponse runWithoutRetry(Target target, Supplier<ApiResponse> call) {
        return execute(target, call, false);
    }

    private ApiResponse execute(Target target, Supplier<ApiResponse> call, boolean retryEnabled) {
        if (!enabled) {
            return call.get();
        }
        Parts p = parts.get(target);
        Supplier<ApiResponse> base = () -> {
            ApiResponse r = call.get();
            if (r.is5xx()) {
                throw new UpstreamException(target.name(), "HTTP " + r.status(), false);
            }
            return r;
        };
        Supplier<ApiResponse> guarded = Bulkhead.decorateSupplier(p.bulkhead(), base);
        guarded = CircuitBreaker.decorateSupplier(p.breaker(), guarded);
        if (retryEnabled) {
            guarded = Retry.decorateSupplier(p.retry(), guarded);
        }
        try {
            return guarded.get();
        } catch (CallNotPermittedException e) {
            p.breakerRejected().increment();
            throw new UpstreamException(target.name(), "circuit breaker open", true);
        } catch (BulkheadFullException e) {
            p.bulkheadRejected().increment();
            throw new UpstreamException(target.name(), "bulkhead full", true);
        }
    }
}
