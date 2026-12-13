#!/usr/bin/env bash
set -euo pipefail

EXT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO_ROOT="$(cd "$EXT_DIR/../../.." && pwd)"

SERVER_DIR="$EXT_DIR/server"
LANG_DIR="$EXT_DIR/lang"

LSP_JAR="$REPO_ROOT/lsp/bin/y0lsp.jar"
COMPILER_JAR="$REPO_ROOT/d0/target/d0-compile.jar"
LANG_CONF="$REPO_ROOT/lang-conf.edn"
C0_Y0="$REPO_ROOT/y0_test/c0.y0"
C0_D0="$REPO_ROOT/d0/examples/c0.d0"
C0_STDLIB="$REPO_ROOT/d0/examples/c0-lang/stdlib"
C0_RUNTIME="$REPO_ROOT/d0/examples/c0-lang/runtime"

for required in "$LSP_JAR" "$COMPILER_JAR" "$LANG_CONF" "$C0_Y0" "$C0_D0" "$C0_STDLIB" "$C0_RUNTIME"; do
  if [ ! -e "$required" ]; then
    echo "Error: Required artifact not found: $required" >&2
    echo "Run ./lsp/build.sh and (cd d0 && lein uberjar) first." >&2
    exit 1
  fi
done

rm -rf "$SERVER_DIR" "$LANG_DIR"
mkdir -p "$SERVER_DIR" "$LANG_DIR"

cp "$LSP_JAR" "$SERVER_DIR/y0lsp.jar"
cp "$COMPILER_JAR" "$SERVER_DIR/d0-compile.jar"

cp "$LANG_CONF" "$LANG_DIR/lang-conf.edn"
cp "$C0_Y0" "$LANG_DIR/c0.y0"
cp "$C0_D0" "$LANG_DIR/c0.d0"
cp -R "$C0_STDLIB" "$LANG_DIR/stdlib"
cp -R "$C0_RUNTIME" "$LANG_DIR/runtime"

echo "Bundled C0 LSP, compiler, and language assets into:"
echo "  $SERVER_DIR"
echo "  $LANG_DIR"
