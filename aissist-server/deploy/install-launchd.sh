#!/bin/sh
# Install aissist-server as a macOS LaunchAgent (starts at login, restarts if it dies).
# Usage: sh deploy/install-launchd.sh        (run from aissist-server/)
set -eu
SERVER_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PLIST="$HOME/Library/LaunchAgents/com.aissist.server.plist"
mkdir -p "$SERVER_DIR/logs" "$HOME/Library/LaunchAgents"
sed "s#__SERVER_DIR__#$SERVER_DIR#g" "$SERVER_DIR/deploy/com.aissist.server.plist" > "$PLIST"
launchctl bootout "gui/$(id -u)" "$PLIST" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$PLIST"
echo "Installed $PLIST; logs in $SERVER_DIR/logs/"
echo "Stop:  launchctl bootout gui/$(id -u) $PLIST"
