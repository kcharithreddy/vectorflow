# Putting VectorFlow online

One script sets everything up: `deploy/setup.sh`. It asks a few questions, writes a private `.env` with freshly generated secrets, and starts the production stack (`docker-compose.yml` + `docker-compose.prod.yml`).

```
             Internet (HTTPS)
                    │
   ┌────────────────┴────────────────┐
   │ Caddy  (your domain, ports 443) │   or   Cloudflare Tunnel (no open ports)
   └────────────────┬────────────────┘
                    │  private Docker network: nothing below is reachable from outside
              nginx (web app + API proxy, rate limits, security headers)
                    │
         gateway (Spring Boot) ── PostgreSQL, Redis
                    │
         AI service (FastAPI) ── Qdrant ── OpenAI
```

## Choose how people reach it

| | What you need | Address | Good for |
|---|---|---|---|
| **1. Your own domain** | A server with a public IP, and a domain whose DNS points to it | `https://vectorflow.example.com` | A permanent site |
| **2. Quick link** | Any computer with Docker, even your laptop | Random `https://<words>.trycloudflare.com`, new on every restart | Showing it to someone today |
| **3. Cloudflare Tunnel** | A domain on Cloudflare (free plan) and a tunnel token | Your hostname | A permanent site with no open ports, or from home |

With option 2 or 3 the computer must stay on and connected for the site to work.

## What the production setup changes

- **Only the front door is reachable.** The database, Redis, Qdrant, the gateway and the AI service have no ports on the machine.
- **Strict security.** The services refuse to start with the default secrets. `setup.sh` generates `JWT_SECRET`, `INTERNAL_API_KEY` and a database password.
- **No demo accounts.** `admin@vectorflow.dev` / `admin123` and `editor@vectorflow.dev` / `editor123` are locked at startup. Instead, the admin account you choose is created (`ADMIN_EMAIL` / `ADMIN_PASSWORD`). The sign-in page hides the demo shortcuts.
- **Sign-ups are off by default.** Every account can ask questions on your OpenAI bill. You can allow them when you run `setup.sh`, or let only the admin create accounts.
- **HTTPS everywhere.** Caddy gets and renews a Let's Encrypt certificate and sends HSTS; Cloudflare handles it for tunnels.
- **GraphiQL and schema introspection are off.**
- **Logs rotate** (5 × 10 MB per service), so they can't fill the disk.

## Option 1: your own domain on a server

**1. Get a server.** Any Linux VPS with Docker works, for example Hetzner, DigitalOcean, AWS Lightsail or Oracle Cloud's free tier. Use at least **2 vCPUs and 4 GB of RAM**; 2 GB works with swap. Ubuntu 24.04 is a good choice.

**2. Point your domain at it.** At your DNS provider, add an `A` record for the name you want (e.g. `vectorflow`) with the server's public IP. Check it with `ping vectorflow.example.com`.

**3. Open ports 80 and 443** in the provider's firewall (on Oracle Cloud, also in the VCN security list). If `ufw` is on:

```bash
sudo ufw allow 80,443/tcp
```

**4. Install and run:**

```bash
git clone https://github.com/kcharithreddy/vectorflow.git
```
```bash
cd vectorflow
```
```bash
bash deploy/setup.sh
```

Choose **1**, enter the domain, your admin email and password, and your OpenAI key (the key and passwords are not shown while you type). The first build takes a few minutes. Open `https://your-domain` and sign in.

## Option 2: a quick public link from your laptop

In your VectorFlow folder:

```bash
bash deploy/setup.sh
```

Choose **2**. The script prints an address like `https://calm-river-example.trycloudflare.com`. Anyone can open it while your laptop is on. The address changes whenever the tunnel restarts; to see the current one:

```bash
docker compose logs tunnel | grep trycloudflare.com
```

