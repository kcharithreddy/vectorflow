package com.vectorflow.service;

import com.sun.net.httpserver.HttpServer;
import com.vectorflow.exception.GatewayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exercises the real HTTP client against a tiny in-process server. */
class PythonServiceClientTest {

    private HttpServer server;
    private final AtomicReference<String> seenKey = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String body = "{}";
    private volatile String contentType = "application/json";
    private final AtomicReference<String> seenContentType = new AtomicReference<>();
    private final AtomicReference<String> seenBody = new AtomicReference<>();
    private final AtomicInteger hits = new AtomicInteger();
    /** The first N requests answer 503. */
    private volatile int failFirst = 0;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seenKey.set(exchange.getRequestHeaders().getFirst(PythonServiceClient.INTERNAL_API_KEY_HEADER));
            seenContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            seenBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            boolean failing = hits.incrementAndGet() <= failFirst;
            byte[] bytes = (failing ? "{\"detail\":\"overloaded\"}" : body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", failing ? "application/json" : contentType);
            exchange.sendResponseHeaders(failing ? 503 : status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private PythonServiceClient client(String key) {
        return client(key, resilience(10));
    }

    private PythonServiceClient client(String key, AiServiceResilience resilience) {
        return new PythonServiceClient(WebClient.builder(),
                "http://127.0.0.1:" + server.getAddress().getPort(), key,
                Duration.ofSeconds(2), Duration.ofSeconds(5), false, resilience);
    }

    /** Opens after {@code minimumCalls} calls with >= 50% outages; 1 ms retry backoff. */
    static AiServiceResilience resilience(int minimumCalls) {
        return new AiServiceResilience(new SimpleMeterRegistry(), 50, 10, minimumCalls,
                Duration.ofSeconds(30), 3, Duration.ofMillis(1));
    }

    @Test
    void sendsInternalApiKeyAndParsesSearch() {
        body = "{\"results\":[{\"id\":\"1\",\"document_id\":\"d\",\"title\":\"T\",\"snippet\":\"s\",\"score\":0.9,"
                + "\"metadata\":{\"category\":\"c\"}}],\"total_count\":1,\"query\":\"q\"}";
        var result = client("k3y").search("q", 5, null, null);
        assertThat(seenKey.get()).isEqualTo("k3y");
        assertThat(result.results()).hasSize(1);
        assertThat(result.results().get(0).document_id()).isEqualTo("d");
    }

    @Test
    void mapsValidationErrorsToBadRequestWithFieldName() {
        status = 422;
        body = "{\"detail\":[{\"loc\":[\"body\",\"query\"],\"msg\":\"Value error, query must not be blank\"}]}";
        assertThatThrownBy(() -> client("").search(" ", 5, null, null))
                .isInstanceOfSatisfying(GatewayException.class, e -> {
                    assertThat(e.getErrorType()).isEqualTo(ErrorType.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("query").contains("must not be blank");
                });
    }

    @Test
    void upstreamErrorsCarryServiceDetail() {
        status = 502;
        body = "{\"detail\":\"OpenAI authentication failed - check OPENAI_API_KEY\"}";
        assertThatThrownBy(() -> client("").ask("q", 3, null))
                .isInstanceOfSatisfying(GatewayException.class, e -> {
                    assertThat(e.getErrorType()).isEqualTo(ErrorType.INTERNAL_ERROR);
                    assertThat(e.getMessage()).contains("OPENAI_API_KEY");
                });
    }

    @Test
    void deleteReturnsFalseOn404() {
        status = 404;
        body = "{\"detail\":\"Document not found: x\"}";
        assertThat(client("").deleteDocument("x")).isFalse();
        status = 200;
        body = "{\"message\":\"ok\"}";
        assertThat(client("").deleteDocument("x")).isTrue();
    }

    @Test
    void extractSendsMultipartFileAndParsesResult() {
        body = "{\"filename\":\"guide.pdf\",\"file_type\":\"pdf\",\"text\":\"Hello\",\"characters\":5,\"pages\":2}";
        var result = client("k").extractText("guide.pdf", "%PDF-bytes".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(seenContentType.get()).startsWith("multipart/form-data");
        assertThat(seenBody.get()).contains("filename=\"guide.pdf\"").contains("%PDF-bytes");
        assertThat(result.text()).isEqualTo("Hello");
        assertThat(result.pages()).isEqualTo(2);
    }

    @Test
    void extractRejectionBecomesBadRequest() {
        status = 400;
        body = "{\"detail\":\"No readable text found in 'scan.pdf'. It may be a scanned PDF\"}";
        assertThatThrownBy(() -> client("").extractText("scan.pdf", new byte[]{1}))
                .isInstanceOfSatisfying(GatewayException.class, e -> {
                    assertThat(e.getErrorType()).isEqualTo(ErrorType.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("scanned");
                });
    }

    @Test
    void askStreamRelaysServerSentEvents() {
        body = "event: sources\ndata: {\"sources\": []}\n\n"
                + "event: delta\ndata: {\"text\": \"Hi\"}\n\n"
                + "event: done\ndata: {\"confidence\": 0.9, \"sources\": []}\n\n";
        contentType = "text/event-stream";
        var events = client("k").askStream("q", 3, null, null).collectList().block();
        assertThat(events).extracting(e -> e.event()).containsExactly("sources", "delta", "done");
        assertThat(events.get(1).data()).isEqualTo("{\"text\": \"Hi\"}");
        assertThat(seenKey.get()).isEqualTo("k");
    }

    @Test
    void askStreamForwardsModeAndModel() {
        body = "event: done\ndata: {\"confidence\": 0.9, \"sources\": []}\n\n";
        contentType = "text/event-stream";
        client("k").askStream("q", 3, null, null, "general", "gpt-4o").collectList().block();
        assertThat(seenBody.get()).contains("\"mode\":\"general\"").contains("\"model\":\"gpt-4o\"");
        client("k").askStream("q", 3, null, null).collectList().block();
        assertThat(seenBody.get()).doesNotContain("mode").doesNotContain("model");
    }

    @Test
    void getDocumentReturnsChunksOrEmptyWhenUnknown() {
        body = "{\"document_id\":\"d\",\"title\":\"T\",\"total_chunks\":2,\"chunks\":["
                + "{\"chunk_id\":\"c0\",\"chunk_index\":0,\"text\":\"first\",\"created_at\":\"x\",\"metadata\":{\"category\":\"ops\"}},"
                + "{\"chunk_id\":\"c1\",\"chunk_index\":1,\"text\":\"second\",\"created_at\":\"x\",\"metadata\":{}}]}";
        var doc = client("k").getDocument("d").orElseThrow();
        assertThat(doc.title()).isEqualTo("T");
        assertThat(doc.chunks()).extracting(VectorSearchService.ChunkDto::text).containsExactly("first", "second");
        assertThat(doc.chunks().get(0).metadata()).containsEntry("category", "ops");
        status = 404;
        body = "{\"detail\":\"Document not found\"}";
        assertThat(client("k").getDocument("d")).isEmpty();
    }

    @Test
    void chatOptionsComeFromTheModelsEndpoint() {
        body = "{\"models\":[\"gpt-4o-mini\",\"gpt-4o\"],\"default_model\":\"gpt-4o-mini\"}";
        assertThat(client("k").chatOptions()).containsEntry("default_model", "gpt-4o-mini");
        status = 500;
        assertThatThrownBy(() -> client("k").chatOptions()).hasMessageContaining("unavailable");
    }

    @Test
    void askStreamTurnsHttpErrorsIntoErrorEvent() {
        status = 422;
        body = "{\"detail\":[{\"loc\":[\"body\",\"question\"],\"msg\":\"too long\"}]}";
        var events = client("").askStream("q", 3, null, null).collectList().block();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).event()).isEqualTo("error");
        assertThat(events.get(0).data()).contains("Invalid question: too long");
    }

    @Test
    void strictModeRequiresARealInternalKey() {
        for (String key : new String[]{"", "change-me-internal-api-key"}) {
            assertThatThrownBy(() -> new PythonServiceClient(WebClient.builder(), "http://x", key,
                    Duration.ofSeconds(1), Duration.ofSeconds(1), true, resilience(10))).hasMessageContaining("INTERNAL_API_KEY");
        }
        new PythonServiceClient(WebClient.builder(), "http://x", "a-real-random-key", Duration.ofSeconds(1), Duration.ofSeconds(1), true,
                resilience(10));
    }

    @Test
    void unreachableServiceGivesFriendlyError() {
        PythonServiceClient c = new PythonServiceClient(WebClient.builder(), "http://127.0.0.1:1", "",
                Duration.ofSeconds(1), Duration.ofSeconds(1), false, resilience(10));
        assertThatThrownBy(() -> c.search("q", 5, null, null)).hasMessageContaining("unavailable");
        var events = c.askStream("q", 3, null, null).collectList().block();
        assertThat(events.get(0).data()).contains("unavailable");
        assertThat(c.healthCheck()).isFalse();
    }

    @Test
    void idempotentReadsAreRetriedWhenTheServiceIsBriefly503() {
        failFirst = 2;
        body = "{\"results\":[],\"total_count\":0,\"query\":\"q\"}";

        var result = client("k").search("q", 5, null, null);

        assertThat(result.total_count()).isZero();
        assertThat(hits.get()).isEqualTo(3);
    }

    @Test
    void ingestionAndAnswersAreNeverRetriedBecauseTheyCostTokens() {
        failFirst = 100;
        PythonServiceClient c = client("k");

        assertThatThrownBy(() -> c.ingest("d", "T", "text", null)).isInstanceOf(GatewayException.class);
        assertThat(hits.get()).isEqualTo(1);
        assertThatThrownBy(() -> c.ask("q", 3, null)).isInstanceOf(GatewayException.class);
        assertThat(hits.get()).isEqualTo(2);
    }

    @Test
    void afterRepeatedOutagesTheBreakerOpensAndCallsFailFastWith503() {
        failFirst = 100;
        AiServiceResilience resilience = resilience(4);
        PythonServiceClient c = client("k", resilience);

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> c.ingest("d", "T", "text", null)).isInstanceOf(GatewayException.class);
        }
        assertThat(resilience.state()).isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN);
        int before = hits.get();

        assertThatThrownBy(() -> c.search("q", 5, null, null))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.isUnavailable()).isTrue())
                .hasMessage(PythonServiceClient.OPEN_CIRCUIT_MESSAGE);
        var events = c.askStream("q", 3, null, null).collectList().block();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).event()).isEqualTo("error");
        assertThat(events.get(0).data()).contains("temporarily unavailable");
        assertThat(hits.get()).as("no request reaches the service while open").isEqualTo(before);
    }

    @Test
    void clientErrorsNeverOpenTheBreaker() {
        status = 422;
        body = "{\"detail\":[{\"loc\":[\"body\",\"query\"],\"msg\":\"too long\"}]}";
        AiServiceResilience resilience = resilience(4);
        PythonServiceClient c = client("k", resilience);

        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(() -> c.search("q", 5, null, null)).hasMessageContaining("Invalid query");
        }
        assertThat(resilience.state()).isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.CLOSED);
        assertThat(hits.get()).as("4xx is not retried").isEqualTo(6);
    }
}
