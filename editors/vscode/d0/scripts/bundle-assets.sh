#!/usr/bin/env bash
set -euo pipefail

EXT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO_ROOT="$(cd "$EXT_DIR/../../.." && pwd)"

SERVER_DIR="$EXT_DIR/server"
LANG_DIR="$EXT_DIR/lang"

LSP_JAR="$REPO_ROOT/lsp/bin/y0lsp.jar"
LANG_CONF="$REPO_ROOT/d0/lang-conf.edn"
D0_Y0="$REPO_ROOT/d0/d0.y0"

for required in "$LSP_JAR" "$LANG_CONF" "$D0_Y0"; do
  if [ ! -e "$required" ]; then
    echo "Error: Required artifact not found: $required" >&2
    echo "Run ./lsp/build.sh first if y0lsp.jar is missing." >&2
    exit 1
  fi
done

rm -rf "$SERVER_DIR" "$LANG_DIR"
mkdir -p "$SERVER_DIR" "$LANG_DIR"

cp "$LSP_JAR" "$SERVER_DIR/y0lsp.jar"
cp "$LANG_CONF" "$LANG_DIR/lang-conf.edn"
cp "$D0_Y0" "$LANG_DIR/d0.y0"

echo "Bundled D0 LSP and language assets into:"
echo "  $SERVER_DIR"
echo "  $LANG_DIR"
