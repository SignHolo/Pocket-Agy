import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";

export interface AutomationItem {
  readonly id: string;
  readonly displayName: string;
  readonly description: string;
  readonly enabled: boolean;
  readonly isScheduled: boolean;
  readonly cronExpression: string | null;
  readonly restartPolicy: string;
  readonly projectId: string | null;
  readonly isSelf: boolean;
}

export class AutomationNotFoundError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "AutomationNotFoundError";
  }
}

export class AutomationProtectedError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "AutomationProtectedError";
  }
}

interface RawSidecarJson {
  display_name?: unknown;
  description?: unknown;
  builtin?: unknown;
  args?: unknown;
  restart_policy?: unknown;
}

interface GlobalSidecarEntry {
  enabled?: unknown;
  projectId?: unknown;
}

interface GlobalConfigShape {
  sidecars?: Record<string, GlobalSidecarEntry>;
  [key: string]: unknown;
}

function assertSafeSidecarId(id: string): void {
  if (
    !id ||
    id === "." ||
    id === ".." ||
    id.includes("/") ||
    id.includes("\\") ||
    id.includes("\0") ||
    /\s/.test(id)
  ) {
    throw new AutomationNotFoundError(`Invalid automation id '${id}'.`);
  }
}

async function readGlobalConfig(globalConfigPath: string): Promise<GlobalConfigShape> {
  try {
    const raw = await fs.readFile(globalConfigPath, "utf8");
    const parsed = JSON.parse(raw) as unknown;
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as GlobalConfigShape;
    }
  } catch {
    // Missing or unreadable config treated as empty
  }
  return {};
}

export async function listAutomations(
  sidecarsDir: string,
  globalConfigPath: string,
): Promise<AutomationItem[]> {
  let entries;
  try {
    entries = await fs.readdir(sidecarsDir, { withFileTypes: true });
  } catch {
    return [];
  }

  const globalConfig = await readGlobalConfig(globalConfigPath);
  const sidecarSettings = globalConfig.sidecars ?? {};
  const results: AutomationItem[] = [];

  for (const entry of entries) {
    if (!entry.isDirectory() || entry.name.startsWith(".")) {
      continue;
    }
    const id = entry.name;
    const manifestPath = path.join(sidecarsDir, id, "sidecar.json");
    let raw: RawSidecarJson;
    try {
      raw = JSON.parse(await fs.readFile(manifestPath, "utf8")) as RawSidecarJson;
    } catch {
      continue;
    }

    const configEntry = sidecarSettings[id];
    const enabled = Boolean(configEntry?.enabled === true);
    const projectId =
      typeof configEntry?.projectId === "string" && configEntry.projectId.length > 0
        ? configEntry.projectId
        : null;
    const isScheduled = raw.builtin === "schedule";
    const args = Array.isArray(raw.args) ? raw.args : [];
    const cronExpression =
      isScheduled && typeof args[0] === "string" && args[0].length > 0
        ? args[0]
        : null;

    results.push({
      id,
      displayName:
        typeof raw.display_name === "string" && raw.display_name.trim().length > 0
          ? raw.display_name.trim()
          : id,
      description:
        typeof raw.description === "string" ? raw.description.trim() : "",
      enabled,
      isScheduled,
      cronExpression,
      restartPolicy:
        typeof raw.restart_policy === "string" ? raw.restart_policy : "always",
      projectId,
      isSelf: id === "pocket-agy",
    });
  }

  return results.sort((a, b) => a.displayName.localeCompare(b.displayName));
}

let configWriteQueue: Promise<void> = Promise.resolve();

export async function setAutomationEnabled(
  sidecarsDir: string,
  globalConfigPath: string,
  automationId: string,
  enabled: boolean,
): Promise<AutomationItem> {
  assertSafeSidecarId(automationId);
  if (automationId === "pocket-agy" && !enabled) {
    throw new AutomationProtectedError(
      "Cannot disable the active pocket-agy bridge sidecar remotely.",
    );
  }

  const runWrite = configWriteQueue.then(async () => {
    const globalConfig = await readGlobalConfig(globalConfigPath);
    const existing = await listAutomations(sidecarsDir, globalConfigPath);
    const target = existing.find((item) => item.id === automationId);
    if (!target) {
      throw new AutomationNotFoundError(`Automation '${automationId}' was not found.`);
    }

    const sidecars =
      globalConfig.sidecars && typeof globalConfig.sidecars === "object"
        ? { ...globalConfig.sidecars }
        : {};
    sidecars[automationId] = {
      ...(sidecars[automationId] ?? {}),
      enabled,
    };
    const updatedConfig: GlobalConfigShape = {
      ...globalConfig,
      sidecars,
    };

    await fs.mkdir(path.dirname(globalConfigPath), { recursive: true });
    const tmpPath = `${globalConfigPath}.${process.pid}.${crypto.randomBytes(6).toString("hex")}.tmp`;
    try {
      await fs.writeFile(tmpPath, `${JSON.stringify(updatedConfig, null, 2)}\n`, "utf8");
      await fs.rename(tmpPath, globalConfigPath);
    } catch (err) {
      await fs.rm(tmpPath, { force: true }).catch(() => undefined);
      throw err;
    }

    return {
      ...target,
      enabled,
    };
  });

  configWriteQueue = runWrite.then(() => undefined, () => undefined);
  return runWrite;
}
