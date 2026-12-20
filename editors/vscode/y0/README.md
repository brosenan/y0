# Y0 Language Support for Visual Studio Code

Full IDE language support for **Y0** (the static semantics definition language), powered by [`y0lsp`](../../../lsp/README.md) and [`y0.y0`](../../../y0_test/y0.y0).

## Features

- **Syntax Highlighting & Editing**: TextMate grammar for Y0's Lisp/EDN syntax (`ns`, `all`, `fact`, `assert`, `assert!`, `with-meta`, `exist`, `given`, `export`, `import`, `trace`, `<-`, `=>`, `!`, `!?`, `?`, `&`, built-in predicates, EDN keywords, comments, strings, numbers), plus `;` line comments, bracket matching, auto-closing pairs, and Lisp-aware word selection.
- **Diagnostics**: Live syntax and static semantic diagnostics via `y0lsp` (missing base rules, specificity ordering violations, duplicate/ambiguous rules, undefined predicates in `assert`/`assert!`, invalid built-in arities/arguments, invalid `&` rest tails, misplaced `?`/`!?`, unhandled top-level statements, and more).
- **Hover Information**: Tooltips showing predicate and built-in arities, bound variables, and meta-variables.
- **Go to Definition & Document Highlights**: Jump to variable bindings (respecting lexical shadowing), `with-meta` bindings, and predicate definitions, and highlight all matching occurrences in the current `.y0` file.
- **Semantic Tokens**: Semantic highlighting distinguishing bound variables, meta-variables, user predicates, and built-in predicates.

## Requirements

- **Java Runtime Environment (JRE / JDK)** available on `PATH`, via `JAVA_HOME`, or configured via `y0.javaPath`.

## Extension Settings

| Setting | Default | Description |
| --- | --- | --- |
| `y0.javaPath` | `""` | Path to the `java` executable (defaults to `$JAVA_HOME/bin/java` or `java` on `PATH`). |
| `y0.lspJarPath` | `""` | Override path to `y0lsp.jar` (defaults to bundled `server/y0lsp.jar`). |
| `y0.languageDir` | `""` | Override path to the Y0 language directory (defaults to bundled `lang/`). |
| `y0.trace.server` | `"off"` | Trace LSP messages between VS Code and `y0lsp`. |

## Building & Packaging from Source

From the repository root, run the rebuild script:

```bash
# Rebuild the .vsix (automatically rebuilds y0lsp.jar if its sources changed)
./editors/vscode/y0/build.sh

# Rebuild and immediately install into VS Code
./editors/vscode/y0/build.sh --install

# Force rebuilding y0lsp.jar as well
./editors/vscode/y0/build.sh --rebuild-jars --install
```

You can also install the generated `.vsix` manually:

```bash
code --install-extension editors/vscode/y0/y0-lang-0.1.0.vsix --force
```
