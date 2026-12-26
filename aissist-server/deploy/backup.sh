#!/bin/sh
# Consistent online backup of the SQLite database; keeps the last 14.
# cron example (daily 04:00):  0 4 * * * sh /path/to/aissist-server/deploy/backup.sh
set -eu
SERVER_DIR="$(cd "$(dirname "$0")/.." && pwd)"
DB="${AISSIST_DB:-$SERVER_DIR/aissist.db}"
mkdir -p "$SERVER_DIR/backups"
sqlite3 "$DB" ".backup '$SERVER_DIR/backups/aissist-$(date +%Y%m%d).db'"
ls -1t "$SERVER_DIR"/backups/aissist-*.db | tail -n +15 | xargs rm -f
