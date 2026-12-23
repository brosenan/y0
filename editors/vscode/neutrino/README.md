# Neutrino Language Support for Visual Studio Code

IDE language support for **Neutrino** (a purely functional, linearly-typed language with type classes, borrowing, and invoke-once/invoke-many lambdas), powered by [`y0lsp`](../../../lsp/README.md) and [`neutrino.y0`](../../../y0_test/neutrino.y0).

## Features

- **Syntax Highlighting & Editing**: TextMate grammar for `.neut` files covering declarations (`fn`, `declare`, `struct`, `union`, `class`, `instance`), control flow (`case`, `if`, `else`, `where`, `import`, `assert`), linear operators (`del`, `&`, `*`, `->`, `~>`, `![]`, `[]`, `>>`, `<<`), uppercase type variables, built-in types and classes, strings, numbers, `//` line comments, and nested `/* ... */` block comments, with bracket matching and auto-closing pairs.
- **Live Static & Linear Diagnostics**: Real-time type checking, fully-parametric type-class instance validation, occurs-check rejection, exhaustive `case` checking, and linear ownership/borrow checking (including double-consumption diagnostics reporting the previous use site, unused linear variable errors, and single-step lend-and-consume errors) via `y0lsp`.
- **Hover Information**: Tooltips displaying inferred/declared types for variables, functions, constructors, expressions, types, and type classes.
- **Go to Definition & Document Highlights**: Jump to variable bindings (respecting lexical shadowing), type-variable parameters, function/constructor definitions, types, and type classes (including cross-module imports), and highlight all matching occurrences in the current `.neut` file.
- **Semantic Tokens**: Semantic highlighting distinguishing variables, functions, constructors, types, type parameters, and type classes.

## Requirements

- **Java Runtime Environment (JRE / JDK)** available on `PATH`, via `JAVA_HOME`, or configured via `neutrino.javaPath`.

## Extension Settings

| Setting | Default | Description |
| --- | --- | --- |
| `neutrino.javaPath` | `""` | Path to the `java` executable (defaults to `$JAVA_HOME/bin/java` or `java` on `PATH`). |
| `neutrino.lspJarPath` | `""` | Override path to `y0lsp.jar` (defaults to bundled `server/y0lsp.jar`). |
| `neutrino.languageDir` | `""` | Override path to the Neutrino language directory (defaults to bundled `lang/`). |
| `neutrino.trace.server` | `"off"` | Trace LSP messages between VS Code and `y0lsp`. |

## Building & Packaging from Source

From the repository root, run the rebuild script:

```bash
# Rebuild the .vsix (automatically rebuilds y0lsp.jar if its sources changed)
./editors/vscode/neutrino/build.sh

# Rebuild and immediately install into VS Code
./editors/vscode/neutrino/build.sh --install

# Force rebuilding y0lsp.jar as well
./editors/vscode/neutrino/build.sh --rebuild-jars --install
```

You can also install the generated `.vsix` manually:

```bash
code --install-extension editors/vscode/neutrino/neutrino-lang-0.1.0.vsix --force
```
