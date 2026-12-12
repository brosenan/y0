import * as cp from "child_process";
import * as fs from "fs";
import * as path from "path";
import * as vscode from "vscode";
import {
  LanguageClient,
  LanguageClientOptions,
  ServerOptions,
} from "vscode-languageclient/node";

let client: LanguageClient | undefined;
let lspOutputChannel: vscode.OutputChannel;
let compilerOutputChannel: vscode.OutputChannel;
let runTerminal: vscode.Terminal | undefined;

interface ResolvedPaths {
  javaPath: string;
  lspJarPath: string;
  compilerJarPath: string;
  languageDir: string;
}

function getConfig(): vscode.WorkspaceConfiguration {
  return vscode.workspace.getConfiguration("c0");
}

function resolveJavaPath(config: vscode.WorkspaceConfiguration): string {
  const configured = (config.get<string>("javaPath") ?? "").trim();
  if (configured.length > 0) {
    return configured;
  }

  const javaHome = process.env.JAVA_HOME;
  if (javaHome) {
    const exeName = process.platform === "win32" ? "java.exe" : "java";
    const candidate = path.join(javaHome, "bin", exeName);
    if (fs.existsSync(candidate)) {
      return candidate;
    }
  }

  return "java";
}

function resolvePaths(context: vscode.ExtensionContext): ResolvedPaths {
  const config = getConfig();
  const configuredLspJar = (config.get<string>("lspJarPath") ?? "").trim();
  const configuredCompilerJar = (
    config.get<string>("compilerJarPath") ?? ""
  ).trim();
  const configuredLangDir = (config.get<string>("languageDir") ?? "").trim();

  return {
    javaPath: resolveJavaPath(config),
    lspJarPath:
      configuredLspJar ||
      path.join(context.extensionPath, "server", "y0lsp.jar"),
    compilerJarPath:
      configuredCompilerJar ||
      path.join(context.extensionPath, "server", "d0-compile.jar"),
    languageDir:
      configuredLangDir || path.join(context.extensionPath, "lang"),
  };
}

