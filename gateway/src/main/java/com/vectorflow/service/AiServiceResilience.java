package com.vectorflow.service;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Keeps the gateway responsive when the AI service is down or overloaded.
 *
 * <ul>
 *   <li><b>Circuit breaker</b> ({@code ai-service}): when at least half of the recent calls
 *       failed because the service was unreachable, timed out or answered 5xx, calls fail
 *       fast for {@code open-duration} (HTTP 503 with a clear message) instead of every
 *       request waiting on a dead service; then a few trial calls decide whether to close it.
 *       Client errors (4xx: bad input, not found) never count against the service.</li>
 *   <li><b>Retry</b> ({@code ai-service-reads}): idempotent calls (search, document reads,
 *       text extraction, delete) are retried on connection errors and 502/503/504 with
 *       exponential backoff. Ingestion and answer generation are not retried: they cost
 *       OpenAI tokens and the user can retry them.</li>
 *   <li>State changes are logged and exported as {@code resilience4j_circuitbreaker_*} and
 *       {@code resilience4j_retry_*} metrics (Grafana panel and an alert).</li>
 * </ul>
 */
@Component
@Slf4j
public class AiServiceResilience {

    public static final String BREAKER = "ai-service";
    public static final String RETRY = "ai-service-reads";

    private final CircuitBreaker breaker;
    private final Retry retry;

    public AiServiceResilience(
            MeterRegistry meterRegistry,
            @Value("${app.python-service.resilience.failure-rate-threshold:50}") float failureRateThreshold,
            @Value("${app.python-service.resilience.sliding-window:20}") int slidingWindow,
            @Value("${app.python-service.resilience.minimum-calls:10}") int minimumCalls,
            @Value("${app.python-service.resilience.open-duration:PT30S}") Duration openDuration,
            @Value("${app.python-service.resilience.retry-attempts:3}") int retryAttempts,
            @Value("${app.python-service.resilience.retry-backoff:PT0.2S}") Duration retryBackoff) {
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(slidingWindow)
                .minimumNumberOfCalls(minimumCalls)
                .failureRateThreshold(failureRateThreshold)
                .waitDurationInOpenState(openDuration)
                .permittedNumberOfCallsInHalfOpenState(3)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(AiServiceResilience::isOutage)
                .build());
        RetryRegistry retries = RetryRegistry.of(RetryConfig.custom()
                .maxAttempts(retryAttempts)
                .intervalFunction(IntervalFunction.ofExponentialBackoff(retryBackoff, 2.0))
                .retryOnException(AiServiceResilience::isTransient)
                .build());
        this.breaker = breakers.circuitBreaker(BREAKER);
        this.retry = retries.retry(RETRY);

        breaker.getEventPublisher().onStateTransition(e ->
                log.warn("AI service circuit breaker: {}", e.getStateTransition()));
        retry.getEventPublisher().onRetry(e ->
                log.info("Retrying AI service call (attempt {}): {}", e.getNumberOfRetryAttempts(), e.getLastThrowable().toString()));

        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meterRegistry);
        TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(meterRegistry);
    }

    /** Run a blocking call through the circuit breaker; retried as well when {@code idempotent}. */
    public <T> T call(boolean idempotent, Supplier<T> request) {
        Supplier<T> guarded = CircuitBreaker.decorateSupplier(breaker, request);
        return idempotent ? Retry.decorateSupplier(retry, guarded).get() : guarded.get();
    }

    /** Guard a streamed answer: fails fast while the breaker is open, and counts stream failures. */
    public <T> Flux<T> stream(Flux<T> stream) {
        return stream.transformDeferred(CircuitBreakerOperator.of(breaker));
    }

    public CircuitBreaker.State state() {
        return breaker.getState();
    }

    CircuitBreaker breaker() {
        return breaker;
    }

    /** Failures that say the service is down or overloaded (not the caller's fault). */
    static boolean isOutage(Throwable e) {
        if (e instanceof WebClientResponseException r) {
            return r.getStatusCode().is5xxServerError();
        }
        return e instanceof WebClientRequestException
                || e instanceof TimeoutException
                || e instanceof IllegalStateException;  // block() timed out
    }

    /** Failures worth an immediate retry: the request most likely never reached the service. */
    static boolean isTransient(Throwable e) {
        if (e instanceof WebClientResponseException r) {
            int code = r.getStatusCode().value();
            return code == 502 || code == 503 || code == 504;
        }
        return e instanceof WebClientRequestException;
    }

    static boolean isOpen(Throwable e) {
        return e instanceof CallNotPermittedException;
    }
}
