package com.vectorflow.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The gateway as it runs in production: real PostgreSQL (schema from scripts/init-db.sql,
 * then the Flyway migrations), real Redis (caches, rate limits, lockouts), real HTTP,
 * JWT filter and GraphQL. Only the AI service is replaced, by a small in-process server
 * that streams a canned answer.
 *
 * <p>Needs Docker; skipped when Docker isn't available. Run with {@code mvn verify}.
 */
@Testcontainers(disabledWithoutDocker = true)
@AutoConfigureObservability  // tests turn off metrics export and tracing unless asked
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.python-service.api-key=it-key",
        "app.rate-limit.login-failures-per-15-min=3",
})
class GatewayIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine")
            .withCopyFileToContainer(MountableFile.forHostPath("../scripts/init-db.sql"), "/docker-entrypoint-initdb.d/init-db.sql");

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static final ObjectMapper JSON = new ObjectMapper();
    static final HttpServer AI_SERVICE = startAiService();

    @DynamicPropertySource
    static void aiService(DynamicPropertyRegistry registry) {
        registry.add("app.python-service.url", () -> "http://127.0.0.1:" + AI_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopAiService() {
        AI_SERVICE.stop(0);
    }

    @Autowired
    TestRestTemplate http;

    @Autowired
    JdbcTemplate jdbc;

    // ------------------------------------------------------------------------------------

    @Test
    void theSeedSchemaIsMigratedToTheLatestVersionAndMatchesTheEntities() {
        // The context only starts if Hibernate's "validate" accepts the migrated schema.
        Integer latest = jdbc.queryForObject(
                "SELECT max(CAST(version AS INTEGER)) FROM flyway_schema_history WHERE success", Integer.class);
        assertThat(latest).isGreaterThanOrEqualTo(6);
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name = 'users'", String.class))
                .contains("password_changed_at", "last_login_at");
    }

    @Test
    void registerSignInAndReadYourProfile() {
        String email = unique("new");
        JsonNode registered = graphql(null, "mutation($e:String!,$p:String!){ register(input:{email:$e,password:$p}){ token user{ email role } } }",
                Map.of("e", email, "p", "first-pass-1"));
        assertThat(registered.at("/data/register/user/role").asText()).isEqualTo("VIEWER");

        String token = login(email, "first-pass-1");
        assertThat(graphql(token, "{ me { email } }", Map.of()).at("/data/me/email").asText()).isEqualTo(email);
        assertThat(jdbc.queryForObject("SELECT last_login_at IS NOT NULL FROM users WHERE email = ?", Boolean.class, email)).isTrue();
    }

    @Test
    void changingThePasswordSignsOutOtherSessions() throws Exception {
        String email = unique("change");
        String oldToken = graphql(null, "mutation($e:String!,$p:String!){ register(input:{email:$e,password:$p}){ token } }",
                Map.of("e", email, "p", "first-pass-1")).at("/data/register/token").asText();
        Thread.sleep(1100); // token times have one-second precision

        JsonNode changed = graphql(oldToken, "mutation{ changePassword(currentPassword:\"first-pass-1\", newPassword:\"second-pass-2\"){ token } }", Map.of());
        String newToken = changed.at("/data/changePassword/token").asText();

        assertThat(graphql(newToken, "{ me { email } }", Map.of()).at("/data/me/email").asText()).isEqualTo(email);
        assertThat(graphql(oldToken, "{ me { email } }", Map.of()).at("/data/me").isNull()).isTrue();
        assertThat(login(email, "second-pass-2")).isNotBlank();
    }

    @Test
    void repeatedWrongPasswordsLockTheAccountInRedis() {
        String email = unique("lock");
        graphql(null, "mutation($e:String!,$p:String!){ register(input:{email:$e,password:$p}){ token } }",
                Map.of("e", email, "p", "right-pass-1"));
        for (int i = 0; i < 3; i++) {
            assertThat(loginResponse(email, "wrong-pass-" + i).at("/errors/0/message").asText()).contains("Invalid");
        }
        // Even the right password is refused now, until the lockout expires.
        assertThat(loginResponse(email, "right-pass-1").at("/errors/0/message").asText()).contains("Too many failed sign-in attempts");
    }

    @Test
    void aStreamedAnswerIsRelayedTracedAndSavedInTheHistory() {
        String token = login("admin@vectorflow.dev", "admin123");
        HttpHeaders headers = auth(token);
        headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM));
        ResponseEntity<String> stream = http.exchange("/api/ask/stream", HttpMethod.POST,
                new HttpEntity<>(Map.of("question", "What is a pod?", "mode", "documents"), headers), String.class);

        assertThat(stream.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(stream.getBody()).contains("event:conversation").contains("A pod runs ").contains("containers [1].").contains("event:done");
        assertThat(stream.getHeaders().getFirst("X-Trace-Id")).matches("[0-9a-f]{32}");
        String conversationId = stream.getBody().replaceAll("(?s).*\"id\":\"([0-9a-f-]{36})\".*", "$1");

        // The answer is stored when the stream ends.
        await().untilAsserted(() -> {
            JsonNode conv = graphql(token, "query($id:ID!){ conversation(id:$id){ messages{ role content answerType model } } }",
                    Map.of("id", conversationId)).at("/data/conversation/messages");
            assertThat(conv).hasSize(2);
            assertThat(conv.get(0).path("content").asText()).isEqualTo("What is a pod?");
            assertThat(conv.get(1).path("content").asText()).isEqualTo("A pod runs containers [1].");
            assertThat(conv.get(1).path("answerType").asText()).isEqualTo("documents");
        });

        String metrics = http.getForObject("/actuator/prometheus", String.class);
        assertThat(metrics).contains("vectorflow_answers_total{").contains("outcome=\"completed\"")
                .contains("vectorflow_answer_first_token_seconds_bucket");
    }

    @Test
    void anUploadReturnsAtOnceAndIsEmbeddedInTheBackground() {
        String token = login("editor@vectorflow.dev", "editor123");

        ResponseEntity<JsonNode> upload = upload(token, "k8s-notes.txt", "Pods run containers.");

        assertThat(upload.getStatusCode().value()).isEqualTo(202);
        assertThat(upload.getBody().path("status").asText()).isEqualTo("PROCESSING");
        String id = upload.getBody().path("documentId").asText();
        await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() -> {
            JsonNode doc = document(token, id);
            assertThat(doc.path("status").asText()).isEqualTo("COMPLETED");
            assertThat(doc.path("chunkCount").asInt()).isEqualTo(2);
            assertThat(doc.path("title").asText()).isEqualTo("k8s notes");
        });
    }

    @Test
    void aDocumentThatCannotBeEmbeddedIsMarkedFailedWithTheReason() {
        String token = login("editor@vectorflow.dev", "editor123");

        String id = upload(token, "broken.txt", "FAIL").getBody().path("documentId").asText();

        await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() -> {
            JsonNode doc = document(token, id);
            assertThat(doc.path("status").asText()).isEqualTo("FAILED");
            assertThat(doc.path("statusMessage").asText()).isEqualTo("Could not embed this document");
        });
    }

    @Test
    void adminsSeeEveryAccountWithActivityCounts() {
        String admin = login("admin@vectorflow.dev", "admin123");
        JsonNode users = graphql(admin, "{ users { email role documentCount conversationCount lastLoginAt } }", Map.of()).at("/data/users");
        assertThat(users.findValuesAsText("email")).contains("admin@vectorflow.dev", "editor@vectorflow.dev");

        String editor = login("editor@vectorflow.dev", "editor123");
        assertThat(graphql(editor, "{ users { email } }", Map.of()).at("/errors/0/extensions/classification").asText()).isEqualTo("FORBIDDEN");
    }

    @Test
    void metricsAreScrapableButNotTheOtherActuatorEndpoints() {
        assertThat(http.getForEntity("/actuator/prometheus", String.class).getStatusCode().value()).isEqualTo(200);
        assertThat(http.getForEntity("/actuator/env", String.class).getStatusCode().value()).isIn(401, 403, 404);
    }

    // ------------------------------------------------------------------------------------

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private String login(String email, String password) {
        JsonNode r = loginResponse(email, password);
        assertThat(r.path("errors").isMissingNode()).as("login errors: %s", r.path("errors")).isTrue();
        return r.at("/data/login/token").asText();
    }

    private JsonNode loginResponse(String email, String password) {
        return graphql(null, "mutation($e:String!,$p:String!){ login(input:{email:$e,password:$p}){ token } }",
                Map.of("e", email, "p", password));
    }

    private JsonNode graphql(String token, String query, Map<String, Object> variables) {
        HttpHeaders headers = auth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = http.postForObject("/graphql", new HttpEntity<>(Map.of("query", query, "variables", variables), headers), String.class);
        try {
            return JSON.readTree(body);
        } catch (IOException e) {
            throw new AssertionError("Not JSON: " + body, e);
        }
    }

    private ResponseEntity<JsonNode> upload(String token, String filename, String content) {
        var form = new org.springframework.util.LinkedMultiValueMap<String, Object>();
        form.add("file", new org.springframework.core.io.ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        HttpHeaders headers = auth(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        return http.postForEntity("/api/documents/upload", new HttpEntity<>(form, headers), JsonNode.class);
    }

    private JsonNode document(String token, String id) {
        JsonNode items = graphql(token, "{ documents(page:1,pageSize:100){ items{ id title status statusMessage chunkCount } } }", Map.of())
                .at("/data/documents/items");
        for (JsonNode item : items) {
            if (id.equals(item.path("id").asText())) {
                return item;
            }
        }
        throw new AssertionError("Document " + id + " is not listed: " + items);
    }

    private static HttpHeaders auth(String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return headers;
    }

    /** Stand-in for the FastAPI service: health, models and one streamed answer. */
    private static HttpServer startAiService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (!"/health".equals(path) && !"it-key".equals(exchange.getRequestHeaders().getFirst("X-Internal-API-Key"))) {
                    respond(exchange, 401, "application/json", "{\"detail\":\"Invalid internal API key\"}");
                } else if ("/health".equals(path)) {
                    respond(exchange, 200, "application/json", "{\"status\":\"healthy\",\"qdrant_connected\":true,\"openai_configured\":true}");
                } else if ("/api/models".equals(path)) {
                    respond(exchange, 200, "application/json",
                            "{\"models\":[\"gpt-4o-mini\"],\"default_model\":\"gpt-4o-mini\",\"modes\":[\"auto\",\"documents\",\"general\"],\"hybrid_search\":true}");
                } else if ("/api/extract".equals(path)) {
                    // The multipart body holds the file's bytes; echo them back as the "extracted" text.
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    String text = body.contains("FAIL") ? "FAIL please" : "Pods run containers.";
                    respond(exchange, 200, "application/json", JSON.writeValueAsString(Map.of(
                            "filename", "notes.txt", "file_type", "txt", "text", text, "characters", text.length())));
                } else if ("/api/ingest".equals(path)) {
                    JsonNode request = JSON.readTree(exchange.getRequestBody());
                    sleep(300);  // embedding takes a while: the upload must not wait for it
                    boolean fail = request.path("content").asText().contains("FAIL");
                    respond(exchange, 200, "application/json", JSON.writeValueAsString(Map.of(
                            "document_id", request.path("document_id").asText(),
                            "title", request.path("title").asText(),
                            "chunk_count", fail ? 0 : 2,
                            "status", fail ? "failed" : "completed",
                            "message", fail ? "Could not embed this document" : "ok")));
                } else if ("/api/ask/stream".equals(path)) {
                    exchange.getRequestBody().readAllBytes();
                    respond(exchange, 200, "text/event-stream", String.join("",
                            "event: sources\ndata: {\"sources\": [{\"document_id\": \"d1\", \"title\": \"K8s\", \"snippet\": \"Pods\", \"relevance\": 0.8}]}\n\n",
                            "event: delta\ndata: {\"text\": \"A pod runs \"}\n\n",
                            "event: delta\ndata: {\"text\": \"containers [1].\"}\n\n",
                            "event: done\ndata: {\"confidence\": 0.9, \"answer_type\": \"documents\", \"model\": \"gpt-4o-mini\",",
                            " \"sources\": [{\"document_id\": \"d1\", \"title\": \"K8s\", \"snippet\": \"Pods\", \"relevance\": 0.8}]}\n\n"));
                } else {
                    respond(exchange, 404, "application/json", "{\"detail\":\"Not found\"}");
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void respond(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