function stripAnsi(text: string): string {
  // eslint-disable-next-line no-control-regex
  return text.replace(/\x1B\[[0-9;]*[mK]/g, "");
}

function shellQuote(value: string): string {
  if (process.platform === "win32") {
    return `"${value.replace(/"/g, '\\"')}"`;
  }
  return `'${value.replace(/'/g, "'\\''")}'`;
}

async function startLanguageServer(
  context: vscode.ExtensionContext
): Promise<void> {
  const { javaPath, lspJarPath, languageDir } = resolvePaths(context);

  if (!fs.existsSync(lspJarPath)) {
    const msg = `C0 Language Server JAR not found at: ${lspJarPath}. Configure 'c0.lspJarPath' or rebuild the extension assets.`;
    lspOutputChannel.appendLine(`[error] ${msg}`);
    vscode.window.showErrorMessage(msg);
    return;
  }

  const langConfPath = path.join(languageDir, "lang-conf.edn");
  if (!fs.existsSync(langConfPath)) {
    const msg = `C0 language configuration (lang-conf.edn) not found in: ${languageDir}. Configure 'c0.languageDir' or rebuild the extension assets.`;
    lspOutputChannel.appendLine(`[error] ${msg}`);
    vscode.window.showErrorMessage(msg);
    return;
  }

  lspOutputChannel.appendLine(
    `Starting y0lsp: ${javaPath} -jar ${lspJarPath} ${languageDir}`
  );

  const serverOptions: ServerOptions = {
    command: javaPath,
    args: ["-jar", lspJarPath, languageDir],
  };

  const clientOptions: LanguageClientOptions = {
    documentSelector: [{ scheme: "file", language: "c0" }],
    outputChannel: lspOutputChannel,
    traceOutputChannel: lspOutputChannel,
  };

  const newClient = new LanguageClient(
    "c0",
    "C0 Language Server (y0lsp)",
    serverOptions,
    clientOptions
  );

  client = newClient;

  try {
    await newClient.start();
    lspOutputChannel.appendLine("y0lsp started successfully.");
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    lspOutputChannel.appendLine(`[error] Failed to start y0lsp: ${detail}`);
    const action = await vscode.window.showErrorMessage(
      `Failed to start C0 Language Server (y0lsp): ${detail}. Ensure Java is installed and 'c0.javaPath' is configured correctly.`,
      "Show Output"
    );
    if (action === "Show Output") {
      lspOutputChannel.show(true);
    }
  }
}

async function stopLanguageServer(): Promise<void> {
  if (client) {
    const active = client;
    client = undefined;
    try {
      await active.stop();
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      lspOutputChannel.appendLine(`[warn] Error stopping y0lsp: ${detail}`);
    }
  }
}

function getActiveC0Document(): vscode.TextDocument | undefined {
  const editor = vscode.window.activeTextEditor;
  if (!editor) {
    vscode.window.showWarningMessage("No active editor to compile.");
    return undefined;
  }

  const doc = editor.document;
  if (doc.uri.scheme !== "file") {
    vscode.window.showWarningMessage(
      "Please save the C0 file to disk before compiling."
    );
    return undefined;
  }

  if (doc.languageId !== "c0" && !doc.fileName.endsWith(".c0")) {
    vscode.window.showWarningMessage(
      "The active file is not a C0 (.c0) source file."
    );
    return undefined;
  }

  return doc;
}

function resolveOutputJarPath(
  sourceFile: string,
  config: vscode.WorkspaceConfiguration
): string {
  const baseName = path.basename(sourceFile, path.extname(sourceFile));
  const configuredOutDir = (config.get<string>("outputDir") ?? "").trim();

  if (configuredOutDir.length > 0) {
    const wsFolder = vscode.workspace.getWorkspaceFolder(
      vscode.Uri.file(sourceFile)
    );
    const baseDir = wsFolder ? wsFolder.uri.fsPath : path.dirname(sourceFile);
    const outDir = path.isAbsolute(configuredOutDir)
      ? configuredOutDir
      : path.join(baseDir, configuredOutDir);
    fs.mkdirSync(outDir, { recursive: true });
    return path.join(outDir, `${baseName}.jar`);
  }

  return path.join(path.dirname(sourceFile), `${baseName}.jar`);
}

async function compileC0Document(
  context: vscode.ExtensionContext,
  doc: vscode.TextDocument
): Promise<string | undefined> {
  if (doc.isDirty) {
    const saved = await doc.save();
    if (!saved) {
      vscode.window.showWarningMessage(
        "File must be saved before compiling."
      );
      return undefined;
    }
  }

  const config = getConfig();
  const { javaPath, compilerJarPath, languageDir } = resolvePaths(context);

  if (!fs.existsSync(compilerJarPath)) {
    vscode.window.showErrorMessage(
      `C0 compiler JAR (d0-compile.jar) not found at: ${compilerJarPath}. Configure 'c0.compilerJarPath' or rebuild the extension assets.`
    );
    return undefined;
  }

  if (!fs.existsSync(path.join(languageDir, "lang-conf.edn"))) {
    vscode.window.showErrorMessage(
      `C0 language directory not found at: ${languageDir}. Configure 'c0.languageDir' or rebuild the extension assets.`
    );
    return undefined;
  }

  const sourceFile = doc.fileName;
  const outputJar = resolveOutputJarPath(sourceFile, config);
  const entryPoint = (config.get<string>("entryPoint") ?? "main").trim() || "main";

  const args = [
    "-jar",
    compilerJarPath,
    "--language-dir",
    languageDir,
    "--language",
    "c0",
    "--root",
    entryPoint,
    sourceFile,
    "-o",
    outputJar,
  ];

  compilerOutputChannel.clear();
  compilerOutputChannel.appendLine(
    `Compiling ${sourceFile} -> ${outputJar}`
  );
  compilerOutputChannel.appendLine(`> ${javaPath} ${args.join(" ")}`);
  compilerOutputChannel.appendLine("");

  return vscode.window.withProgress(
    {
      location: vscode.ProgressLocation.Notification,
      title: `Compiling ${path.basename(sourceFile)}...`,
      cancellable: true,
    },
    async (_progress, token) => {
      return new Promise<string | undefined>((resolve) => {
        const proc = cp.spawn(javaPath, args, {
          cwd: path.dirname(sourceFile),
        });

        token.onCancellationRequested(() => {
          proc.kill();
          compilerOutputChannel.appendLine("\n[cancelled] Compilation aborted.");
          resolve(undefined);
        });

        proc.stdout.on("data", (chunk: Buffer) => {
          compilerOutputChannel.append(stripAnsi(chunk.toString("utf8")));
        });

        proc.stderr.on("data", (chunk: Buffer) => {
          compilerOutputChannel.append(stripAnsi(chunk.toString("utf8")));
        });

        proc.on("error", (err) => {
          compilerOutputChannel.appendLine(
            `[error] Failed to launch Java compiler: ${err.message}`
          );
          compilerOutputChannel.show(true);
          vscode.window.showErrorMessage(
            `Failed to run C0 compiler: ${err.message}`
          );
          resolve(undefined);
        });

        proc.on("close", (code) => {
          if (token.isCancellationRequested) {
            return;
          }
          if (code === 0) {
            compilerOutputChannel.appendLine(
              `\nCompilation succeeded: ${outputJar}`
            );
            resolve(outputJar);
          } else {
            compilerOutputChannel.appendLine(
              `\nCompilation failed with exit code ${code}.`
            );
            compilerOutputChannel.show(true);
            vscode.window.showErrorMessage(
              `C0 compilation failed (exit code ${code}). See the 'C0 Compiler' output channel for details.`
            );
            resolve(undefined);
          }
        });
      });
    }
  );
}

function getOrCreateRunTerminal(cwd: string): vscode.Terminal {
  if (runTerminal && runTerminal.exitStatus === undefined) {
    return runTerminal;
  }
  runTerminal = vscode.window.createTerminal({
    name: "C0",
    cwd,
  });
  return runTerminal;
}

export async function activate(
  context: vscode.ExtensionContext
): Promise<void> {
  lspOutputChannel = vscode.window.createOutputChannel("C0 Language Server");
  compilerOutputChannel = vscode.window.createOutputChannel("C0 Compiler");

  context.subscriptions.push(lspOutputChannel, compilerOutputChannel);

  context.subscriptions.push(
    vscode.window.onDidCloseTerminal((closed) => {
      if (closed === runTerminal) {
        runTerminal = undefined;
      }
    })
  );

  context.subscriptions.push(
    vscode.commands.registerCommand("c0.restartServer", async () => {
      await stopLanguageServer();
      await startLanguageServer(context);
      vscode.window.showInformationMessage("C0 Language Server restarted.");
    })
  );

  context.subscriptions.push(
    vscode.commands.registerCommand("c0.compile", async () => {
      const doc = getActiveC0Document();
      if (!doc) {
        return;
      }
      const jarPath = await compileC0Document(context, doc);
      if (jarPath) {
        vscode.window.showInformationMessage(
          `Compiled to ${path.basename(jarPath)}`
        );
      }
    })
  );

  context.subscriptions.push(
    vscode.commands.registerCommand("c0.run", async () => {
      const doc = getActiveC0Document();
      if (!doc) {
        return;
      }
      const jarPath = await compileC0Document(context, doc);
      if (!jarPath) {
        return;
      }
      const { javaPath } = resolvePaths(context);
      const terminal = getOrCreateRunTerminal(path.dirname(doc.fileName));
      terminal.show(true);
      terminal.sendText(`${shellQuote(javaPath)} -jar ${shellQuote(jarPath)}`);
    })
  );

  context.subscriptions.push(
    vscode.workspace.onDidChangeConfiguration(async (event) => {
      if (
        event.affectsConfiguration("c0.javaPath") ||
        event.affectsConfiguration("c0.lspJarPath") ||
        event.affectsConfiguration("c0.languageDir")
      ) {
        const choice = await vscode.window.showInformationMessage(
          "C0 Language Server settings changed. Restart the server to apply?",
          "Restart"
        );
        if (choice === "Restart") {
          await stopLanguageServer();
          await startLanguageServer(context);
        }
      }
    })
  );

  await startLanguageServer(context);
}

export async function deactivate(): Promise<void> {
  await stopLanguageServer();
}
