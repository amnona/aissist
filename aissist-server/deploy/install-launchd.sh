#!/bin/sh
# Install aissist-server as a macOS LaunchAgent (starts at login, restarts if it dies).
# Usage: sh deploy/install-launchd.sh        (run from aissist-server/)
# Uses the `aissist-server` conda env (see environment.yml); set AISSIST_CONDA_ENV to use another.
set -eu
SERVER_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PLIST="$HOME/Library/LaunchAgents/com.aissist.server.plist"
ENV_NAME="${AISSIST_CONDA_ENV:-aissist-server}"

# `conda` is usually a shell function, so call the real executable.
CONDA="${CONDA_EXE:-$(command -v conda || true)}"
if [ -z "$CONDA" ] || [ ! -x "$CONDA" ]; then
    for c in "$HOME/miniconda3/bin/conda" "$HOME/miniforge3/bin/conda" "$HOME/anaconda3/bin/conda" "/opt/homebrew/Caskroom/miniconda/base/bin/conda"; do
        if [ -x "$c" ]; then CONDA="$c"; break; fi
    done
fi
if [ -z "$CONDA" ] || [ ! -x "$CONDA" ]; then
    echo "conda not found; set CONDA_EXE to the conda executable" >&2
    exit 1
fi
ENV_PREFIX="$("$CONDA" run -n "$ENV_NAME" python -c 'import sys; print(sys.prefix)')" || {
    echo "conda env '$ENV_NAME' not found; create it with: conda env create -f environment.yml" >&2
    exit 1
}
AISSIST_BIN="$ENV_PREFIX/bin/aissist"
if [ ! -x "$AISSIST_BIN" ]; then
    echo "$AISSIST_BIN is missing; run: conda env update -n $ENV_NAME -f environment.yml" >&2
    exit 1
fi

mkdir -p "$SERVER_DIR/logs" "$HOME/Library/LaunchAgents"
sed -e "s#__SERVER_DIR__#$SERVER_DIR#g" -e "s#__AISSIST_BIN__#$AISSIST_BIN#g" \
    "$SERVER_DIR/deploy/com.aissist.server.plist" > "$PLIST"
launchctl bootout "gui/$(id -u)" "$PLIST" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$PLIST"
echo "Installed $PLIST (running $AISSIST_BIN); logs in $SERVER_DIR/logs/"
echo "Stop:  launchctl bootout gui/$(id -u) $PLIST"
