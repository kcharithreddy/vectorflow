package vectorflow;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import static io.gatling.javaapi.core.CoreDsl.*;
import static io.gatling.javaapi.http.HttpDsl.*;

/**
 * A realistic mix against a running VectorFlow: people sign in, ask streamed questions,
 * search and browse their documents, with think time in between.
 *
 * <pre>
 *   mvn gatling:test -DbaseUrl=http://localhost:8080 -Dusers=200 -Dminutes=3
 * </pre>
 *
 * The gateway's per-user limits (30 questions a minute) would stop a load test that reuses
 * a few accounts, so run the target with RATE_LIMIT_ENABLED=false.
 */
public class ChatSimulation extends Simulation {

    static final String BASE_URL = System.getProperty("baseUrl", "http://localhost:8080");
    static final int USERS = Integer.getInteger("users", 100);
    static final int MINUTES = Integer.getInteger("minutes", 2);
    static final String PASSWORD = System.getProperty("password", "editor123");
    static final String EMAIL = System.getProperty("email", "editor@vectorflow.dev");

    static final List<String> QUESTIONS = List.of(
            "What is a Kubernetes pod?",
            "How many vacation days do employees get?",
            "How do I rotate the database password?",
            "What does PgBouncer do?",
            "Summarize the onboarding checklist",
            "Which ports does the gateway use?");

    static final Iterator<Map<String, Object>> QUESTION_FEED = Stream.generate(() -> Map.<String, Object>of(
            "question", QUESTIONS.get(ThreadLocalRandom.current().nextInt(QUESTIONS.size())))).iterator();

    HttpProtocolBuilder protocol = http.baseUrl(BASE_URL)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .userAgentHeader("vectorflow-loadtest");

    static String gql(String query) {
        return "{\"query\":\"" + query.replace("\"", "\\\"") + "\"}";
    }

    ChainBuilder signIn = exec(http("sign in").post("/graphql")
            .body(StringBody(gql("mutation{ login(input:{email:\"" + EMAIL + "\",password:\"" + PASSWORD + "\"}){ token } }")))
            .check(jsonPath("$.data.login.token").saveAs("token")));

    ChainBuilder ask = feed(QUESTION_FEED).exec(http("ask (streamed answer)").post("/api/ask/stream")
            .header("Authorization", "Bearer #{token}")
            .header("Accept", "text/event-stream")
            .body(StringBody("{\"question\":\"#{question}\",\"mode\":\"auto\"}"))
            .check(status().is(200), substring("event:done")));

    ChainBuilder search = feed(QUESTION_FEED).exec(http("search").post("/graphql")
            .header("Authorization", "Bearer #{token}")
            .body(StringBody("{\"query\":\"query($q:String!){ search(query:$q, limit:5){ totalCount results{ title score } } }\","
                    + "\"variables\":{\"q\":\"#{question}\"}}"))
            .check(jsonPath("$.data.search.totalCount").exists()));

    ChainBuilder browse = exec(http("list documents").post("/graphql")
            .header("Authorization", "Bearer #{token}")
            .body(StringBody(gql("{ documents(page:1,pageSize:20){ totalCount items{ id title status } } }")))
            .check(jsonPath("$.data.documents.totalCount").exists()))
            .exec(http("list conversations").post("/graphql")
                    .header("Authorization", "Bearer #{token}")
                    .body(StringBody(gql("{ conversations(limit:30){ id title } }")))
                    .check(jsonPath("$.data.conversations").exists()));

    ScenarioBuilder chat = scenario("Ask, search and browse")
            .exec(signIn)
            .during(Duration.ofMinutes(MINUTES)).on(
                    exec(browse).pause(1, 3)
                            .exec(ask).pause(2, 6)
                            .exec(search).pause(1, 3));

    {
        setUp(chat.injectOpen(rampUsers(USERS).during(Duration.ofSeconds(30))))
                .protocols(protocol)
                .assertions(
                        global().failedRequests().percent().lt(1.0),
                        details("list documents").responseTime().percentile(95.0).lt(500),
                        details("search").responseTime().percentile(95.0).lt(1000));
    }
}
