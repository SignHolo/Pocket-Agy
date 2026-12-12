import { execFile } from "node:child_process";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { promisify } from "node:util";
import { redactSecret } from "./conversationClient.js";

const execFileAsync = promisify(execFile);

export interface ExecFileResult {
  readonly stdout: string;
  readonly stderr: string;
}

export interface ExecFileSafeOptions {
  readonly shell: false;
  readonly env?: NodeJS.ProcessEnv | undefined;
  readonly timeout?: number | undefined;
  readonly windowsHide?: boolean | undefined;
}

export type ExecFileImpl = (
  file: string,
  args: readonly string[],
  options: ExecFileSafeOptions,
) => Promise<ExecFileResult>;

export interface ResolvedAgentApiCommand {
  readonly command: string;
  readonly prefixArgs: readonly string[];
}

export interface ResolveAgentApiOptions {
  readonly platform?: NodeJS.Platform | undefined;
  readonly env?: NodeJS.ProcessEnv | undefined;
  readonly homeDir?: string | undefined;
  readonly readFileImpl?: ((filePath: string) => Promise<string>) | undefined;
  readonly fileExistsImpl?: ((filePath: string) => Promise<boolean>) | undefined;
}

export interface AgentApiRunnerOptions extends ResolveAgentApiOptions {
  readonly lsAddress?: string | undefined;
  readonly csrfToken?: string | undefined;
  readonly execFileImpl?: ExecFileImpl | undefined;
  readonly timeoutMs?: number | undefined;
  readonly overflowDir?: string | undefined;
}

export interface SendMessageAsUserInput {
  readonly conversationId: string;
  readonly content: string;
  readonly model?: string | undefined;
  readonly title?: string | undefined;
  readonly attachmentPaths?: readonly string[] | undefined;
}

export interface SendMessageResult {
  readonly conversationId: string;
  readonly stdout: string;
  readonly stderr: string;
}

export class AgentApiError extends Error {
  public readonly command: string;
  public readonly exitCode: number | undefined;

  public constructor(
    command: string,
    message: string,
    options?: {
      readonly exitCode?: number | undefined;
      readonly cause?: unknown;
    },
  ) {
    super(message, options?.cause !== undefined ? { cause: options.cause } : undefined);
    this.name = "AgentApiError";
    this.command = command;
    this.exitCode = options?.exitCode;
  }
}

async function defaultFileExists(filePath: string): Promise<boolean> {
  try {
    await fs.access(filePath);
    return true;
  } catch {
    return false;
  }
}

async function defaultReadFile(filePath: string): Promise<string> {
  return fs.readFile(filePath, "utf8");
}

const defaultExecFile: ExecFileImpl = async (file, args, options) => {
  const result = await execFileAsync(file, [...args], {
    shell: false,
    env: options.env,
    timeout: options.timeout,
    windowsHide: options.windowsHide ?? true,
    encoding: "utf8",
    maxBuffer: 4 * 1024 * 1024,
  });
  return {
    stdout: typeof result.stdout === "string" ? result.stdout : String(result.stdout),
    stderr: typeof result.stderr === "string" ? result.stderr : String(result.stderr),
  };
};

/**
 * Extracts the quoted `.exe` path and static prefix args (e.g. `agentapi`)
 * from a Windows `agentapi.bat` wrapper script without invoking a shell.
 */
export function parseAgentApiBatContent(content: string): ResolvedAgentApiCommand | null {
  const lines = content.split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    const lower = line.toLowerCase();
    if (
      !line ||
      lower.startsWith("@echo") ||
      lower.startsWith("rem ") ||
      lower === "rem" ||
      line.startsWith("::")
    ) {
      continue;
    }

    const match = /^"([^"]+\.exe)"(?:\s+(.*))?$/i.exec(line);
    if (!match || !match[1]) {
      continue;
    }

    const exePath = match[1];
    const rest = (match[2] ?? "").trim();
    const prefixArgs = rest
      .split(/\s+/)
      .filter((token) => token.length > 0 && !token.startsWith("%"));

    return {
      command: exePath,
      prefixArgs,
    };
  }
  return null;
}

/**
 * Resolves the safe executable and prefix arguments for invoking `agentapi`
 * with `shell: false` on both Windows and POSIX platforms.
 */
