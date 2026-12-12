import crypto from "node:crypto";
import { createWriteStream } from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";

export interface StagedUpload {
  readonly uploadId: string;
  readonly fileName: string;
  readonly mimeType: string;
  readonly sizeBytes: number;
}

export interface StagedUploadRecord extends StagedUpload {
  readonly localPath: string;
  readonly createdAtMs: number;
}

export interface UploadStoreOptions {
  readonly uploadsDir: string;
  readonly maxFileSizeBytes?: number | undefined;
  readonly ttlMs?: number | undefined;
}

export interface SaveBufferInput {
  readonly fileName: string;
  readonly mimeType: string;
  readonly data: Buffer;
}

export interface SaveStreamInput {
  readonly fileName: string;
  readonly mimeType: string;
  readonly stream: NodeJS.ReadableStream;
}

const DEFAULT_MAX_FILE_SIZE_BYTES = 25 * 1024 * 1024;
const DEFAULT_UPLOAD_TTL_MS = 60 * 60 * 1000;
const MAX_FILENAME_LENGTH = 128;
const WINDOWS_RESERVED_NAME_RE = /^(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?$/i;

export class UploadValidationError extends Error {
  public constructor(message: string) {
    super(message);
    this.name = "UploadValidationError";
  }
}

export class UploadTooLargeError extends Error {
  public constructor(maxFileSizeBytes: number) {
    super(`Upload exceeds maximum allowed size of ${maxFileSizeBytes} bytes.`);
    this.name = "UploadTooLargeError";
  }
}

function sanitizeFileName(rawFileName: string): string {
  if (rawFileName.includes("\0")) {
    throw new UploadValidationError("Upload filename must not contain NUL bytes.");
  }

  const trimmed = rawFileName.trim();
  if (!trimmed) {
    throw new UploadValidationError("Upload filename must not be empty.");
  }

  if (
    trimmed.startsWith("/") ||
    trimmed.startsWith("\\") ||
    /^[a-zA-Z]:/.test(trimmed)
  ) {
    throw new UploadValidationError("Upload filename must not be an absolute path.");
  }

  if (trimmed === "." || trimmed === ".." || /(?:^|[\\/])\.\.(?:[\\/]|$)/.test(trimmed)) {
    throw new UploadValidationError("Upload filename must not contain path traversal segments.");
  }

  // Strip path separators and characters disallowed on Windows/POSIX filesystems.
  let sanitized = trimmed
    .replace(/[/\\]+/g, "_")
    .replace(/[<>:"|?*\x00-\x1f\x7f]/g, "_")
    .replace(/^\.+/, "")
    .trim();

  if (!sanitized || sanitized === "." || sanitized === "..") {
    throw new UploadValidationError("Upload filename is invalid after sanitization.");
  }

  if (WINDOWS_RESERVED_NAME_RE.test(sanitized)) {
    sanitized = `_${sanitized}`;
  }

  if (sanitized.length > MAX_FILENAME_LENGTH) {
    const ext = path.extname(sanitized);
    const safeExt = ext.length > 0 && ext.length <= 20 ? ext : "";
    const stemMax = Math.max(1, MAX_FILENAME_LENGTH - safeExt.length);
    const stem = sanitized.slice(0, sanitized.length - safeExt.length).slice(0, stemMax);
    sanitized = `${stem}${safeExt}`;
  }

  return sanitized;
}

function isInsideDirectory(parentDir: string, targetPath: string): boolean {
  const resolvedParent = path.resolve(parentDir);
  const resolvedTarget = path.resolve(targetPath);
  const relative = path.relative(resolvedParent, resolvedTarget);
  return (
    relative !== "" &&
    !relative.startsWith("..") &&
    !path.isAbsolute(relative)
  );
}

/**
 * Stages uploaded buffers and streams into a bounded local directory with filename sanitization,
 * path containment checks, size limits, and TTL pruning.
 */
export class UploadStore {
  private readonly uploadsDir: string;
  private readonly maxFileSizeBytes: number;
  private readonly ttlMs: number;
  private readonly records = new Map<string, StagedUploadRecord>();
  private sweepTimer: NodeJS.Timeout | null = null;

  public constructor(options: UploadStoreOptions) {
    this.uploadsDir = path.resolve(options.uploadsDir);
    this.maxFileSizeBytes = options.maxFileSizeBytes ?? DEFAULT_MAX_FILE_SIZE_BYTES;
    this.ttlMs = options.ttlMs ?? DEFAULT_UPLOAD_TTL_MS;

    if (!Number.isFinite(this.maxFileSizeBytes) || this.maxFileSizeBytes <= 0) {
      throw new UploadValidationError("maxFileSizeBytes must be a positive number.");
    }
    if (!Number.isFinite(this.ttlMs) || this.ttlMs <= 0) {
      throw new UploadValidationError("ttlMs must be a positive number.");
    }
  }

  public async saveBuffer(input: SaveBufferInput): Promise<StagedUploadRecord> {
    const fileName = sanitizeFileName(input.fileName);
    const mimeType = input.mimeType.trim() || "application/octet-stream";

    if (input.data.byteLength > this.maxFileSizeBytes) {
      throw new UploadTooLargeError(this.maxFileSizeBytes);
    }

    await fs.mkdir(this.uploadsDir, { recursive: true });
    const uploadId = crypto.randomUUID();
    const localPath = this.resolveTargetPath(uploadId, fileName);

    await fs.writeFile(localPath, input.data, { flag: "wx" });

    const record: StagedUploadRecord = {
      uploadId,
      fileName,
      mimeType,
      sizeBytes: input.data.byteLength,
      localPath,
      createdAtMs: Date.now(),
    };
    this.records.set(uploadId, record);
    return record;
  }

  public async saveStream(input: SaveStreamInput): Promise<StagedUploadRecord> {
    const fileName = sanitizeFileName(input.fileName);
    const mimeType = input.mimeType.trim() || "application/octet-stream";

    await fs.mkdir(this.uploadsDir, { recursive: true });
    const uploadId = crypto.randomUUID();
    const localPath = this.resolveTargetPath(uploadId, fileName);

    let totalBytes = 0;
    const maxBytes = this.maxFileSizeBytes;
    const limiter = new Transform({
      transform(chunk, encoding, callback) {
        const chunkBytes = Buffer.isBuffer(chunk)
          ? chunk.byteLength
          : Buffer.byteLength(String(chunk), encoding);
        totalBytes += chunkBytes;
        if (totalBytes > maxBytes) {
          callback(new UploadTooLargeError(maxBytes));
          return;
        }
        callback(null, chunk);
      },
    });

    const writeStream = createWriteStream(localPath, { flags: "wx" });
    try {
      await pipeline(input.stream, limiter, writeStream);
    } catch (error) {
      await fs.rm(localPath, { force: true }).catch(() => undefined);
      throw error;
    }

    const record: StagedUploadRecord = {
      uploadId,
      fileName,
      mimeType,
      sizeBytes: totalBytes,
      localPath,
      createdAtMs: Date.now(),
    };
    this.records.set(uploadId, record);
    return record;
  }

  public get(uploadId: string): StagedUploadRecord | undefined {
    return this.records.get(uploadId);
  }

  public async remove(uploadId: string): Promise<boolean> {
    const existing = this.records.get(uploadId);
    if (!existing) {
      return false;
    }
    this.records.delete(uploadId);
    await fs.rm(existing.localPath, { force: true });
    return true;
  }

  public startPeriodicCleanup(intervalMs = 15 * 60 * 1000): void {
    void this.sweepExpiredOnDisk().catch(() => undefined);
    if (this.sweepTimer !== null) {
      return;
    }
    this.sweepTimer = setInterval(() => {
      void this.sweepExpiredOnDisk().catch(() => undefined);
    }, intervalMs);
    this.sweepTimer.unref();
  }

  public stopPeriodicCleanup(): void {
    if (this.sweepTimer !== null) {
      clearInterval(this.sweepTimer);
      this.sweepTimer = null;
    }
  }

  public async sweepExpiredOnDisk(nowMs: number = Date.now()): Promise<number> {
    let removed = await this.pruneExpired(nowMs);
    let entries: string[];
    try {
      entries = await fs.readdir(this.uploadsDir);
    } catch {
      return removed;
    }
    const activePaths = new Set(Array.from(this.records.values()).map((r) => path.resolve(r.localPath)));
    for (const name of entries) {
      const fullPath = path.resolve(this.uploadsDir, name);
      if (activePaths.has(fullPath) || !isInsideDirectory(this.uploadsDir, fullPath)) {
        continue;
      }
      try {
        const stat = await fs.stat(fullPath);
        if (stat.isFile() && nowMs - stat.mtimeMs >= this.ttlMs) {
          await fs.rm(fullPath, { force: true });
          removed += 1;
        }
      } catch {
        // Ignore transient fs errors
      }
    }
    return removed;
  }

  public pruneExpiredSync(nowMs: number = Date.now()): number {
    let removed = 0;
    const toDeletePaths: string[] = [];
    for (const [uploadId, record] of this.records.entries()) {
      if (nowMs - record.createdAtMs >= this.ttlMs) {
        this.records.delete(uploadId);
        toDeletePaths.push(record.localPath);
        removed += 1;
      }
    }
    for (const filePath of toDeletePaths) {
      void fs.rm(filePath, { force: true }).catch(() => undefined);
    }
    return removed;
  }

  public async pruneExpired(nowMs: number = Date.now()): Promise<number> {
    let removed = 0;
    const toDeletePaths: string[] = [];
    for (const [uploadId, record] of this.records.entries()) {
      if (nowMs - record.createdAtMs >= this.ttlMs) {
        this.records.delete(uploadId);
        toDeletePaths.push(record.localPath);
        removed += 1;
      }
    }
    await Promise.all(
      toDeletePaths.map((filePath) => fs.rm(filePath, { force: true }).catch(() => undefined)),
    );
    return removed;
  }

  private resolveTargetPath(uploadId: string, safeFileName: string): string {
    const targetPath = path.resolve(this.uploadsDir, `${uploadId}-${safeFileName}`);
    if (!isInsideDirectory(this.uploadsDir, targetPath)) {
      throw new UploadValidationError("Resolved upload path escapes uploads directory.");
    }
    return targetPath;
  }
}
