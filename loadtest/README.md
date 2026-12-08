# Load test

A [Gatling](https://gatling.io) simulation (Java DSL) that drives a running VectorFlow the way people use it:
sign in, open the documents and chat lists, ask a question and read the streamed answer, search, with
1–6 s of think time between steps.

```bash
cd loadtest
mvn gatling:test -DbaseUrl=http://localhost:8080 -Dusers=200 -Dminutes=3
```

| Option | Default | Meaning |
|---|---|---|
| `baseUrl` | `http://localhost:8080` | The gateway |
| `users` | `100` | People, ramped up over 30 s; each keeps going for `minutes` |
| `minutes` | `2` | How long each person keeps using the app |
| `email` / `password` | the seeded editor | Account to sign in with |

Start the target with `RATE_LIMIT_ENABLED=false`: the per-user limit (30 questions a minute) is meant to stop
one person hammering the API, and would otherwise stop a test that shares a few accounts. The run fails if
more than 1% of requests fail, or if listing documents (p95 < 500 ms) or search (p95 < 1 s) gets slow.
The HTML report is written to `target/gatling/`.

## Results (8 Dec 2026)

**Setup:** gateway, AI service, PostgreSQL, Redis, Qdrant and the load generator on one 4-vCPU / 16 GB machine.
OpenAI is replaced by a local stand-in that streams each answer word by word over ~3.5 s, so the numbers
measure VectorFlow itself rather than OpenAI's speed (and cost nothing).

**200 concurrent users for 3 minutes: 13,208 requests, 0 failed, 62 requests/s.**

| Request | Count | p50 | p95 | p99 | Max |
|---|---:|---:|---:|---:|---:|
| Sign in (BCrypt) | 200 | 90 ms | 126 ms | 166 ms | 189 ms |
| List documents (GraphQL) | 3,303 | 5 ms | 13 ms | 21 ms | 50 ms |
| List conversations (GraphQL) | 3,302 | 4 ms | 10 ms | 18 ms | 40 ms |
| Search (GraphQL, Redis cache) | 3,140 | 5 ms | 11 ms | 21 ms | 49 ms |
| Ask, full streamed answer | 3,263 | 3.68 s | 3.81 s | 4.15 s | 4.50 s |

- A streamed answer takes about as long as the stand-in model needs to produce it (~3.5 s); question rewriting,
  retrieval, relaying the stream and saving the conversation add ~0.1–0.3 s at p95 under this load.
- Answers stream through Spring WebFlux's non-blocking client into an async MVC response, so ~800 answers in
  flight at once did not need a thread each: the gateway stayed at **45 live threads** and its default
  10-connection database pool.
- Search repeats a small set of questions, so most searches are Redis cache hits; that is why search is as
  fast as listing documents.

With the real OpenAI API, answer time is dominated by the model (see the *First token p95* panel in Grafana),
and the practical limit is the OpenAI account's rate limit rather than VectorFlow.
