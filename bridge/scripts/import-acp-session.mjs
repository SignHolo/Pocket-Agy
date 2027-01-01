import fs from "node:fs/promises";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const bridgeRoot = path.resolve(__dirname, "..");

const ACP_CAPABILITIES = {
  tokenStreaming: true,
  canApproveTools: true,
  canAnswerQuestions: true,
  canCancelTurn: true,
  canSteerTurn: true,
};

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i];
    if (!token.startsWith("--")) {
      continue;
    }
    const key = token.slice(2);
    const next = argv[i + 1];
    if (next !== undefined && !next.startsWith("--")) {
      args[key] = next;
      i += 1;
    } else {
      args[key] = "true";
    }
  }
  return args;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const storePath = args["store"];
  const sessionId = args["session-id"];
  const brainDir = args["brain-dir"];
  const projectId = args["project-id"] || null;
  const cwd = args["cwd"] || process.cwd();
  const explicitTitle = args["title"] || null;

  if (!storePath || !sessionId || !brainDir) {
    console.error(
      "Usage: node import-acp-session.mjs --store <acp-sessions.json> --session-id <id> --brain-dir <dir> [--project-id <id>] [--cwd <dir>] [--title <title>]",
    );
    process.exit(1);
  }

  const readerUrl = pathToFileURL(
    path.join(bridgeRoot, "dist", "engines", "liveAgy2", "transcriptReader.js"),
  ).href;
  const { readTranscript } = await import(readerUrl);

  let steps = [];
  try {
    const page = await readTranscript(brainDir, sessionId);
    steps = Array.isArray(page?.steps) ? page.steps : [];
  } catch {
    steps = [];
  }

  const firstUserStep = steps.find(
    (s) => s.role === "user" && typeof s.content === "string" && s.content.trim().length > 0,
  );
  const firstStep = steps[0];
  const lastStep = steps[steps.length - 1];
  const now = new Date().toISOString();

  const derivedTitle =
    explicitTitle ||
    firstUserStep?.content?.trim().replace(/\s+/g, " ").slice(0, 60) ||
    `Imported Session ${sessionId.slice(0, 8)}`;

  let existingSessions = [];
  try {
    const raw = await fs.readFile(storePath, "utf8");
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed?.sessions)) {
      existingSessions = parsed.sessions;
    }
  } catch {
    existingSessions = [];
  }

  const prior = existingSessions.find((item) => item?.summary?.id === sessionId);
  const entry = {
    summary: {
      id: sessionId,
      engine: "acp",
      projectId: projectId ?? prior?.summary?.projectId ?? null,
      title: prior?.summary?.title || derivedTitle,
      summary: firstUserStep?.content?.trim().slice(0, 140) || prior?.summary?.summary || null,
      runState: "RUN_STATE_IDLE",
      pinned: Boolean(prior?.summary?.pinned ?? false),
      starred: Boolean(prior?.summary?.starred ?? false),
      archived: Boolean(prior?.summary?.archived ?? false),
      createdAt: firstStep?.createdAt || prior?.summary?.createdAt || now,
      updatedAt: lastStep?.createdAt || prior?.summary?.updatedAt || now,
      capabilities: ACP_CAPABILITIES,
    },
    steps,
    lastModel: lastStep?.model ?? prior?.lastModel ?? null,
    lastEffort: prior?.lastEffort ?? null,
    cwd,
    additionalDirectories: prior?.additionalDirectories ?? [],
  };

  const nextSessions = [
    ...existingSessions.filter((item) => item?.summary?.id !== sessionId),
    entry,
  ];

  await fs.mkdir(path.dirname(storePath), { recursive: true });
  const tmpPath = `${storePath}.tmp`;
  await fs.writeFile(
    tmpPath,
    JSON.stringify({ version: 1, sessions: nextSessions }, null, 2),
    "utf8",
  );
  await fs.rename(tmpPath, storePath);

  console.log(
    JSON.stringify({
      imported: sessionId,
      title: entry.summary.title,
      stepCount: steps.length,
      storePath,
    }),
  );
}

main().catch((err) => {
  console.error("Failed to import ACP session:", err);
  process.exit(1);
});
