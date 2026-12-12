import fsSync, { type Dirent } from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import {
  assertSafeConversationId,
  type TranscriptStep,
} from "./transcriptReader.js";

export interface ArtifactItem {
  readonly path: string;
  readonly name: string;
  readonly mimeType: string | null;
  readonly sizeBytes: number;
  readonly updatedAt: string;
}

export interface SubagentOverviewItem {
  readonly id: string;
  readonly role: string;
  readonly status: string;
}

export interface ConversationOverview {
  readonly conversationId: string;
  readonly artifacts: readonly ArtifactItem[];
  readonly modifiedFiles: readonly string[];
  readonly subagents: readonly SubagentOverviewItem[];
}

export interface ArtifactFileContent {
  readonly path: string;
  readonly name: string;
  readonly mimeType: string;
  readonly sizeBytes: number;
  readonly updatedAt: string;
  readonly content: Buffer;
}

export interface ArtifactStreamDescriptor {
  readonly path: string;
  readonly name: string;
  readonly mimeType: string;
  readonly sizeBytes: number;
  readonly updatedAt: string;
  readonly etag: string;
  readonly createReadStream: () => fsSync.ReadStream;
}

const MIME_BY_EXT: Record<string, string> = {
  ".md": "text/markdown",
  ".json": "application/json",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".svg": "image/svg+xml",
  ".txt": "text/plain",
};

export function inferMimeType(filePath: string): string {
  const ext = path.extname(filePath).toLowerCase();
  return MIME_BY_EXT[ext] ?? "application/octet-stream";
}

function isExcludedEntryName(name: string): boolean {
  return name.startsWith(".") || name === "scratch";
}

function unwrapArgString(value: unknown): string | null {
  if (typeof value !== "string") {
    return null;
  }
  const trimmed = value.trim();
  if (trimmed.startsWith('"') && trimmed.endsWith('"') && trimmed.length >= 2) {
    try {
      const parsed: unknown = JSON.parse(trimmed);
      if (typeof parsed === "string") {
        return parsed;
      }
    } catch {
      // Keep original string if not a JSON-encoded string literal
    }
  }
  return value;
}

function parseArgsObject(argsJson: string | null): Record<string, unknown> | null {
  if (!argsJson) {
    return null;
  }
  try {
    const parsed: unknown = JSON.parse(argsJson);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    return null;
  }
  return null;
}

async function scanArtifactsRecursive(
  rootDir: string,
  currentDir: string,
  items: ArtifactItem[],
): Promise<void> {
  let entries: Dirent[];
  try {
    entries = await fs.readdir(currentDir, { withFileTypes: true });
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code === "ENOENT") {
      return;
    }
    throw err;
  }

  const subdirs: string[] = [];
  const fileEntries: Array<{ readonly fullPath: string; readonly name: string }> = [];

  for (const entry of entries) {
    if (isExcludedEntryName(entry.name) || entry.isSymbolicLink()) {
      continue;
    }

    const fullPath = path.join(currentDir, entry.name);
    if (entry.isDirectory()) {
      subdirs.push(fullPath);
    } else if (entry.isFile()) {
      fileEntries.push({ fullPath, name: entry.name });
    }
  }

  await Promise.all([
    ...fileEntries.map(async ({ fullPath, name }) => {
      try {
        const stat = await fs.stat(fullPath);
        const rel = path.relative(rootDir, fullPath).split(path.sep).join("/");
        items.push({
          path: rel,
          name,
          mimeType: inferMimeType(name),
          sizeBytes: stat.size,
          updatedAt: stat.mtime.toISOString(),
        });
      } catch {
        // Skip transient or unreadable files without failing overview generation
      }
    }),
    ...subdirs.map((subDir) => scanArtifactsRecursive(rootDir, subDir, items)),
  ]);
}

function extractOverviewFromSteps(steps: readonly TranscriptStep[]): {
  modifiedFiles: string[];
  subagents: SubagentOverviewItem[];
} {
  const modifiedSet = new Set<string>();
  const subagentsMap = new Map<string, SubagentOverviewItem>();
  let subagentCounter = 0;

  for (const step of steps) {
    for (const toolCall of step.toolCalls) {
      const args = parseArgsObject(toolCall.argsJson);
      if (toolCall.name === "write_file" || toolCall.name === "edit_file") {
        const rawPath = unwrapArgString(args?.Path ?? args?.path);
        if (rawPath && rawPath.trim().length > 0) {
          modifiedSet.add(rawPath.trim());
        }
      } else if (toolCall.name === "invoke_subagent") {
        subagentCounter += 1;
        const id = toolCall.id ?? `subagent-${step.stepIndex}-${subagentCounter}`;
        const role =
          unwrapArgString(args?.Role ?? args?.role ?? args?.TypeName ?? args?.typeName) ??
          "Subagent";
        subagentsMap.set(id, {
          id,
          role,
          status: toolCall.status,
        });
      }
    }
  }

  return {
    modifiedFiles: Array.from(modifiedSet),
    subagents: Array.from(subagentsMap.values()),
  };
}

