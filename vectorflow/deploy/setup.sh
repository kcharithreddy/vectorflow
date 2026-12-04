#!/usr/bin/env bash
# VectorFlow - put it online.
#
#   cd vectorflow && bash deploy/setup.sh
#
# Asks a few questions, writes .env (secrets are generated for you), and starts the
# production stack (docker-compose.yml + docker-compose.prod.yml). Safe to run again:
# existing secrets in .env are kept, so the database and logins keep working.
#
# Choose how people reach it:
#   1) Your own domain   - HTTPS on ports 80/443 via Caddy (needs a DNS A record to this server)
#   2) Quick link        - a free random https://....trycloudflare.com address, no domain needed
#   3) Cloudflare Tunnel - your own hostname through Cloudflare, no open ports (needs a token)
set -euo pipefail

cd "$(dirname "$0")/.."
ENV_FILE=.env

bold() { printf '\033[1m%s\033[0m\n' "$*"; }
info() { printf '  %s\n' "$*"; }
fail() { printf '\033[31mError:\033[0m %s\n' "$*" >&2; exit 1; }

# Value of KEY in .env, without surrounding quotes ("" if missing).
current() {
  [ -f "$ENV_FILE" ] || return 0
  sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1 | sed "s/^'\(.*\)'\$/\1/; s/^\"\(.*\)\"\$/\1/"
}

ask() { # ask VAR "Question" [default]
  local answer
  read -r -p "  $2${3:+ [$3]}: " answer
  printf -v "$1" '%s' "${answer:-${3:-}}"
}

ask_secret() { # ask_secret VAR "Question"  (input is not shown)
  local answer
  read -r -s -p "  $2: " answer
  echo
  printf -v "$1" '%s' "$answer"
}

random_hex() { openssl rand -hex "$1"; }

# --- Docker ------------------------------------------------------------------
bold "VectorFlow setup"
if ! command -v docker >/dev/null 2>&1; then
  echo
  info "Docker is not installed."
  ask INSTALL "Install it now with Docker's official script? (y/N)" "n"
  [[ "$INSTALL" =~ ^[Yy] ]] || fail "Install Docker first: https://docs.docker.com/engine/install/"
  curl -fsSL https://get.docker.com | sh
  sudo usermod -aG docker "$USER" || true
  info "Docker installed. If 'docker' says permission denied, log out and back in, then run this again."
fi
docker compose version >/dev/null 2>&1 || fail "Docker Compose v2 is required (the 'docker compose' command)."
DOCKER="docker"
docker info >/dev/null 2>&1 || DOCKER="sudo docker"
command -v openssl >/dev/null 2>&1 || fail "openssl is required to generate secrets (apt install openssl)."

# --- Questions -----------------------------------------------------------------
echo
bold "1. How should people reach VectorFlow?"
info "1) My own domain, e.g. vectorflow.example.com (HTTPS on this server's ports 80/443)"
info "2) A quick public link (random https://....trycloudflare.com, no domain needed)"
info "3) A Cloudflare Tunnel I created, for my own hostname (needs its token)"
DEFAULT_DOOR=1
case "$(current COMPOSE_PROFILES)" in tunnel) DEFAULT_DOOR=2 ;; cloudflare) DEFAULT_DOOR=3 ;; esac
ask DOOR "Choose 1, 2 or 3" "$DEFAULT_DOOR"

