# D0 Language Support for Visual Studio Code

Full IDE language support for **D0** (the dynamic semantics definition language), powered by [`y0lsp`](../../../lsp/README.md) and [`d0.y0`](../../../d0/d0.y0).

## Features

- **Syntax Highlighting & Editing**: TextMate grammar for D0's Lisp/EDN syntax (`deftrait`, `impl`, `decltype`/`deftype`, `declmethod`/`defmethod`, `declconst`/`defconst`, `match-def`, `root-expr`, `let`/`let!`, `if`, `with`, `fn`, `apply`, `call`, `new`, `get`, primitive/composite types, EDN keywords, comments, strings, numbers), plus `;` line comments, bracket matching, auto-closing pairs, and Lisp-aware word selection.
- **Diagnostics**: Live syntax and static semantic diagnostics via `y0lsp` (trait declaration/implementation mismatches, arity errors, undeclared methods/types, pattern errors, etc.).
- **Hover Information**: Tooltips showing method signatures, parameter types, traits, associated types, and parse-tree/pattern variables.
- **Go to Definition & Document Highlights**: Jump to trait/method/variable definitions and highlight all occurrences in the current `.d0` file.
- **Semantic Tokens**: Rich semantic highlighting distinguishing traits, associated types, methods, parameters, parse-tree nodes, pattern variables, and local expressions.

## Requirements

- **Java Runtime Environment (JRE / JDK)** available on `PATH`, via `JAVA_HOME`, or configured via `d0.javaPath`.

## Extension Settings

| Setting | Default | Description |
| --- | --- | --- |
| `d0.javaPath` | `""` | Path to the `java` executable (defaults to `$JAVA_HOME/bin/java` or `java` on `PATH`). |
| `d0.lspJarPath` | `""` | Override path to `y0lsp.jar` (defaults to bundled `server/y0lsp.jar`). |
| `d0.languageDir` | `""` | Override path to the D0 language directory (defaults to bundled `lang/`). |
| `d0.trace.server` | `"off"` | Trace LSP messages between VS Code and `y0lsp`. |

## Building & Packaging from Source

From the repository root, run the rebuild script:

```bash
# Rebuild the .vsix (automatically rebuilds y0lsp.jar if its sources changed)
./editors/vscode/d0/build.sh

# Rebuild and immediately install into VS Code
./editors/vscode/d0/build.sh --install

# Force rebuilding y0lsp.jar as well
./editors/vscode/d0/build.sh --rebuild-jars --install
```

You can also install the generated `.vsix` manually:

```bash
code --install-extension editors/vscode/d0/d0-lang-0.1.0.vsix --force
```
