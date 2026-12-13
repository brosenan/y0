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

interface ResolvedPaths {
  javaPath: string;
  lspJarPath: string;
  languageDir: string;
}

function getConfig(): vscode.WorkspaceConfiguration {
  return vscode.workspace.getConfiguration("d0");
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
  const configuredLangDir = (config.get<string>("languageDir") ?? "").trim();

  return {
    javaPath: resolveJavaPath(config),
    lspJarPath:
      configuredLspJar ||
      path.join(context.extensionPath, "server", "y0lsp.jar"),
    languageDir:
      configuredLangDir || path.join(context.extensionPath, "lang"),
  };
}

async function startLanguageServer(
  context: vscode.ExtensionContext
): Promise<void> {
  const { javaPath, lspJarPath, languageDir } = resolvePaths(context);

  if (!fs.existsSync(lspJarPath)) {
    const msg = `D0 Language Server JAR not found at: ${lspJarPath}. Configure 'd0.lspJarPath' or rebuild the extension assets.`;
    lspOutputChannel.appendLine(`[error] ${msg}`);
    vscode.window.showErrorMessage(msg);
    return;
  }

  const langConfPath = path.join(languageDir, "lang-conf.edn");
  if (!fs.existsSync(langConfPath)) {
    const msg = `D0 language configuration (lang-conf.edn) not found in: ${languageDir}. Configure 'd0.languageDir' or rebuild the extension assets.`;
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
    documentSelector: [{ scheme: "file", language: "d0" }],
    outputChannel: lspOutputChannel,
    traceOutputChannel: lspOutputChannel,
  };

  const newClient = new LanguageClient(
    "d0",
    "D0 Language Server (y0lsp)",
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
      `Failed to start D0 Language Server (y0lsp): ${detail}. Ensure Java is installed and 'd0.javaPath' is configured correctly.`,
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

export async function activate(
  context: vscode.ExtensionContext
): Promise<void> {
  lspOutputChannel = vscode.window.createOutputChannel("D0 Language Server");
  context.subscriptions.push(lspOutputChannel);

  context.subscriptions.push(
    vscode.commands.registerCommand("d0.restartServer", async () => {
      await stopLanguageServer();
      await startLanguageServer(context);
      vscode.window.showInformationMessage("D0 Language Server restarted.");
    })
  );

  context.subscriptions.push(
    vscode.workspace.onDidChangeConfiguration(async (event) => {
      if (
        event.affectsConfiguration("d0.javaPath") ||
        event.affectsConfiguration("d0.lspJarPath") ||
        event.affectsConfiguration("d0.languageDir")
      ) {
        const choice = await vscode.window.showInformationMessage(
          "D0 Language Server settings changed. Restart the server to apply?",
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
