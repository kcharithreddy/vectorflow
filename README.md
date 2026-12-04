<div align="center">

# VectorFlow

**A ChatGPT-style assistant for your own documents, built around a Java / Spring Boot API gateway.**

Upload PDFs and Word files, then chat with them. Answers stream in word by word, remember the conversation and cite the exact passages they came from.

[![CI](https://github.com/kcharithreddy/vectorflow/actions/workflows/ci.yml/badge.svg)](https://github.com/kcharithreddy/vectorflow/actions/workflows/ci.yml)
![Java 17](https://img.shields.io/badge/Java-17-orange)
![Spring Boot 3.2](https://img.shields.io/badge/Spring%20Boot-3.2-6db33f)
![GraphQL](https://img.shields.io/badge/API-GraphQL-e10098)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791)
![Python 3.12](https://img.shields.io/badge/Python-3.12-3776ab)
![React 18](https://img.shields.io/badge/React-18-61dafb)
![Tests](https://img.shields.io/badge/tests-198%20passing-brightgreen)

<img src="vectorflow/docs/images/demo.gif" alt="VectorFlow demo: streamed, cited answers and a follow-up question" width="820">

</div>

## Architecture

```
React + TypeScript (nginx)
        │  GraphQL + Server-Sent Events
        ▼
Spring Boot 3 gateway (Java 17)  ── PostgreSQL (Flyway), Redis
  auth · roles · chats · uploads · rate limits · audit log
        │  internal REST (API key)
        ▼
FastAPI AI service (Python)  ── Qdrant vector DB ── OpenAI
  chunking · embeddings · hybrid search · answer generation
```

The **Spring Boot gateway** is the system's backbone: every request from the browser goes through it.

| Area | What the gateway does |
|---|---|
| **API** | Spring for GraphQL schema with queries, mutations and query depth/complexity limits; a streaming REST endpoint that relays answers as Server-Sent Events |
| **Security** | Spring Security with stateless JWT (jjwt), roles read from the database per request, BCrypt, login lockout, token revocation on password change, CORS and security headers |
| **Data** | Spring Data JPA on PostgreSQL with versioned Flyway migrations: users, documents, conversations, messages, feedback |
| **Performance** | Redis for caching and per-user rate limits; non-blocking calls to the AI service with WebClient |
| **Product features** | Conversations and history, document upload (PDF/DOCX/text with file-signature checks), sharing by link, 👍/👎 feedback, admin user management and usage analytics |
| **Quality** | 107 JUnit 5 + Mockito tests, structured audit logging, Actuator health checks, strict production mode that refuses default secrets |

Source: [`vectorflow/gateway`](vectorflow/gateway/src/main/java/com/vectorflow) (`security`, `graphql`, `service`, `web`, `admin`, `ratelimit`, `audit` packages).

## Features

- Three answer modes: from your documents (with citations), general knowledge, or automatic
- Hybrid search (vector similarity + BM25 keyword matching) and a per-question model picker
- Chat with a single document, edit your last question, search your chats
- Admin pages for users (create, roles, password resets) and usage statistics
- One-command deployment with HTTPS (`deploy/setup.sh`), backups and production hardening
- 198 automated tests (107 Java, 91 Python) plus browser end-to-end tests, run by GitHub Actions on every push

<table>
<tr>
<td width="50%"><img src="vectorflow/docs/images/answer-modes.png" alt="Answers labelled by source, with a model picker"></td>
<td width="50%"><img src="vectorflow/docs/images/usage-dashboard.png" alt="Admin usage dashboard"></td>
</tr>
</table>

## Run it

Requires Docker and an OpenAI API key.

```bash
git clone https://github.com/kcharithreddy/vectorflow.git
cd vectorflow/vectorflow
cp env.sample .env      # then set OPENAI_API_KEY
docker compose up -d --build
```

Open http://localhost:3000 and sign in with a demo account.

## Documentation

- **[Full README](vectorflow/README.md)**: data flows, API reference, configuration, design decisions
- **[Deployment guide](vectorflow/docs/DEPLOY.md)**: putting it online with HTTPS
- **[Security](vectorflow/SECURITY.md)**: threat model and protections