export async function resolveAgentApiCommand(
  options: ResolveAgentApiOptions = {},
): Promise<ResolvedAgentApiCommand> {
  const platform = options.platform ?? process.platform;
  if (platform !== "win32") {
    return { command: "agentapi", prefixArgs: [] };
  }

  const env = options.env ?? process.env;
  const homeDir = options.homeDir ?? os.homedir();
  const fileExists = options.fileExistsImpl ?? defaultFileExists;
  const readFile = options.readFileImpl ?? defaultReadFile;

  const pathEnv = env.PATH ?? env.Path ?? "";
  const pathEntries = pathEnv
    .split(";")
    .map((entry) => entry.trim().replace(/^"(.*)"$/, "$1"))
    .filter((entry) => entry.length > 0);

  const candidates = [
    path.win32.join(homeDir, ".gemini", "antigravity", "bin", "agentapi.bat"),
    ...pathEntries.map((dir) => path.win32.join(dir, "agentapi.bat")),
  ];

  const seen = new Set<string>();
  for (const candidate of candidates) {
    const normalized = candidate.toLowerCase();
    if (seen.has(normalized)) {
      continue;
    }
    seen.add(normalized);

    if (!(await fileExists(candidate))) {
      continue;
    }

    const batContent = await readFile(candidate);
    const parsed = parseAgentApiBatContent(batContent);
    if (parsed) {
      return parsed;
    }

    throw new AgentApiError(
      "resolve",
      `Found ${candidate} but could not parse a quoted .exe target.`,
    );
  }

  throw new AgentApiError(
    "resolve",
    "Could not locate agentapi.bat in PATH or ~/.gemini/antigravity/bin/agentapi.bat.",
  );
}

export function formatMessageWithAttachments(
  content: string,
  attachmentPaths?: readonly string[],
): string {
  if (!attachmentPaths || attachmentPaths.length === 0) {
    return content;
  }
  const cleanPaths = attachmentPaths
    .map((item) => item.trim())
    .filter((item) => item.length > 0);
  if (cleanPaths.length === 0) {
    return content;
  }
  const formattedList = cleanPaths.map((filePath) => `- ${filePath}`).join("\n");
  return `${content}\n\nAttached files:\n${formattedList}`;
}

/**
 * Safe runner for the official Antigravity 2.0 `agentapi` CLI.
 * Always executes with `shell: false`.
 */
export class AgentApiRunner {
  private readonly execFileImpl: ExecFileImpl;
  private readonly resolveOptions: ResolveAgentApiOptions;
  private readonly lsAddress: string | undefined;
  private readonly csrfToken: string | undefined;
  private readonly timeoutMs: number;
  private readonly overflowDir: string | undefined;
  private cachedCommand: ResolvedAgentApiCommand | null = null;
  private resolvingCommand: Promise<ResolvedAgentApiCommand> | null = null;

  public constructor(options: AgentApiRunnerOptions = {}) {
    this.execFileImpl = options.execFileImpl ?? defaultExecFile;
    this.resolveOptions = {
      platform: options.platform,
      env: options.env,
      homeDir: options.homeDir,
      readFileImpl: options.readFileImpl,
      fileExistsImpl: options.fileExistsImpl,
    };
    this.lsAddress = options.lsAddress;
    this.csrfToken = options.csrfToken;
    this.timeoutMs = options.timeoutMs ?? 30_000;
    this.overflowDir = options.overflowDir;
  }

  public async warmup(): Promise<void> {
    await this.getResolvedCommand().catch(() => undefined);
  }

