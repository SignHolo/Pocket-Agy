import fs from "node:fs/promises";
import path from "node:path";
import { z } from "zod";
import type { ProjectPrefsStore } from "./projectPrefsStore.js";

const rawProjectSchema = z.object({
  id: z.string().min(1),
  name: z.string().min(1),
  isWorkspaceOnly: z.boolean().optional(),
  projectResources: z
    .object({
      resources: z
        .array(
          z.object({
            folderUri: z.string().optional(),
            gitFolder: z
              .object({
                folderUri: z.string().optional(),
              })
              .optional(),
          }),
        )
        .optional(),
    })
    .optional(),
});

export interface ProjectItem {
  readonly id: string;
  readonly name: string;
  readonly folders: readonly string[];
  readonly isWorkspaceOnly: boolean;
  readonly pinned?: boolean;
  readonly starred?: boolean;
}

export function applyProjectPreferences(
  projects: readonly ProjectItem[],
  prefsStore?: ProjectPrefsStore,
): ProjectItem[] {
  return projects.map((project) => {
    const pref = prefsStore?.get(project.id);
    return {
      ...project,
      pinned: pref?.pinned ?? project.pinned ?? false,
      starred: pref?.starred ?? project.starred ?? false,
    };
  });
}

export interface LoadProjectsOptions {
  readonly bypassCache?: boolean | undefined;
}

interface CachedProjectsEntry {
  readonly items: ProjectItem[];
  readonly fetchedAtMs: number;
  readonly dirMtimeMs: number;
}

const PROJECTS_CACHE_TTL_MS = 15_000;
const projectsCache = new Map<string, CachedProjectsEntry>();

export function invalidateProjectsCache(projectsDir?: string): void {
  if (projectsDir) {
    projectsCache.delete(path.resolve(projectsDir));
  } else {
    projectsCache.clear();
  }
}

function fileUriToLocalPath(uri: string): string {
  if (!uri.startsWith("file://")) {
    return uri;
  }
  try {
    const parsed = new URL(uri);
    const decoded = decodeURIComponent(parsed.pathname);
    // Normalize Windows drive URIs like /c:/Users/... -> c:/Users/...
    return /^\/[a-zA-Z]:/.test(decoded) ? decoded.slice(1) : decoded;
  } catch {
    return uri;
  }
}

/**
 * Reads official Antigravity 2.0 project descriptors from ~/.gemini/config/projects/*.json
 * with directory-mtime validated in-memory caching and parallel file reads.
 */
export async function loadProjects(
  projectsDir: string,
  options: LoadProjectsOptions = {},
): Promise<ProjectItem[]> {
  const resolvedDir = path.resolve(projectsDir);
  let dirMtimeMs = 0;
  try {
    dirMtimeMs = (await fs.stat(resolvedDir)).mtimeMs;
  } catch {
    projectsCache.delete(resolvedDir);
    return [];
  }

  const cached = projectsCache.get(resolvedDir);
  if (
    !options.bypassCache &&
    cached &&
    cached.dirMtimeMs === dirMtimeMs &&
    Date.now() - cached.fetchedAtMs < PROJECTS_CACHE_TTL_MS
  ) {
    return cached.items;
  }

  let entries: string[];
  try {
    entries = await fs.readdir(resolvedDir);
  } catch {
    return [];
  }

  const jsonFiles = entries.filter((name) => name.endsWith(".json"));
  const parsedItems = await Promise.all(
    jsonFiles.map(async (file): Promise<ProjectItem | null> => {
      try {
        const raw = await fs.readFile(path.join(resolvedDir, file), "utf8");
        const parsed = rawProjectSchema.safeParse(JSON.parse(raw));
        if (!parsed.success) {
          return null;
        }
        const folders = (parsed.data.projectResources?.resources ?? [])
          .map((res) => res.folderUri ?? res.gitFolder?.folderUri)
          .filter((uri): uri is string => typeof uri === "string" && uri.length > 0)
          .map(fileUriToLocalPath);

        return {
          id: parsed.data.id,
          name: parsed.data.name,
          folders,
          isWorkspaceOnly: parsed.data.isWorkspaceOnly ?? false,
        };
      } catch {
        // Skip malformed or transient files without breaking the listing
        return null;
      }
    }),
  );

  const projects = parsedItems
    .filter((item): item is ProjectItem => item !== null)
    .sort((a, b) => a.name.localeCompare(b.name));

  projectsCache.set(resolvedDir, {
    items: projects,
    fetchedAtMs: Date.now(),
    dirMtimeMs,
  });

  return projects;
}
