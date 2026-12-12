import fs from "node:fs/promises";
import path from "node:path";
import { loadProjects } from "./projectRegistry.js";

export interface PluginItem {
  readonly id: string;
  readonly name: string;
  readonly description: string;
  readonly version: string | null;
  readonly enabled: boolean;
  readonly hasUiPanel: boolean;
}

export interface CrowdControlRunItem {
  readonly runId: string;
  readonly projectId: string;
  readonly projectName: string;
  readonly status: string;
  readonly updatedAt: string;
  readonly summaryMarkdown: string;
}

const MAX_DASHBOARD_BYTES = 64 * 1024;
const MAX_RUNS = 20;

interface RawPluginManifest {
  name?: unknown;
  displayName?: unknown;
  description?: unknown;
  version?: unknown;
  ui?: unknown;
  panels?: unknown;
}

export async function listPlugins(
  pluginsDir: string,
  globalConfigPath: string,
): Promise<PluginItem[]> {
  let entries;
  try {
    entries = await fs.readdir(pluginsDir, { withFileTypes: true });
  } catch {
    return [];
  }

  let pluginSettings: Record<string, { enabled?: unknown }> = {};
  try {
    const rawCfg = JSON.parse(await fs.readFile(globalConfigPath, "utf8")) as {
      plugins?: Record<string, { enabled?: unknown }>;
    };
    if (rawCfg.plugins && typeof rawCfg.plugins === "object") {
      pluginSettings = rawCfg.plugins;
    }
  } catch {
    // Default enabled unless explicitly disabled in config.json
  }

  const plugins: PluginItem[] = [];

  for (const entry of entries) {
    if (!entry.isDirectory() || entry.name.startsWith(".")) {
      continue;
    }
    const id = entry.name;
    const manifestPath = path.join(pluginsDir, id, "plugin.json");
    let manifest: RawPluginManifest = {};
    try {
      manifest = JSON.parse(await fs.readFile(manifestPath, "utf8")) as RawPluginManifest;
    } catch {
      // Allow plugins without a root plugin.json
    }

    const cfg = pluginSettings[id];
    const enabled = cfg?.enabled === undefined ? true : Boolean(cfg.enabled);
    const hasUiPanel = Boolean(manifest.ui || manifest.panels || id === "crowd-control");

    plugins.push({
      id,
      name:
        typeof manifest.displayName === "string" && manifest.displayName.trim().length > 0
          ? manifest.displayName.trim()
          : typeof manifest.name === "string" && manifest.name.trim().length > 0
            ? manifest.name.trim()
            : id,
      description:
        typeof manifest.description === "string" ? manifest.description.trim() : "",
      version: typeof manifest.version === "string" ? manifest.version : null,
      enabled,
      hasUiPanel,
    });
  }

  return plugins.sort((a, b) => a.name.localeCompare(b.name));
}

function extractStatusFromDashboard(markdown: string): string {
  const match = markdown.match(/status[:\s*]+([A-Z_]+)/i);
  if (match?.[1]) {
    return match[1].toUpperCase();
  }
  return "UNKNOWN";
}

export async function listCrowdControlRuns(
  projectsDir: string,
): Promise<CrowdControlRunItem[]> {
  const projects = await loadProjects(projectsDir);
  interface CandidateRun {
    readonly runId: string;
    readonly projectId: string;
    readonly projectName: string;
    readonly dashboardPath: string;
    readonly mtimeMs: number;
    readonly updatedAt: string;
  }

  const candidates: CandidateRun[] = [];
  const seenRunIds = new Set<string>();

  await Promise.all(
    projects.map(async (project) => {
      await Promise.all(
        project.folders.map(async (folder) => {
          const runsDir = path.join(folder, ".crowd-control", "runs");
          let runEntries;
          try {
            runEntries = await fs.readdir(runsDir, { withFileTypes: true });
          } catch {
            return;
          }

          await Promise.all(
            runEntries.map(async (entry) => {
              if (!entry.isDirectory() || entry.name.startsWith(".")) {
                return;
              }
              const runId = entry.name;
              const dashboardPath = path.join(runsDir, runId, "dashboard.md");
              try {
                const stat = await fs.stat(dashboardPath);
                if (!stat.isFile() || stat.size > MAX_DASHBOARD_BYTES) {
                  return;
                }
                if (seenRunIds.has(runId)) {
                  return;
                }
                seenRunIds.add(runId);
                candidates.push({
                  runId,
                  projectId: project.id,
                  projectName: project.name,
                  dashboardPath,
                  mtimeMs: stat.mtimeMs,
                  updatedAt: stat.mtime.toISOString(),
                });
              } catch {
                // Skip missing/unreadable dashboards
              }
            }),
          );
        }),
      );
    }),
  );

  // Only read the top MAX_RUNS newest dashboards instead of reading all historical runs
  const topCandidates = candidates
    .sort((a, b) => b.mtimeMs - a.mtimeMs || b.updatedAt.localeCompare(a.updatedAt))
    .slice(0, MAX_RUNS);

  const loaded = await Promise.all(
    topCandidates.map(async (c): Promise<CrowdControlRunItem | null> => {
      try {
        const content = await fs.readFile(c.dashboardPath, "utf8");
        return {
          runId: c.runId,
          projectId: c.projectId,
          projectName: c.projectName,
          status: extractStatusFromDashboard(content),
          updatedAt: c.updatedAt,
          summaryMarkdown: content.trim(),
        };
      } catch {
        return null;
      }
    }),
  );

  return loaded.filter((item): item is CrowdControlRunItem => item !== null);
}
