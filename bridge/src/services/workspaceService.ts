import { execFile } from "node:child_process";
import fs from "node:fs/promises";
import path from "node:path";
import { promisify } from "node:util";
import { loadProjects } from "./projectRegistry.js";

const execFileAsync = promisify(execFile);

const SKIPPED_DIR_NAMES = new Set([
  ".git",
  "node_modules",
  ".gradle",
  ".crowd-control",
  "build",
  "dist",
]);

const SENSITIVE_FILE_PATTERNS = [
  /^\.env(\..+)?$/i,
  /\.(pem|key|jks|keystore|p12|pfx)$/i,
];

const MAX_FILE_READ_BYTES = 512 * 1024;

export interface WorkspaceFileEntry {
  readonly name: string;
  readonly relativePath: string;
  readonly isDirectory: boolean;
  readonly sizeBytes: number;
}

export interface WorkspaceFileContent {
  readonly relativePath: string;
  readonly content: string;
  readonly sizeBytes: number;
}

export interface GitDiffFile {
  readonly path: string;
  readonly status: string;
  readonly additions: number;
  readonly deletions: number;
  readonly unifiedDiff: string;
}

export interface ProjectDiffResponse {
  readonly projectId: string;
  readonly branch: string | null;
  readonly files: readonly GitDiffFile[];
}

export class WorkspaceNotFoundError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "WorkspaceNotFoundError";
  }
}

export class WorkspacePathError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "WorkspacePathError";
  }
}

export type GitExecRunner = (
  args: readonly string[],
  cwd: string,
) => Promise<string>;

const defaultGitRunner: GitExecRunner = async (args, cwd) => {
  const { stdout } = await execFileAsync("git", [...args], {
    cwd,
    shell: false,
    windowsHide: true,
    maxBuffer: 8 * 1024 * 1024,
  });
  return stdout;
};

export async function resolveProjectRoot(
  projectsDir: string,
  projectId: string,
): Promise<string> {
  const projects = await loadProjects(projectsDir);
  const project = projects.find((p) => p.id === projectId);
  const root = project?.folders[0];
  if (!root) {
    throw new WorkspaceNotFoundError(
      `Project '${projectId}' was not found or has no local folder.`,
    );
  }
  return path.resolve(root);
}

function resolveContainedPath(projectRoot: string, relativePath: string): string {
  if (relativePath.includes("\0")) {
    throw new WorkspacePathError("Invalid workspace path: contains NUL byte.");
  }
  const normalizedRoot = path.resolve(projectRoot);
  const cleaned = relativePath.replace(/\\/g, "/").replace(/^\/+/, "");
  const resolved = path.resolve(normalizedRoot, cleaned);
  const rel = path.relative(normalizedRoot, resolved);
  if (rel.startsWith("..") || path.isAbsolute(rel)) {
    throw new WorkspacePathError(
      `Workspace path escapes project root: '${relativePath}'.`,
    );
  }
  const segments = rel.split(/[\\/]+/).filter(Boolean);
  for (const segment of segments) {
    if (SKIPPED_DIR_NAMES.has(segment)) {
      throw new WorkspacePathError(
        `Access to internal directory '${segment}' is forbidden.`,
      );
    }
  }
  return resolved;
}

function isSensitiveFileName(fileName: string): boolean {
  if (fileName === ".env.example") {
    return false;
  }
  return SENSITIVE_FILE_PATTERNS.some((pattern) => pattern.test(fileName));
}

export async function listProjectFiles(
  projectRoot: string,
  relativeDir: string = "",
): Promise<WorkspaceFileEntry[]> {
  const targetDir = resolveContainedPath(projectRoot, relativeDir);
  const stat = await fs.stat(targetDir);
  if (!stat.isDirectory()) {
    throw new WorkspacePathError(`Workspace path is not a directory: '${relativeDir}'.`);
  }

  const entries = await fs.readdir(targetDir, { withFileTypes: true });
  const results: WorkspaceFileEntry[] = [];

  for (const entry of entries) {
    if (SKIPPED_DIR_NAMES.has(entry.name)) {
      continue;
    }
    if (!entry.isDirectory() && isSensitiveFileName(entry.name)) {
      continue;
    }
    const fullPath = path.join(targetDir, entry.name);
    const relPath = path.relative(projectRoot, fullPath).replace(/\\/g, "/");
    let sizeBytes = 0;
    if (entry.isFile()) {
      try {
        sizeBytes = (await fs.stat(fullPath)).size;
      } catch {
        sizeBytes = 0;
      }
    }
    results.push({
      name: entry.name,
      relativePath: relPath,
      isDirectory: entry.isDirectory(),
      sizeBytes,
    });
  }

  return results.sort((a, b) => {
    if (a.isDirectory !== b.isDirectory) {
      return a.isDirectory ? -1 : 1;
    }
    return a.name.localeCompare(b.name);
  });
}

