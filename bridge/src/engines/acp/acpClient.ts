import { spawn, type ChildProcess } from "node:child_process";
import type { Readable, Writable } from "node:stream";
import { resolveAgyExecutable } from "../../services/agyCliService.js";

export interface AcpTransport {
  readonly stdin: Writable;
  readonly stdout: Readable;
  close(): void;
  onExit(listener: (code: number | null, signal: NodeJS.Signals | null) => void): void;
  getStderrTail?(): string;
}

export type AcpTransportFactory = () => AcpTransport;

const MAX_STDERR_TAIL_CHARS = 4096;

export class StdioAcpTransport implements AcpTransport {
  private readonly child: ChildProcess;
  public readonly stdin: Writable;
  public readonly stdout: Readable;
  private stderrTail = "";

  public constructor(command: string = "agy", args: readonly string[] = ["acp"]) {
    const resolvedCommand = command === "agy" ? resolveAgyExecutable("agy") : command;
    const child = spawn(resolvedCommand, [...args], {
      shell: false,
      stdio: ["pipe", "pipe", "pipe"],
      windowsHide: true,
    });
    if (!child.stdin || !child.stdout) {
      child.kill();
      throw new Error("Failed to open stdio pipes for agy acp process.");
    }
    this.child = child;
    this.stdin = child.stdin;
    this.stdout = child.stdout;
    // Prevent uncaught EPIPE errors if child exits while writing
    this.stdin.on("error", () => undefined);
    // Capture bounded stderr tail for crash diagnostics without backpressuring child pipe
    child.stderr?.setEncoding("utf8");
    child.stderr?.on("data", (chunk: string) => {
      this.stderrTail += chunk;
      if (this.stderrTail.length > MAX_STDERR_TAIL_CHARS) {
        this.stderrTail = this.stderrTail.slice(-MAX_STDERR_TAIL_CHARS);
      }
    });
  }

  public getStderrTail(): string {
    return this.stderrTail.trim();
  }

  public close(): void {
    if (!this.child.killed) {
      this.child.kill();
    }
  }

  public onExit(
    listener: (code: number | null, signal: NodeJS.Signals | null) => void,
  ): void {
    this.child.once("exit", listener);
    this.child.once("error", () => listener(1, null));
  }
}

interface PendingRpcRequest {
  readonly resolve: (value: unknown) => void;
  readonly reject: (error: Error) => void;
  readonly timer: NodeJS.Timeout | null;
}

export interface AcpJsonRpcError {
  readonly code: number;
  readonly message: string;
  readonly data?: unknown;
}

export class AcpRpcError extends Error {
  public readonly code: number;

  public constructor(code: number, message: string) {
    super(message);
    this.name = "AcpRpcError";
    this.code = code;
  }
}

export type AcpNotificationHandler = (
  method: string,
  params: Record<string, unknown>,
) => void;

export type AcpServerRequestHandler = (
  id: string | number,
  method: string,
  params: Record<string, unknown>,
) => void;

export type AcpCloseHandler = (error: Error) => void;

/**
 * Bidirectional JSON-RPC 2.0 NDJSON client over stdio for official `agy acp` (ACP v1).
 */
export class AcpClient {
  private readonly transportFactory: AcpTransportFactory;
  private transport: AcpTransport | null = null;
  private initPromise: Promise<void> | null = null;
  private nextId = 1;
  private lineBuffer = "";
  private readonly pending = new Map<number, PendingRpcRequest>();
  private notificationHandler: AcpNotificationHandler | null = null;
  private serverRequestHandler: AcpServerRequestHandler | null = null;
  private closeHandler: AcpCloseHandler | null = null;
  private sessionForkSupported = false;

  public constructor(transportFactory?: AcpTransportFactory) {
    this.transportFactory =
      transportFactory ?? (() => new StdioAcpTransport("agy", ["acp"]));
  }

  public setNotificationHandler(handler: AcpNotificationHandler | null): void {
    this.notificationHandler = handler;
  }

  public setServerRequestHandler(handler: AcpServerRequestHandler | null): void {
    this.serverRequestHandler = handler;
  }

  public setCloseHandler(handler: AcpCloseHandler | null): void {
    this.closeHandler = handler;
  }

  public isConnected(): boolean {
    return this.transport !== null || this.initPromise !== null;
  }

  public supportsSessionFork(): boolean {
    return this.sessionForkSupported;
  }

  public async ensureInitialized(): Promise<void> {
    if (this.initPromise) {
      return this.initPromise;
    }

    this.initPromise = (async () => {
      const transport = this.transportFactory();
      this.transport = transport;
      this.lineBuffer = "";

      transport.stdin.on("error", () => undefined);
      transport.stdout.setEncoding("utf8");
      transport.stdout.on("data", (chunk: string) => {
        this.handleChunk(chunk);
      });

      transport.onExit((code) => {
        if (this.transport !== transport) {
          return;
        }
        const tail = transport.getStderrTail?.();
        const detail = tail ? ` stderr=${tail.slice(-300)}` : "";
        this.handleTransportClosed(
          new Error(`agy acp process exited unexpectedly (code=${code ?? "null"}).${detail}`),
        );
      });

      const initResult = await this.requestRaw<Record<string, unknown>>("initialize", {
        protocolVersion: 1,
        clientCapabilities: {},
        clientInfo: {
          name: "pocket-agy-bridge",
          version: "0.1.0",
        },
      });
      const agentCaps =
        initResult && typeof initResult.agentCapabilities === "object" && initResult.agentCapabilities !== null
          ? (initResult.agentCapabilities as Record<string, unknown>)
          : null;
      const sessionCaps =
        agentCaps &&
        typeof (agentCaps.sessionCapabilities ?? agentCaps.session_capabilities) === "object" &&
        (agentCaps.sessionCapabilities ?? agentCaps.session_capabilities) !== null
          ? ((agentCaps.sessionCapabilities ?? agentCaps.session_capabilities) as Record<string, unknown>)
          : null;
      this.sessionForkSupported = Boolean(sessionCaps && "fork" in sessionCaps);
    })().catch((err) => {
      this.close();
      throw err;
    });

    return this.initPromise;
  }