DOMAIN=""
TUNNEL_TOKEN="$(current CLOUDFLARE_TUNNEL_TOKEN)"
case "$DOOR" in
  1)
    PROFILE=caddy
    ask DOMAIN "Domain name (its DNS A record must point to this server)" "$(current DOMAIN)"
    [[ "$DOMAIN" =~ ^[A-Za-z0-9.-]+\.[A-Za-z]{2,}$ ]] || fail "'$DOMAIN' doesn't look like a domain name."
    PUBLIC_URL="https://$DOMAIN"
    ;;
  2)
    PROFILE=tunnel
    PUBLIC_URL=""
    ;;
  3)
    PROFILE=cloudflare
    if [ -z "$TUNNEL_TOKEN" ]; then
      ask_secret TUNNEL_TOKEN "Cloudflare Tunnel token (input hidden)"
    fi
    [ -n "$TUNNEL_TOKEN" ] || fail "A tunnel token is required for option 3."
    ask PUBLIC_URL "Public address of the tunnel, e.g. https://vectorflow.example.com" "$(current PUBLIC_URL)"
    ;;
  *) fail "Please choose 1, 2 or 3." ;;
esac

echo
bold "2. Your admin account"
ask ADMIN_EMAIL "Admin email" "$(current ADMIN_EMAIL)"
[[ "$ADMIN_EMAIL" =~ ^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$ ]] || fail "'$ADMIN_EMAIL' is not a valid email."
ADMIN_PASSWORD="$(current ADMIN_PASSWORD)"
if [ -n "$ADMIN_PASSWORD" ]; then
  ask CHANGE "Keep the current admin password? (Y/n)" "y"
  [[ "$CHANGE" =~ ^[Nn] ]] && ADMIN_PASSWORD=""
