#!/usr/bin/env bash
set -euo pipefail

EXT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$EXT_DIR/../../.." && pwd)"

LSP_JAR="$REPO_ROOT/lsp/bin/y0lsp.jar"

REBUILD_JARS=false
INSTALL_EXT=false

usage() {
  cat <<'EOF'
Usage: ./editors/vscode/neutrino/build.sh [options]

Rebuilds the self-contained Neutrino VS Code extension (.vsix) from the latest
Neutrino language definition (lang-conf.edn, y0_test/neutrino.y0).

By default, y0lsp.jar is automatically rebuilt only if missing or older than
its Clojure sources.

Options:
  --rebuild-jars, --all   Force rebuilding y0lsp.jar
  --install               Install the built .vsix into VS Code (--force)
  -h, --help              Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --rebuild-jars|--all)
      REBUILD_JARS=true
      shift
      ;;
    --install)
      INSTALL_EXT=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

is_stale() {
  local target="$1"
  shift
  if [[ ! -f "$target" ]]; then
    return 0
  fi
  for dir in "$@"; do
    if [[ -d "$dir" ]] && [[ -n "$(find "$dir" -type f -newer "$target" -print -quit)" ]]; then
      return 0
    fi
  done
  return 1
}

if [[ "$REBUILD_JARS" == true ]] || is_stale "$LSP_JAR" "$REPO_ROOT/src" "$REPO_ROOT/lsp/src"; then
  echo "==> Building y0lsp.jar..."
  "$REPO_ROOT/lsp/build.sh"
else
  echo "==> y0lsp.jar is up to date (use --rebuild-jars to force)."
fi

# Check whether any Neutrino keywords in lang-conf.edn are missing from neutrino.tmLanguage.json
node - "$REPO_ROOT/lang-conf.edn" "$EXT_DIR/syntaxes/neutrino.tmLanguage.json" <<'NODE'
const fs = require("fs");
const [langConfPath, grammarPath] = process.argv.slice(2);
const langConf = fs.readFileSync(langConfPath, "utf8");
const grammar = fs.readFileSync(grammarPath, "utf8");
const idx = langConf.indexOf('"neutrino"');
if (idx !== -1) {
  const kwMatch = langConf.slice(idx).match(/keyword\s*=\s*#'\(([^)]+)\)/);
  if (kwMatch) {
    const kws = kwMatch[1].split("|").map(s => s.trim()).filter(Boolean);
    const missing = kws.filter(kw => !new RegExp(`\\b${kw}\\b`).test(grammar));
    if (missing.length > 0) {
      console.warn(`Warning: Neutrino keyword(s) in lang-conf.edn not found in syntaxes/neutrino.tmLanguage.json: ${missing.join(", ")}`);
    }
  }
}
NODE

cd "$EXT_DIR"

if [[ ! -d node_modules ]]; then
  echo "==> Installing npm dependencies..."
  npm install
fi

echo "==> Bundling assets and packaging VSIX..."
npm run package

VSIX_PATH="$(node -p "const p = require('./package.json'); \`\${p.name}-\${p.version}.vsix\`")"
EXT_ID="$(node -p "const p = require('./package.json'); \`\${p.publisher}.\${p.name}\`")"
echo "==> Built: $EXT_DIR/$VSIX_PATH"

if [[ "$INSTALL_EXT" == true ]]; then
  echo "==> Reinstalling $EXT_ID into VS Code..."
  code --uninstall-extension "$EXT_ID" >/dev/null 2>&1 || true
  code --install-extension "$EXT_DIR/$VSIX_PATH" --force
  echo "Reload your VS Code window (Command Palette -> 'Developer: Reload Window') to activate the updated extension."
else
  echo "To install in VS Code, run:"
  echo "  code --uninstall-extension \"$EXT_ID\" || true"
  echo "  code --install-extension \"$EXT_DIR/$VSIX_PATH\" --force"
fi