export async function readProjectFile(
  projectRoot: string,
  relativePath: string,
): Promise<WorkspaceFileContent> {
  if (!relativePath.trim()) {
    throw new WorkspacePathError("Workspace file path must not be empty.");
  }
  const targetPath = resolveContainedPath(projectRoot, relativePath);
  const baseName = path.basename(targetPath);
  if (isSensitiveFileName(baseName)) {
    throw new WorkspacePathError(
      `Reading sensitive file '${baseName}' is forbidden.`,
    );
  }
  const stat = await fs.stat(targetPath);
  if (!stat.isFile()) {
    throw new WorkspacePathError(`Path is not a regular file: '${relativePath}'.`);
  }
  if (stat.size > MAX_FILE_READ_BYTES) {
    throw new WorkspacePathError(
      `File exceeds 512 KB preview limit (${stat.size} bytes).`,
    );
  }
  const buf = await fs.readFile(targetPath);
  if (buf.includes(0)) {
    throw new WorkspacePathError("Binary files cannot be previewed as text.");
  }
  return {
    relativePath: path.relative(projectRoot, targetPath).replace(/\\/g, "/"),
    content: buf.toString("utf8"),
    sizeBytes: stat.size,
  };
}

function splitUnifiedDiffByFile(rawDiff: string): Map<string, string> {
  const map = new Map<string, string>();
  if (!rawDiff.trim()) {
    return map;
  }
  const chunks = rawDiff.split(/^diff --git /m).filter((c) => c.trim().length > 0);
  for (const chunk of chunks) {
    const fullChunk = `diff --git ${chunk}`.trimEnd();
    const headerMatch = chunk.match(/^a\/(.+?) b\/(.+?)(?:\r?\n|$)/);
    const filePath = headerMatch?.[2]?.trim() ?? headerMatch?.[1]?.trim();
    if (filePath) {
      map.set(filePath, fullChunk);
    }
  }
  return map;
}

function countDiffStats(unifiedDiff: string): { additions: number; deletions: number } {
  let additions = 0;
  let deletions = 0;
  for (const line of unifiedDiff.split(/\r?\n/)) {
    if (line.startsWith("+++") || line.startsWith("---")) continue;
    if (line.startsWith("+")) additions += 1;
    else if (line.startsWith("-")) deletions += 1;
  }
  return { additions, deletions };
}

export async function getProjectDiff(
  projectId: string,
  projectRoot: string,
  gitRunner: GitExecRunner = defaultGitRunner,
): Promise<ProjectDiffResponse> {
  let branch: string | null = null;
  try {
    const rawBranch = (await gitRunner(["rev-parse", "--abbrev-ref", "HEAD"], projectRoot)).trim();
    branch = rawBranch || null;
  } catch {
    return { projectId, branch: null, files: [] };
  }

  const statusOut = await gitRunner(["status", "--porcelain"], projectRoot);
  const diffOut = await gitRunner(["diff", "HEAD"], projectRoot).catch(() =>
    gitRunner(["diff"], projectRoot).catch(() => ""),
  );
  const diffByPath = splitUnifiedDiffByFile(diffOut);

  const files: GitDiffFile[] = [];
  for (const line of statusOut.split(/\r?\n/)) {
    if (line.length < 4) continue;
    const statusCode = line.slice(0, 2).trim() || "M";
    const rawPath = line.slice(3).trim();
    const filePath = rawPath.includes(" -> ")
      ? rawPath.split(" -> ").pop()!.trim()
      : rawPath;
    if (!filePath || isSensitiveFileName(path.basename(filePath))) {
      continue;
    }
    const unifiedDiff = diffByPath.get(filePath) ?? "";
    const { additions, deletions } = countDiffStats(unifiedDiff);
    files.push({
      path: filePath,
      status: statusCode,
      additions,
      deletions,
      unifiedDiff,
    });
  }

  return {
    projectId,
    branch,
    files,
  };
}
