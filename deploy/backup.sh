#!/usr/bin/env bash
# VectorFlow - back up the database and the vector index.
#
#   bash deploy/backup.sh            # writes backups/vectorflow-<date>.tar.gz
#
# Restore: see docs/DEPLOY.md ("Backups"). Keep a copy somewhere other than this server.
set -euo pipefail
cd "$(dirname "$0")/.."

DOCKER="docker"
docker info >/dev/null 2>&1 || DOCKER="sudo docker"
STAMP="$(date +%Y%m%d-%H%M%S)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p backups
chmod 700 backups

echo "Dumping PostgreSQL..."
$DOCKER compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists' > "$WORK/postgres.sql"

echo "Snapshotting Qdrant..."
SNAP="$($DOCKER compose exec -T python-service python -c '
import json, urllib.request
r = urllib.request.urlopen(urllib.request.Request("http://qdrant:6333/collections/documents/snapshots", method="POST"), timeout=300)
print(json.load(r)["result"]["name"])')"
$DOCKER compose exec -T python-service python -c "
import sys, urllib.request
sys.stdout.buffer.write(urllib.request.urlopen('http://qdrant:6333/collections/documents/snapshots/$SNAP', timeout=300).read())" > "$WORK/qdrant-documents.snapshot"
$DOCKER compose exec -T python-service python -c "
import urllib.request
urllib.request.urlopen(urllib.request.Request('http://qdrant:6333/collections/documents/snapshots/$SNAP', method='DELETE'), timeout=60)" >/dev/null

OUT="backups/vectorflow-$STAMP.tar.gz"
tar -czf "$OUT" -C "$WORK" postgres.sql qdrant-documents.snapshot
chmod 600 "$OUT"
echo "Backup written to $OUT ($(du -h "$OUT" | cut -f1))"
