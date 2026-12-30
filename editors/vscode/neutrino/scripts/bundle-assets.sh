#!/usr/bin/env bash
set -euo pipefail

EXT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO_ROOT="$(cd "$EXT_DIR/../../.." && pwd)"

SERVER_DIR="$EXT_DIR/server"
LANG_DIR="$EXT_DIR/lang"

LSP_JAR="$REPO_ROOT/lsp/bin/y0lsp.jar"
ROOT_LANG_CONF="$REPO_ROOT/lang-conf.edn"
NEUTRINO_Y0="$REPO_ROOT/y0_test/neutrino.y0"
NEUTRINO_STDLIB="$REPO_ROOT/d0/examples/neutrino-lang/stdlib"

for required in "$LSP_JAR" "$ROOT_LANG_CONF" "$NEUTRINO_Y0" "$NEUTRINO_STDLIB"; do
  if [ ! -e "$required" ]; then
    echo "Error: Required artifact not found: $required" >&2
    echo "Run ./lsp/build.sh first if y0lsp.jar is missing." >&2
    exit 1
  fi
done

rm -rf "$SERVER_DIR" "$LANG_DIR"
mkdir -p "$SERVER_DIR" "$LANG_DIR"

cp "$LSP_JAR" "$SERVER_DIR/y0lsp.jar"
cp "$NEUTRINO_Y0" "$LANG_DIR/neutrino.y0"
cp -R "$NEUTRINO_STDLIB" "$LANG_DIR/stdlib"

# Extract only the "neutrino" entry from the repository's lang-conf.edn so the
# extension is self-contained without needing c0.y0, y0.y0, or y1.y0.
node - "$ROOT_LANG_CONF" "$LANG_DIR/lang-conf.edn" <<'NODE'
const fs = require("fs");
const [srcPath, dstPath] = process.argv.slice(2);
const content = fs.readFileSync(srcPath, "utf8");
const keyIdx = content.indexOf('"neutrino"');
if (keyIdx === -1) {
  console.error('Error: "neutrino" entry not found in', srcPath);
  process.exit(1);
}
const braceStart = content.indexOf("{", keyIdx);
let depth = 0;
let inString = false;
let inComment = false;
let endIdx = -1;
for (let i = braceStart; i < content.length; i++) {
  const ch = content[i];
  if (inComment) {
    if (ch === "\n") inComment = false;
    continue;
  }
  if (inString) {
    if (ch === "\\") {
      i++;
    } else if (ch === '"') {
      inString = false;
    }
    continue;
  }
  if (ch === ";") {
    inComment = true;
  } else if (ch === '"') {
    inString = true;
  } else if (ch === "{") {
    depth++;
  } else if (ch === "}") {
    depth--;
    if (depth === 0) {
      endIdx = i;
      break;
    }
  }
}
if (endIdx === -1) {
  console.error('Error: Failed to parse "neutrino" map in', srcPath);
  process.exit(1);
}
const entry = content.slice(keyIdx, endIdx + 1);
fs.writeFileSync(dstPath, `{${entry}}\n`, "utf8");
NODE

echo "Bundled Neutrino LSP and language assets into:"
echo "  $SERVER_DIR"
echo "  $LANG_DIR"
