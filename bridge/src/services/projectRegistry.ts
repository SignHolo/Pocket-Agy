import fs from "node:fs/promises";
import path from "node:path";
import { z } from "zod";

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
 * Reads official Antigravity 2.0 project descriptors from ~/.gemini/config/projects/*.json.
 */
export async function loadProjects(projectsDir: string): Promise<ProjectItem[]> {
  let entries: string[];
  try {
    entries = await fs.readdir(projectsDir);
  } catch {
    return [];
  }

  const jsonFiles = entries.filter((name) => name.endsWith(".json"));
  const projects: ProjectItem[] = [];

  for (const file of jsonFiles) {
    try {
      const raw = await fs.readFile(path.join(projectsDir, file), "utf8");
      const parsed = rawProjectSchema.safeParse(JSON.parse(raw));
      if (!parsed.success) {
        continue;
      }
      const folders = (parsed.data.projectResources?.resources ?? [])
        .map((res) => res.folderUri ?? res.gitFolder?.folderUri)
        .filter((uri): uri is string => typeof uri === "string" && uri.length > 0)
        .map(fileUriToLocalPath);

      projects.push({
        id: parsed.data.id,
        name: parsed.data.name,
        folders,
        isWorkspaceOnly: parsed.data.isWorkspaceOnly ?? false,
      });
    } catch {
      // Skip malformed or transient files without breaking the listing
    }
  }

  return projects.sort((a, b) => a.name.localeCompare(b.name));
}