/**
 * Lists safe read-only artifacts under `<brainDir>/<conversationId>/`
 * (excluding dotfiles/dotdirs like `.system_generated` and `scratch/`),
 * and optionally extracts modified files and subagent invocations from transcript steps.
 */
export async function listConversationOverview(
  brainDir: string,
  conversationId: string,
  steps?: readonly TranscriptStep[],
): Promise<ConversationOverview> {
  assertSafeConversationId(conversationId);
  const convDir = path.resolve(brainDir, conversationId);
  const artifacts: ArtifactItem[] = [];

  await scanArtifactsRecursive(convDir, convDir, artifacts);
  artifacts.sort((a, b) => a.path.localeCompare(b.path));

  const extracted = steps
    ? extractOverviewFromSteps(steps)
    : { modifiedFiles: [], subagents: [] };

  return {
    conversationId,
    artifacts,
    modifiedFiles: extracted.modifiedFiles,
    subagents: extracted.subagents,
  };
}

async function resolveSafeArtifactPath(
  brainDir: string,
  conversationId: string,
  relativePath: string,
): Promise<{
  readonly realTargetPath: string;
  readonly normalizedRel: string;
  readonly name: string;
  readonly stat: fsSync.Stats;
}> {
  assertSafeConversationId(conversationId);

  if (
    !relativePath ||
    relativePath.includes("\0") ||
    path.isAbsolute(relativePath) ||
    /^[a-zA-Z]:/.test(relativePath) ||
    relativePath.startsWith("/") ||
    relativePath.startsWith("\\")
  ) {
    throw new Error(`Invalid artifact path: ${relativePath}`);
  }

  const segments = relativePath.split(/[\\/]+/);
  if (
    segments.length === 0 ||
    segments.some(
      (seg) =>
        seg.length === 0 ||
        seg === "." ||
        seg === ".." ||
        isExcludedEntryName(seg),
    )
  ) {
    throw new Error(`Forbidden artifact path: ${relativePath}`);
  }

  const convDir = path.resolve(brainDir, conversationId);
  const targetPath = path.resolve(convDir, ...segments);
  const relCheck = path.relative(convDir, targetPath);

  if (
    !relCheck ||
    relCheck.startsWith("..") ||
    path.isAbsolute(relCheck)
  ) {
    throw new Error(`Artifact path escapes conversation root: ${relativePath}`);
  }

  // Verify realpath containment to guard against symlink escapes
  const [realConvDir, realTargetPath] = await Promise.all([
    fs.realpath(convDir),
    fs.realpath(targetPath),
  ]);
  const realRel = path.relative(realConvDir, realTargetPath);
  if (
    !realRel ||
    realRel.startsWith("..") ||
    path.isAbsolute(realRel) ||
    realRel.split(path.sep).some((seg) => isExcludedEntryName(seg))
  ) {
    throw new Error(`Artifact path escapes safe containment: ${relativePath}`);
  }

  const stat = await fs.stat(realTargetPath);
  if (!stat.isFile()) {
    throw new Error(`Artifact path is not a regular file: ${relativePath}`);
  }

  const normalizedRel = segments.join("/");
  const name = segments[segments.length - 1] ?? normalizedRel;
  return { realTargetPath, normalizedRel, name, stat };
}

/**
 * Opens a stream descriptor for an artifact file without buffering its full bytes in RAM.
 */
export async function openArtifactStream(
  brainDir: string,
  conversationId: string,
  relativePath: string,
): Promise<ArtifactStreamDescriptor> {
  const { realTargetPath, normalizedRel, name, stat } =
    await resolveSafeArtifactPath(brainDir, conversationId, relativePath);
  return {
    path: normalizedRel,
    name,
    mimeType: inferMimeType(name),
    sizeBytes: stat.size,
    updatedAt: stat.mtime.toISOString(),
    etag: `W/"${stat.size}-${Math.trunc(stat.mtimeMs)}"`,
    createReadStream: () => fsSync.createReadStream(realTargetPath),
  };
}

/**
 * Reads a single artifact file inside `<brainDir>/<conversationId>/`,
 * rejecting path traversal, hidden directories, and `scratch/`.
 */
export async function readArtifactFile(
  brainDir: string,
  conversationId: string,
  relativePath: string,
): Promise<ArtifactFileContent> {
  const { realTargetPath, normalizedRel, name, stat } =
    await resolveSafeArtifactPath(brainDir, conversationId, relativePath);
  const content = await fs.readFile(realTargetPath);

  return {
    path: normalizedRel,
    name,
    mimeType: inferMimeType(name),
    sizeBytes: stat.size,
    updatedAt: stat.mtime.toISOString(),
    content,
  };
}