fi
while [ -z "$ADMIN_PASSWORD" ]; do
  ask_secret P1 "Admin password (8+ characters, a letter and a number; input hidden)"
  ask_secret P2 "Repeat the password"
  if [ "$P1" != "$P2" ]; then info "The passwords don't match, try again."; continue; fi
  if [ ${#P1} -lt 8 ] || ! [[ "$P1" =~ [A-Za-z] ]] || ! [[ "$P1" =~ [0-9] ]]; then
    info "Use at least 8 characters with a letter and a number."; continue
  fi
  if [[ "$P1" == *"'"* ]]; then info "Please don't use the ' character."; continue; fi
  ADMIN_PASSWORD="$P1"
done

echo
bold "3. OpenAI"
OPENAI_API_KEY="$(current OPENAI_API_KEY)"
if [ -z "$OPENAI_API_KEY" ] || [[ "$OPENAI_API_KEY" == sk-your-* ]]; then
  ask_secret OPENAI_API_KEY "OpenAI API key (input hidden)"
else
  info "Using the OpenAI key already in .env."
fi
[[ "$OPENAI_API_KEY" == sk-* ]] || fail "That doesn't look like an OpenAI key (they start with sk-)."

echo
bold "4. Sign-ups"
DEFAULT_SIGNUP=n
[ "$(current ALLOW_REGISTRATION)" = "true" ] && DEFAULT_SIGNUP=y
ask SIGNUP "Let anyone create an account? Each account can ask questions on your OpenAI bill (y/N)" "$DEFAULT_SIGNUP"
ALLOW_REGISTRATION=false
[[ "$SIGNUP" =~ ^[Yy] ]] && ALLOW_REGISTRATION=true

# --- Secrets: keep existing ones, generate the rest -----------------------------
keep_or_new() { # keep_or_new KEY default-to-replace generator...
  local value; value="$(current "$1")"
  if [ -z "$value" ] || [ "$value" = "$2" ]; then shift 2; "$@"; else printf '%s' "$value"; fi
}
JWT_SECRET="$(keep_or_new JWT_SECRET vectorflow-super-secret-key-change-in-production openssl rand -base64 48 | tr -d '\n')"
INTERNAL_API_KEY="$(keep_or_new INTERNAL_API_KEY change-me-internal-api-key random_hex 32)"

# The database password is fixed when the database is first created; changing it
# later locks the app out. Keep whatever the existing database uses.
POSTGRES_PASSWORD="$(current POSTGRES_PASSWORD)"
if [ -z "$POSTGRES_PASSWORD" ]; then
  if $DOCKER volume ls -q 2>/dev/null | grep -q 'postgres_data$'; then
    POSTGRES_PASSWORD=vectorflow123   # the database already exists with the old default
  else
    POSTGRES_PASSWORD="$(random_hex 24)"
  fi
fi

# --- Write .env -----------------------------------------------------------------
if [ -f "$ENV_FILE" ]; then
  BACKUP="$ENV_FILE.backup-$(date +%Y%m%d-%H%M%S)"
  cp "$ENV_FILE" "$BACKUP"
  chmod 600 "$BACKUP"
  info "Saved the previous settings to $BACKUP"
fi

q() { printf "'%s'" "$1"; }   # single quotes: Docker Compose takes the value literally
umask 077
{
  echo "# VectorFlow production settings - written by deploy/setup.sh on $(date -u +%Y-%m-%d)."
  echo "# Keep this file private. Run deploy/setup.sh again to change it."
  echo "COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml"
  echo "COMPOSE_PROFILES=$PROFILE"
  echo
  echo "OPENAI_API_KEY=$(q "$OPENAI_API_KEY")"
  echo "JWT_SECRET=$(q "$JWT_SECRET")"
  echo "INTERNAL_API_KEY=$(q "$INTERNAL_API_KEY")"
  echo "POSTGRES_PASSWORD=$(q "$POSTGRES_PASSWORD")"
  echo
  echo "ADMIN_EMAIL=$(q "$ADMIN_EMAIL")"
  echo "ADMIN_PASSWORD=$(q "$ADMIN_PASSWORD")"
  echo "ALLOW_REGISTRATION=$ALLOW_REGISTRATION"
  echo
  echo "DOMAIN=$(q "$DOMAIN")"
  echo "PUBLIC_URL=$(q "$PUBLIC_URL")"
  echo "CLOUDFLARE_TUNNEL_TOKEN=$(q "$TUNNEL_TOKEN")"
  echo
  # Carry over optional tuning from the previous .env.
  for key in LLM_MODEL ALLOWED_MODELS EMBEDDING_MODEL EMBEDDING_DIMENSIONS HYBRID_SEARCH \
             RATE_LIMIT_ASK_PER_MINUTE RATE_LIMIT_UPLOADS_PER_HOUR LOG_LEVEL; do
    value="$(current "$key")"
    if [ -n "$value" ]; then echo "$key=$(q "$value")"; fi
  done
} > "$ENV_FILE.new"
mv "$ENV_FILE.new" "$ENV_FILE"
chmod 600 "$ENV_FILE"
info "Wrote $ENV_FILE (readable only by you)."

# --- Start --------------------------------------------------------------------------
echo
bold "Building and starting VectorFlow (the first build takes a few minutes)..."
$DOCKER compose up -d --build --remove-orphans

echo
bold "Waiting for the services to become healthy..."
for _ in $(seq 1 90); do
  if $DOCKER compose exec -T frontend wget -qO- http://127.0.0.1/actuator/health 2>/dev/null | grep -q '"UP"'; then
    READY=1; break
  fi
  sleep 4
done
[ "${READY:-}" = 1 ] || fail "VectorFlow didn't become healthy. Look at: docker compose logs gateway python-service"

if [ "$PROFILE" = tunnel ]; then
  for _ in $(seq 1 30); do
    PUBLIC_URL="$($DOCKER compose logs tunnel 2>/dev/null | grep -o 'https://[a-z0-9-]*\.trycloudflare\.com' | tail -n 1 || true)"
    [ -n "$PUBLIC_URL" ] && break
    sleep 2
  done
fi

echo
bold "VectorFlow is online."
info "Address:  ${PUBLIC_URL:-run 'docker compose logs tunnel' to see it}"
info "Sign in:  $ADMIN_EMAIL with the admin password you chose"
if [ "$PROFILE" = tunnel ]; then info "Note: the quick link changes whenever the tunnel restarts."; fi
if [ "$PROFILE" = caddy ]; then info "The HTTPS certificate is issued on the first visit; give it up to a minute."; fi
info "Back up your data with: bash deploy/backup.sh"
