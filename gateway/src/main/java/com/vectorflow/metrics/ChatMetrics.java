package com.vectorflow.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Set;

/**
 * Product metrics for chat answers, exported at {@code /actuator/prometheus}.
 *
 * <ul>
 *   <li>{@code vectorflow_answers_total{mode, answer_type, model, outcome}}: answers by how they ended
 *       ({@code completed}, {@code stopped} by the user, {@code error})</li>
 *   <li>{@code vectorflow_answer_duration_seconds}: question to last token</li>
 *   <li>{@code vectorflow_answer_first_token_seconds}: question to first token, what the user feels as speed</li>
 *   <li>{@code vectorflow_feedback_total{rating}}: thumbs up / down</li>
 * </ul>
 *
 * Tag values come from small fixed sets (the model is checked against the AI service's
 * allowlist), so the number of time series stays bounded.
 */
@Component
public class ChatMetrics {

    public static final String COMPLETED = "completed";
    public static final String STOPPED = "stopped";
    public static final String ERROR = "error";
    private static final Set<String> ANSWER_TYPES = Set.of("documents", "general");

    /** Latency buckets for answers: from snappy to the slowest acceptable streams. */
    static final Duration[] ANSWER_BUCKETS = {
            Duration.ofMillis(250), Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2),
            Duration.ofSeconds(3), Duration.ofSeconds(5), Duration.ofSeconds(8), Duration.ofSeconds(13),
            Duration.ofSeconds(21), Duration.ofSeconds(34), Duration.ofSeconds(60), Duration.ofSeconds(120)};

    private final MeterRegistry registry;

    public ChatMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * @param answerType "documents" or "general"; null when the answer never finished
     * @param firstToken null when no token arrived
     */
    public void answer(String mode, String answerType, String model, String outcome, Duration total, Duration firstToken) {
        String type = answerType != null && ANSWER_TYPES.contains(answerType) ? answerType : "none";
        String modelTag = model == null || model.isBlank() ? "default" : model;
        Counter.builder("vectorflow.answers")
                .description("Chat answers by mode, source, model and outcome")
                .tags("mode", mode, "answer_type", type, "model", modelTag, "outcome", outcome)
                .register(registry)
                .increment();
        if (COMPLETED.equals(outcome)) {
            Timer.builder("vectorflow.answer.duration")
                    .description("Time from question to the complete answer")
                    .tags("mode", mode, "answer_type", type)
                    .serviceLevelObjectives(ANSWER_BUCKETS)
                    .register(registry)
                    .record(total);
        }
        if (firstToken != null) {
            Timer.builder("vectorflow.answer.first_token")
                    .description("Time from question to the first streamed token")
                    .tags("mode", mode)
                    .serviceLevelObjectives(ANSWER_BUCKETS)
                    .register(registry)
                    .record(firstToken);
        }
    }

    public void feedback(int rating) {
        String tag = rating > 0 ? "helpful" : rating < 0 ? "not_helpful" : "cleared";
        Counter.builder("vectorflow.feedback")
                .description("Answer ratings")
                .tag("rating", tag)
                .register(registry)
                .increment();
    }
}
