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
  const runs: CrowdControlRunItem[] = [];
  const seenRunIds = new Set<string>();

  for (const project of projects) {
    for (const folder of project.folders) {
      const runsDir = path.join(folder, ".crowd-control", "runs");
      let runEntries;
      try {
        runEntries = await fs.readdir(runsDir, { withFileTypes: true });
      } catch {
        continue;
      }

      for (const entry of runEntries) {
        if (!entry.isDirectory() || entry.name.startsWith(".")) {
          continue;
        }
        const runId = entry.name;
        if (seenRunIds.has(runId)) {
          continue;
        }
        const dashboardPath = path.join(runsDir, runId, "dashboard.md");
        try {
          const stat = await fs.stat(dashboardPath);
          if (!stat.isFile() || stat.size > MAX_DASHBOARD_BYTES) {
            continue;
          }
          const content = await fs.readFile(dashboardPath, "utf8");
          seenRunIds.add(runId);
          runs.push({
            runId,
            projectId: project.id,
            projectName: project.name,
            status: extractStatusFromDashboard(content),
            updatedAt: stat.mtime.toISOString(),
            summaryMarkdown: content.trim(),
          });
        } catch {
          // Skip missing/unreadable dashboards
        }
      }
    }
  }

  return runs
    .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))
    .slice(0, MAX_RUNS);
}
