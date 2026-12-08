import { PassThrough } from "node:stream";
import { describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import type { AcpTransport } from "../src/engines/acp/acpClient.js";
import { AcpEngine, type AcpBridgeEvent } from "../src/engines/acp/index.js";
import { createServer } from "../src/server.js";

class MockAcpTransport implements AcpTransport {
  public readonly stdin = new PassThrough();
  public readonly stdout = new PassThrough();
  public readonly received: Record<string, unknown>[] = [];
  private exitListener: ((code: number | null, signal: NodeJS.Signals | null) => void) | null =
    null;
  private buffer = "";

  public constructor(
    private readonly onClientMessage: (
      msg: Record<string, unknown>,
      send: (payload: Record<string, unknown>) => void,
    ) => void,
  ) {
    this.stdin.setEncoding("utf8");
    this.stdin.on("data", (chunk: string) => {
      this.buffer += chunk;
      let idx = this.buffer.indexOf("\n");
      while (idx >= 0) {
        const line = this.buffer.slice(0, idx).trim();
        this.buffer = this.buffer.slice(idx + 1);
        if (line.length > 0) {
          const parsed = JSON.parse(line) as Record<string, unknown>;
          this.received.push(parsed);
          this.onClientMessage(parsed, (payload) => this.pushFromServer(payload));
        }
        idx = this.buffer.indexOf("\n");
      }
    });
  }

  public pushFromServer(payload: Record<string, unknown>): void {
    this.stdout.write(`${JSON.stringify(payload)}\n`);
  }

  public close(): void {
    this.stdin.end();
    this.stdout.end();
  }

  public onExit(
    listener: (code: number | null, signal: NodeJS.Signals | null) => void,
  ): void {
    this.exitListener = listener;
  }

  public triggerExit(code: number): void {
    this.exitListener?.(code, null);
  }
}

async function waitFor(
  predicate: () => boolean,
  timeoutMs: number = 2_000,
): Promise<void> {
  const start = Date.now();
  while (!predicate()) {
    if (Date.now() - start > timeoutMs) {
      throw new Error("Timed out waiting for condition.");
    }
    await new Promise((r) => setTimeout(r, 15));
  }
}

describe("AcpEngine & Interactive ACP routes", () => {
  it("streams text/thinking deltas, tool calls, permission decisions, elicitations, and cancel", async () => {
    let promptRpcId: number | null = null;
    let transportRef: MockAcpTransport | null = null;
    const clientResponses: Record<string, unknown>[] = [];

    const transportFactory = () => {
      transportRef = new MockAcpTransport((msg, send) => {
        const id = msg.id as number | undefined;
        const method = msg.method as string | undefined;

        if (!method && id !== undefined) {
          clientResponses.push(msg);
          return;
        }

        if (method === "initialize") {
          send({ jsonrpc: "2.0", id, result: { protocolVersion: 1 } });
          return;
        }
        if (method === "session/new") {
          send({ jsonrpc: "2.0", id, result: { sessionId: "acp-sess-1" } });
          return;
        }
        if (method === "session/set_config_option") {
          send({ jsonrpc: "2.0", id, result: {} });
          return;
        }
        if (method === "session/prompt") {
          promptRpcId = id ?? null;
          send({
            jsonrpc: "2.0",
            method: "session/update",
            params: {
              sessionId: "acp-sess-1",
              update: {
                sessionUpdate: "agent_thought_chunk",
                content: { type: "text", text: "Planning fix..." },
              },
            },
          });
          send({
            jsonrpc: "2.0",
            method: "session/update",
            params: {
              sessionId: "acp-sess-1",
              update: {
                sessionUpdate: "agent_message_chunk",
                content: { type: "text", text: "Hello " },
              },
            },
          });
          send({
            jsonrpc: "2.0",
            method: "session/update",
            params: {
              sessionId: "acp-sess-1",
              update: {
                sessionUpdate: "tool_call",
                toolCallId: "tc-1",
                title: "Run tests",
                status: "in_progress",
                rawInput: { CommandLine: "pnpm test" },
              },
            },
          });
          send({
            jsonrpc: "2.0",
            id: 901,
            method: "session/request_permission",
            params: {
              sessionId: "acp-sess-1",
              toolCall: { title: "run_command", rawInput: { CommandLine: "pnpm test" } },
              options: [
                { optionId: "opt-allow-once", kind: "allow_once" },
                { optionId: "opt-reject", kind: "reject_once" },
              ],
            },
          });
          send({
            jsonrpc: "2.0",
            id: 902,
            method: "session/elicit",
            params: {
              sessionId: "acp-sess-1",
              questions: [
                {
                  id: "target",
                  question: "Pick target",
                  options: ["Debug", "Release"],
                  isMultiSelect: false,
                },
              ],
            },
          });
        }
      });
      return transportRef;
    };

    const acpEngine = new AcpEngine({ transportFactory });
    const events: AcpBridgeEvent[] = [];
    acpEngine.onEvent((ev) => events.push(ev));

    const config = loadConfig({ POCKET_AGY_LOG_LEVEL: "silent" });
    const { app, pairing } = await createServer(config, { acpEngine });

    try {
      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Test Phone", platform: "android" },
      });
      const { accessToken } = pairRes.json() as { accessToken: string };
      const auth = { authorization: `Bearer ${accessToken}` };

      const createRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations",
        headers: auth,
        payload: {
          engine: "acp",
          title: "Interactive Test",
          prompt: "Run tests",
        },
      });
      expect(createRes.statusCode).toBe(201);
      expect(createRes.json()).toMatchObject({
        id: "acp-sess-1",
        engine: "acp",
        capabilities: {
          tokenStreaming: true,
          canApproveTools: true,
          canAnswerQuestions: true,
          canCancelTurn: true,
        },
      });

      await waitFor(() =>
        events.some((e) => e.type === "acp.permission_request") &&
        events.some((e) => e.type === "acp.elicitation_request"),
      );

      expect(events.some((e) => e.type === "acp.delta" && e.channel === "thinking")).toBe(true);
      expect(events.some((e) => e.type === "acp.delta" && e.channel === "text" && e.delta === "Hello ")).toBe(true);
      expect(events.some((e) => e.type === "acp.tool_call" && e.toolCallId === "tc-1")).toBe(true);

      const permEv = events.find((e) => e.type === "acp.permission_request");
      expect(permEv?.type).toBe("acp.permission_request");
      if (permEv?.type === "acp.permission_request") {
        const permRes = await app.inject({
          method: "POST",
          url: `/api/v1/conversations/acp-sess-1/permissions/${permEv.requestId}`,
          headers: auth,
          payload: { decision: "allow_once" },
        });
        expect(permRes.statusCode).toBe(200);
      }

      const elicitEv = events.find((e) => e.type === "acp.elicitation_request");
      expect(elicitEv?.type).toBe("acp.elicitation_request");
      if (elicitEv?.type === "acp.elicitation_request") {
        const elicitRes = await app.inject({
          method: "POST",
          url: `/api/v1/conversations/acp-sess-1/elicitations/${elicitEv.requestId}`,
          headers: auth,
          payload: { answers: { target: "Debug" } },
        });
        expect(elicitRes.statusCode).toBe(200);
      }

      await waitFor(() => clientResponses.length >= 2);
      expect(clientResponses).toContainEqual({
        jsonrpc: "2.0",
        id: 901,
        result: { outcome: { outcome: "selected", optionId: "opt-allow-once" } },
      });
      expect(clientResponses).toContainEqual({
        jsonrpc: "2.0",
        id: 902,
        result: { action: "accept", content: { target: "Debug" } },
      });

      // Mid-turn cancel works on ACP
      const cancelRes = await app.inject({
        method: "POST",
        url: "/api/v1/conversations/acp-sess-1/cancel",
        headers: auth,
      });
      expect(cancelRes.statusCode).toBe(202);
      await waitFor(() =>
        (transportRef?.received ?? []).some((m) => m.method === "session/cancel"),
      );

      // Finish prompt RPC turn and verify finalized assistant transcript step
      transportRef!.pushFromServer({
        jsonrpc: "2.0",
        id: promptRpcId,
        result: { stopReason: "end_turn" },
      });

      await waitFor(() =>
        events.some(
          (e) =>
            e.type === "conversation.state" &&
            e.conversationId === "acp-sess-1" &&
            e.runState === "RUN_STATE_IDLE",
        ),
      );

      const transcriptRes = await app.inject({
        method: "GET",
        url: "/api/v1/conversations/acp-sess-1/transcript",
        headers: auth,
      });
      expect(transcriptRes.statusCode).toBe(200);
      const { steps } = transcriptRes.json() as {
        steps: Array<{ role: string; content: string | null; thinking: string | null }>;
      };
      expect(steps).toHaveLength(2);
      expect(steps[0]?.role).toBe("user");
      expect(steps[1]).toMatchObject({
        role: "assistant",
        content: "Hello ",
        thinking: "Planning fix...",
      });
    } finally {
      await app.close();
    }
  });
});