  public async request<T = Record<string, unknown>>(
    method: string,
    params: Record<string, unknown> = {},
    timeoutMs: number = 0,
  ): Promise<T> {
    await this.ensureInitialized();
    return this.requestRaw<T>(method, params, timeoutMs);
  }

  public notify(method: string, params: Record<string, unknown> = {}): void {
    if (!this.transport) {
      return;
    }
    this.writeJson({
      jsonrpc: "2.0",
      method,
      params,
    });
  }

  public respond(id: string | number, result: unknown): void {
    if (!this.transport) {
      return;
    }
    this.writeJson({
      jsonrpc: "2.0",
      id,
      result,
    });
  }

  public respondError(id: string | number, code: number, message: string): void {
    if (!this.transport) {
      return;
    }
    this.writeJson({
      jsonrpc: "2.0",
      id,
      error: { code, message },
    });
  }

  public close(): void {
    const active = this.transport;
    this.transport = null;
    this.initPromise = null;
    this.sessionForkSupported = false;
    this.lineBuffer = "";
    this.rejectAllPending(new Error("ACP client closed."));
    try {
      active?.close();
    } catch {
      // Ignore shutdown errors
    }
  }

  private requestRaw<T = Record<string, unknown>>(
    method: string,
    params: Record<string, unknown>,
    timeoutMs: number = 30_000,
  ): Promise<T> {
    if (!this.transport) {
      return Promise.reject(new Error("ACP transport is not connected."));
    }

    const id = this.nextId;
    this.nextId += 1;

    return new Promise<T>((resolve, reject) => {
      const timer =
        timeoutMs > 0
          ? setTimeout(() => {
              this.pending.delete(id);
              reject(new Error(`ACP RPC timed out after ${timeoutMs}ms: ${method}`));
            }, timeoutMs)
          : null;

      this.pending.set(id, {
        resolve: (value) => resolve(value as T),
        reject,
        timer,
      });

      try {
        this.writeJson({
          jsonrpc: "2.0",
          id,
          method,
          params,
        });
      } catch (err) {
        if (timer) {
          clearTimeout(timer);
        }
        this.pending.delete(id);
        reject(err instanceof Error ? err : new Error(String(err)));
      }
    });
  }

  private writeJson(payload: Record<string, unknown>): void {
    if (!this.transport) {
      throw new Error("ACP transport is not open.");
    }
    this.transport.stdin.write(`${JSON.stringify(payload)}\n`);
  }

  private handleChunk(chunk: string): void {
    this.lineBuffer += chunk;
    let start = 0;
    let newlineIndex = this.lineBuffer.indexOf("\n", start);
    while (newlineIndex >= 0) {
      const line = this.lineBuffer.slice(start, newlineIndex).trim();
      start = newlineIndex + 1;
      if (line.length > 0) {
        this.handleLine(line);
      }
      newlineIndex = this.lineBuffer.indexOf("\n", start);
    }
    if (start > 0) {
      this.lineBuffer = this.lineBuffer.slice(start);
    }
  }

  private handleLine(line: string): void {
    let message: Record<string, unknown>;
    try {
      const parsed: unknown = JSON.parse(line);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        return;
      }
      message = parsed as Record<string, unknown>;
    } catch {
      return;
    }

    const hasId =
      typeof message.id === "number" || typeof message.id === "string";
    const hasMethod = typeof message.method === "string";

    // Response to one of our outgoing requests
    if (hasId && !hasMethod) {
      const numId = typeof message.id === "number" ? message.id : Number(message.id);
      const pending = this.pending.get(numId);
      if (!pending) {
        return;
      }
      this.pending.delete(numId);
      if (pending.timer) {
        clearTimeout(pending.timer);
      }
      if (message.error && typeof message.error === "object") {
        const rpcErr = message.error as Partial<AcpJsonRpcError>;
        pending.reject(
          new AcpRpcError(
            typeof rpcErr.code === "number" ? rpcErr.code : -32000,
            typeof rpcErr.message === "string"
              ? rpcErr.message
              : "ACP RPC error.",
          ),
        );
      } else {
        pending.resolve(message.result);
      }
      return;
    }

    const params =
      message.params && typeof message.params === "object" && !Array.isArray(message.params)
        ? (message.params as Record<string, unknown>)
        : {};

    // Incoming server -> client request (e.g. session/request_permission)
    if (hasId && hasMethod) {
      if (this.serverRequestHandler) {
        this.serverRequestHandler(
          message.id as string | number,
          message.method as string,
          params,
        );
      } else {
        this.respondError(
          message.id as string | number,
          -32601,
          `Unhandled client method: ${String(message.method)}`,
        );
      }
      return;
    }

    // Incoming notification (e.g. session/update)
    if (hasMethod) {
      this.notificationHandler?.(message.method as string, params);
    }
  }

  private handleTransportClosed(error: Error): void {
    this.transport = null;
    this.initPromise = null;
    this.rejectAllPending(error);
    try {
      this.closeHandler?.(error);
    } catch {
      // Isolate close listener errors
    }
  }

  private rejectAllPending(error: Error): void {
    for (const [, entry] of this.pending) {
      if (entry.timer) {
        clearTimeout(entry.timer);
      }
      entry.reject(error);
    }
    this.pending.clear();
  }
}