Your existing documents and chats are kept. If your `.env` already has your OpenAI key, the script reuses it. Note that the demo accounts are locked from now on; sign in with the admin account you choose. To go back to the local setup, see [Going back to local](#going-back-to-local).

## Option 3: Cloudflare Tunnel with your own hostname

1. Add your domain to Cloudflare (the free plan is enough).
2. In the Cloudflare dashboard: **Zero Trust → Networks → Tunnels → Create a tunnel** (type *Cloudflared*). Copy the token from the install command it shows.
3. In the tunnel's **Public Hostname** tab, add your hostname, e.g. `vectorflow.example.com`, with service **HTTP** and URL `frontend:80`.
4. Run `bash deploy/setup.sh`, choose **3**, and paste the token.

## Everyday commands

`setup.sh` writes `COMPOSE_FILE` and `COMPOSE_PROFILES` into `.env`, so plain `docker compose` commands use the production setup:

```bash
docker compose ps
```
```bash
docker compose logs -f gateway python-service
```

**Update to the latest version:**

```bash
git pull && docker compose up -d --build
```

**Change settings** (admin password, sign-ups, domain, front door): run `bash deploy/setup.sh` again. Existing secrets are kept, so data and logins keep working. Changing `ADMIN_PASSWORD` resets the admin's password at the next start.

**Add people:** sign in as the admin and open **Users** (top right). *Add user* creates an account with the role you pick and shows a temporary password once; send it to them, and they can change it under their name at the bottom left (**Account settings**). The same page changes roles, resets forgotten passwords and removes accounts. With sign-ups off, this is the only way in.

## Monitoring

Add the monitoring overlay to `COMPOSE_FILE` in `.env` (keep what `setup.sh` wrote and append it):

```
COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml:docker-compose.monitoring.yml
GRAFANA_ADMIN_PASSWORD=choose-a-strong-one
```

Then start it:

```bash
docker compose up -d
```

Prometheus, Grafana and Jaeger listen only on the server itself, never on the internet. Open them from your laptop through an SSH tunnel:

```bash
ssh -L 3001:127.0.0.1:3001 -L 16686:127.0.0.1:16686 -L 9090:127.0.0.1:9090 you@your-server
```

While the tunnel is open: Grafana at http://127.0.0.1:3001 (the *VectorFlow overview* dashboard opens first; sign in as `admin` to edit), Jaeger at http://127.0.0.1:16686 and Prometheus at http://127.0.0.1:9090 (alert rules under *Alerts*). On a busy server, set `TRACING_SAMPLING_PROBABILITY=0.1` to trace one request in ten.

Every response from the gateway carries an `X-Trace-Id` header, and the same id is in both services' log lines and in Jaeger, so `docker compose logs gateway python-service | grep <trace id>` shows everything that happened for one request.

## Backups

```bash
bash deploy/backup.sh
```

This writes `backups/vectorflow-<date>.tar.gz` with a PostgreSQL dump (users, documents, chats) and a Qdrant snapshot (the search index). Copy it somewhere other than the server. To run it every night at 03:15, add this with `crontab -e`:

```
15 3 * * * cd /path/to/vectorflow && bash deploy/backup.sh >> backups/backup.log 2>&1
```

**Restore** onto a running stack:

```bash
mkdir -p restore && tar -xzf backups/vectorflow-<date>.tar.gz -C restore
```
```bash
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < restore/postgres.sql
```
```bash
docker compose cp restore/qdrant-documents.snapshot qdrant:/qdrant/snapshots/restore.snapshot
```
```bash
docker compose exec -T python-service python -c "import urllib.request,json; r=urllib.request.Request('http://qdrant:6333/collections/documents/snapshots/recover', data=json.dumps({'location':'file:///qdrant/snapshots/restore.snapshot'}).encode(), headers={'Content-Type':'application/json'}, method='PUT'); print(urllib.request.urlopen(r).read().decode())"
```

## Costs and limits

- **OpenAI:** set a monthly budget in the OpenAI dashboard (Settings → Limits). Each user is limited to `RATE_LIMIT_ASK_PER_MINUTE` questions per minute (default 30) and `RATE_LIMIT_UPLOADS_PER_HOUR` uploads per hour (default 60). nginx also limits each visitor to 10 API requests per second.
- **Server:** a 4 GB VPS handles a small team comfortably. Qdrant and PostgreSQL data live in Docker volumes (`docker volume ls`).

## Troubleshooting

| Symptom | What to check |
|---|---|
| `setup.sh` says the services didn't become healthy | `docker compose logs gateway python-service`. A line starting with `SECURITY_STRICT is on:` names the setting to fix. |
| `ADMIN_PASSWORD is not strong enough` | Use 8+ characters with a letter and a number, not a common password, and not containing your email name. Run `setup.sh` again. |
| The browser can't reach the domain | DNS: `dig +short your-domain` must show the server IP. Firewall: ports 80 and 443 open. Caddy: `docker compose logs caddy`. |
| Certificate errors right after setup | Caddy requests the certificate on the first visit; wait a minute and reload. |
| Quick link stopped working | The tunnel restarted and got a new address: `docker compose logs tunnel`. |
| Answers fail | The OpenAI key or budget: `docker compose logs python-service`. |

## Going back to local

To run the local setup again (demo accounts, ports on 127.0.0.1), restore your previous settings. `setup.sh` saved them as `.env.backup-<date>`:

```bash
docker compose down
```
```bash
cp .env.backup-<date> .env && docker compose up -d
```

The demo accounts stay locked after production mode. To get them back for local use, reset their passwords:

```bash
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < scripts/reset-demo-accounts.sql
```