  public async sendMessageAsUser(
    input: SendMessageAsUserInput,
  ): Promise<SendMessageResult> {
    const conversationId = input.conversationId.trim();
    if (!conversationId) {
      throw new AgentApiError(
        "send-message",
        "conversationId must be a non-empty string.",
      );
    }
    if (!input.content.trim()) {
      throw new AgentApiError(
        "send-message",
        "content must be a non-empty string.",
      );
    }

    const args: string[] = ["send-message", "--as-user"];
    if (input.model && input.model.trim().length > 0) {
      args.push(`--model=${input.model.trim()}`);
    }
    if (input.title && input.title.trim().length > 0) {
      args.push(`--title=${input.title.trim()}`);
    }

    let finalContent = formatMessageWithAttachments(
      input.content,
      input.attachmentPaths,
    );
    const platform = this.resolveOptions.platform ?? process.platform;
    if (platform === "win32" && finalContent.length > 24_000 && this.overflowDir) {
      await fs.mkdir(this.overflowDir, { recursive: true });
      const overflowPath = path.join(
        this.overflowDir,
        `prompt-${Date.now()}-${Math.random().toString(16).slice(2, 10)}.txt`,
      );
      await fs.writeFile(overflowPath, finalContent, "utf8");
      const preview = finalContent.slice(0, 800);
      finalContent = `${preview}\n\n[Full prompt (${finalContent.length} chars) saved to file — please read it completely:]\n- ${overflowPath}`;
    }
    args.push(conversationId, finalContent);

    const { stdout, stderr } = await this.run("send-message", args);
    return {
      conversationId,
      stdout,
      stderr,
    };
  }

  public async getConversationMetadata(
    conversationId: string,
  ): Promise<Record<string, unknown>> {
    const cleanId = conversationId.trim();
    if (!cleanId) {
      throw new AgentApiError(
        "get-conversation-metadata",
        "conversationId must be a non-empty string.",
      );
    }

    const { stdout } = await this.run("get-conversation-metadata", [
      "get-conversation-metadata",
      cleanId,
    ]);

    const trimmed = stdout.trim();
    if (!trimmed) {
      return {};
    }

    if (trimmed.startsWith("{")) {
      try {
        const parsed = JSON.parse(trimmed) as unknown;
        if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
          return parsed as Record<string, unknown>;
        }
      } catch {
        // Fallback to raw output wrapper when output is non-JSON text.
      }
    }

    return { raw: trimmed };
  }

  private async getResolvedCommand(): Promise<ResolvedAgentApiCommand> {
    if (this.cachedCommand) {
      return this.cachedCommand;
    }
    if (!this.resolvingCommand) {
      this.resolvingCommand = resolveAgentApiCommand(this.resolveOptions)
        .then((resolved) => {
          this.cachedCommand = resolved;
          return resolved;
        })
        .finally(() => {
          this.resolvingCommand = null;
        });
    }
    return this.resolvingCommand;
  }

  private buildExecEnv(): NodeJS.ProcessEnv {
    const baseEnv: NodeJS.ProcessEnv = {
      ...(this.resolveOptions.env ?? process.env),
    };
    if (this.lsAddress) {
      baseEnv.ANTIGRAVITY_LS_ADDRESS = this.lsAddress;
    }
    if (this.csrfToken) {
      baseEnv.ANTIGRAVITY_CSRF_TOKEN = this.csrfToken;
    }
    return baseEnv;
  }

  private sanitize(text: string): string {
    const token =
      this.csrfToken ??
      this.resolveOptions.env?.ANTIGRAVITY_CSRF_TOKEN ??
      "";
    return redactSecret(text, token);
  }

  private async run(
    subcommand: string,
    args: readonly string[],
  ): Promise<ExecFileResult> {
    const resolved = await this.getResolvedCommand();
    const fullArgs = [...resolved.prefixArgs, ...args];

    try {
      const result = await this.execFileImpl(resolved.command, fullArgs, {
        shell: false,
        env: this.buildExecEnv(),
        timeout: this.timeoutMs,
        windowsHide: true,
      });
      return {
        stdout: result.stdout,
        stderr: result.stderr,
      };
    } catch (err) {
      if (err instanceof AgentApiError) {
        throw err;
      }
      const errObj = err as {
        message?: unknown;
        stderr?: unknown;
        code?: unknown;
      };
      const stderrText =
        typeof errObj.stderr === "string" && errObj.stderr.trim().length > 0
          ? errObj.stderr.trim()
          : "";
      const rawMsg =
        stderrText ||
        (typeof errObj.message === "string" ? errObj.message : String(err));
      const exitCode = typeof errObj.code === "number" ? errObj.code : undefined;

      throw new AgentApiError(
        subcommand,
        `agentapi ${subcommand} failed: ${this.sanitize(rawMsg)}`,
        { exitCode, cause: err },
      );
    }
  }
}
