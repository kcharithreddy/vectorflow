# Security

This document describes how VectorFlow protects users, data and the OpenAI bill, and how to
run it safely outside your own machine.

## Defence in depth

```
Internet ──► nginx (only public port) ──► Spring Boot gateway ──► Python AI service ──► Qdrant / OpenAI
             headers, CSP, edge rate     JWT, roles, ownership,   internal API key,
             limits, version hidden      lockout, rate limits,    file-signature checks,
                                         validation, audit log    prompt-injection guard
```

| Layer | Control |
|-------|---------|
| **Network** | Only the web app (port 3000) is published; the gateway, AI service and databases listen on `127.0.0.1` / the Docker network |
| **Edge (nginx)** | Per-IP request limits (10 req/s, bursts allowed) → `429`; security headers on every response; server version hidden |
| **Browser** | `Content-Security-Policy` (self-only scripts, no framing), `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `Permissions-Policy`, `Cross-Origin-Opener-Policy`; CORS allow-list on the gateway |
| **Authentication** | BCrypt password hashes; JWT (HS256, 24 h) with issuer check and unique id; secret must be ≥ 32 bytes; identical errors and timing for unknown emails |
| **Sessions** | Changing or resetting a password revokes every token issued before it; admins hand out generated temporary passwords (~75 bits, shown once, stored only as a hash) and every account change is written to the audit log |
| **Brute force** | Account lockout after 10 failed logins (wrong current passwords count too) in 15 minutes (Redis-backed, shared across instances); 10 registrations per IP per hour |
| **Passwords** | 8–72 characters, at least one letter and one number, common passwords rejected, must not contain the email name |
| **Authorization** | Roles (`VIEWER` / `EDITOR` / `ADMIN`) re-read from the database on every request, so demotion is immediate; editors can only delete their own documents; admins can't remove their own admin role |
| **Cost / abuse** | Per-user limits: 30 questions per minute, 60 uploads per hour (`Retry-After` header on `429`) |
| **API hardening** | GraphQL max query depth (10) and complexity (300); introspection can be disabled; input validation on every field; clean error messages (no stack traces) |
| **Uploads** | 20 MB limit; extension allow-list; **content signature check** (a renamed executable is rejected even with a `.pdf` name); text extracted server-side only, never executed |
| **Service-to-service** | Python service requires `X-Internal-API-Key` (constant-time comparison) |
| **LLM** | Prompt-injection hardening: retrieved text is treated as untrusted data; answers only from sources; relevance threshold |
| **Audit** | A dedicated `AUDIT` log: `LOGIN_SUCCESS`, `LOGIN_FAILURE`, `LOGIN_LOCKED`, `REGISTER`, `ROLE_CHANGE`, `DOCUMENT_INGEST`, `DOCUMENT_DELETE`, `RATE_LIMITED` (values sanitised against log injection) |
| **Monitoring** | Only `/actuator/health` and `/actuator/prometheus` are open on the gateway, and nginx forwards only `/actuator/health`, so metrics are readable on the internal network but not from the internet; metric labels hold no emails or document names; Prometheus, Grafana and Jaeger bind to `127.0.0.1` (reach them over SSH), which CI checks |
| **Availability** | A circuit breaker stops calling a failing AI service (503 with `Retry-After`, no thread pile-up); uploads queue in a bounded pool and get a 503 when it is full instead of exhausting memory; failure reasons shown to users are client-safe (internal errors become a generic message) |
| **Containers** | Non-root users; pinned image versions; health checks |
| **Supply chain** | Dependabot updates for Maven, pip, npm, Docker and GitHub Actions; CI runs all tests on every push |

Rate limiters **fail open**: if Redis is unavailable, requests are allowed and a warning is logged,
so a cache outage never takes the API down.

## Production checklist

The easy way: `bash deploy/setup.sh` (see [docs/DEPLOY.md](docs/DEPLOY.md)) applies all of this for you.
It uses `docker-compose.prod.yml`, which removes every host port except the HTTPS front door
(Caddy or a Cloudflare Tunnel) and sets:

```bash
SECURITY_STRICT=true                       # refuse to start with default secrets or usable demo accounts
JWT_SECRET=$(openssl rand -base64 48)
INTERNAL_API_KEY=$(openssl rand -hex 32)
POSTGRES_PASSWORD=$(openssl rand -hex 24)  # only for a new database
DEMO_ACCOUNTS=false                        # locks admin123 / editor123 at startup
ADMIN_EMAIL=you@example.com                # your own admin account
ADMIN_PASSWORD=...                         # 8+ chars, a letter and a number
ALLOW_REGISTRATION=false                   # unless you want open sign-ups
GRAPHIQL_ENABLED=false
GRAPHQL_INTROSPECTION=false
```

Also:
- Keep `.env` private (`setup.sh` makes it readable only by its owner) and back up with `deploy/backup.sh`.
- Set a monthly budget limit in the OpenAI dashboard.
- Same-site API requests don't need `CORS_ALLOWED_ORIGINS`: nginx drops the Origin header when it matches the site the visitor used. Set it only if another site must call the API.

## Known limitations

- Signing out on one device doesn't revoke that token elsewhere; changing your password does (it revokes all earlier tokens). Roles are re-checked on every request. Short-lived access tokens + refresh tokens would allow single-session revocation.
- No OCR: scanned PDFs are rejected rather than processed.
- No antivirus scanning of uploads (files are only parsed for text, never stored or executed).

## Reporting a vulnerability

Please open a private security advisory on GitHub (**Security → Report a vulnerability**) rather than a public issue.
