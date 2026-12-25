#!/usr/bin/env bash
# Signs and builds the Simple Browser release with the local keystore.
# Usage:
#   ./sign-release.sh            # runs assembleGenericRelease
#   ./sign-release.sh --dry-run  # only validates the environment (no build)
#   ./sign-release.sh <task>     # runs another task (e.g. assembleGenericDebug)
set -euo pipefail

KEYSTORE_DIR="${KEYSTORE_DIR:-$HOME/simple-browser-keystores}"
SECRETS="$KEYSTORE_DIR/secrets.txt"

if [ ! -f "$SECRETS" ]; then
  echo "ERRO: $SECRETS não encontrado." >&2
  exit 1
fi

# Loads passwords/alias without leaking them to the log
source "$SECRETS"

export KEYSTORE_PATH="${KEYSTORE_PATH:-$KEYSTORE_DIR/ge.jks}"
export KEYSTORE_PASSWORD="$STORE_PASS"
export KEY_ALIAS="${KEY_ALIAS:-$ALIAS}"
export KEY_PASSWORD="$STORE_PASS"

if [ ! -f "$KEYSTORE_PATH" ]; then
  echo "ERRO: keystore não encontrada em $KEYSTORE_PATH" >&2
  exit 1
fi

if [ "${1:-}" = "--dry-run" ]; then
  echo "Ambiente OK:"
  echo "  KEYSTORE_PATH=$KEYSTORE_PATH"
  echo "  KEY_ALIAS=$KEY_ALIAS"
  echo "  KEYSTORE_PASSWORD=*** (set)"
  echo "  KEY_PASSWORD=*** (set)"
  exit 0
fi

TASK="${1:-assembleGenericRelease}"
echo "Rodando ./gradlew $TASK (assinado)..."
exec ./gradlew "$TASK"
