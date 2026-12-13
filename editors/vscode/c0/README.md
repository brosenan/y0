# C0 Language Support for Visual Studio Code

Full IDE language support for **C0**, powered by [`y0lsp`](../../../lsp/README.md) (declarative static semantics in $y_0$) and [`d0`](../../../d0/) (dynamic semantics compiler to JVM bytecode).

## Features

- **Syntax Highlighting & Editing**: TextMate grammar for C0 keywords, primitive types, strings, escapes, numbers, qualified imports/calls (`module::fn`), `java_func` / `java_type` interop, plus auto-closing brackets, quotes, indentation, and code folding.
- **Diagnostics**: Live syntax and semantic type-checking diagnostics via `y0lsp`, including standard library imports (`import io;`, `import math;`).
- **Hover Information**: Type tooltips on variables, expressions, functions, type aliases, struct fields, and union options.
- **Go to Definition & Document Highlights**: Jump to symbol definitions (across imported files and stdlib) and highlight all occurrences in the current file.
- **Semantic Tokens**: Rich semantic highlighting distinguishing variables, functions, types, module aliases, struct members, and union options.
- **Compile & Run**: Build standalone executable JARs (`C0: Compile Current File to JAR`) or compile and execute directly in the integrated terminal (`C0: Compile and Run Current File`) using the bundled `d0-compile.jar`.

## Requirements

- **Java Runtime Environment (JRE / JDK)** available on `PATH`, via `JAVA_HOME`, or configured via `c0.javaPath`.

## Extension Settings

| Setting | Default | Description |
| --- | --- | --- |
| `c0.javaPath` | `""` | Path to the `java` executable (defaults to `$JAVA_HOME/bin/java` or `java` on `PATH`). |
| `c0.lspJarPath` | `""` | Override path to `y0lsp.jar` (defaults to bundled `server/y0lsp.jar`). |
| `c0.compilerJarPath` | `""` | Override path to `d0-compile.jar` (defaults to bundled `server/d0-compile.jar`). |
| `c0.languageDir` | `""` | Override path to the C0 language directory (defaults to bundled `lang/`). |
| `c0.entryPoint` | `"main"` | Entry-point function name for compiling and running. |
| `c0.outputDir` | `""` | Directory for compiled JARs (empty writes `<filename>.jar` next to the `.c0` file). |
| `c0.trace.server` | `"off"` | Trace LSP messages between VS Code and `y0lsp`. |

## Building & Packaging from Source

From the repository root, run the rebuild script:

```bash
# Rebuild the .vsix (automatically rebuilds y0lsp.jar / d0-compile.jar if their sources changed)
./editors/vscode/c0/build.sh

# Rebuild and immediately install into VS Code
./editors/vscode/c0/build.sh --install

# Force rebuilding y0lsp.jar and d0-compile.jar as well
./editors/vscode/c0/build.sh --rebuild-jars --install
```

You can also install the generated `.vsix` manually:

```bash
code --install-extension editors/vscode/c0/c0-lang-0.1.0.vsix --force
```
