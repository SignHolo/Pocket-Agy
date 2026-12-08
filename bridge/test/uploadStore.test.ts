import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { Readable } from "node:stream";
import { afterEach, describe, expect, it } from "vitest";
import {
  UploadStore,
  UploadTooLargeError,
  UploadValidationError,
} from "../src/services/uploadStore.js";

const tempDirs: string[] = [];

async function makeTempDir(): Promise<string> {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-uploads-"));
  tempDirs.push(dir);
  return dir;
}

afterEach(async () => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) {
      await fs.rm(dir, { recursive: true, force: true });
    }
  }
});

describe("UploadStore", () => {
  it("stages buffers inside uploadsDir and supports lookup and removal", async () => {
    const uploadsDir = await makeTempDir();
    const store = new UploadStore({ uploadsDir });

    const payload = Buffer.from("hello pocket agy", "utf8");
    const record = await store.saveBuffer({
      fileName: "screenshot.png",
      mimeType: "image/png",
      data: payload,
    });

    expect(record.uploadId).toBeTruthy();
    expect(record.fileName).toBe("screenshot.png");
    expect(record.mimeType).toBe("image/png");
    expect(record.sizeBytes).toBe(payload.byteLength);
    expect(path.dirname(record.localPath)).toBe(path.resolve(uploadsDir));

    const onDisk = await fs.readFile(record.localPath);
    expect(onDisk.equals(payload)).toBe(true);
    expect(store.get(record.uploadId)).toEqual(record);

    expect(await store.remove(record.uploadId)).toBe(true);
    expect(store.get(record.uploadId)).toBeUndefined();
    expect(await store.remove(record.uploadId)).toBe(false);
    await expect(fs.stat(record.localPath)).rejects.toThrow();
  });

  it("stages readable streams and tracks exact byte size", async () => {
    const uploadsDir = await makeTempDir();
    const store = new UploadStore({ uploadsDir });

    const chunks = [Buffer.from("chunk-1-"), Buffer.from("chunk-2")];
    const stream = Readable.from(chunks);
    const record = await store.saveStream({
      fileName: "notes.txt",
      mimeType: "",
      stream,
    });

    expect(record.mimeType).toBe("application/octet-stream");
    expect(record.sizeBytes).toBe(15);
    expect(await fs.readFile(record.localPath, "utf8")).toBe("chunk-1-chunk-2");
  });

  it("enforces maxFileSizeBytes for both buffers and streams without leaving partial files", async () => {
    const uploadsDir = await makeTempDir();
    const store = new UploadStore({ uploadsDir, maxFileSizeBytes: 10 });

    await expect(
      store.saveBuffer({
        fileName: "too-big.bin",
        mimeType: "application/octet-stream",
        data: Buffer.alloc(11, 1),
      }),
    ).rejects.toBeInstanceOf(UploadTooLargeError);

    const oversizeStream = Readable.from([Buffer.alloc(6, 1), Buffer.alloc(6, 2)]);
    await expect(
      store.saveStream({
        fileName: "stream-too-big.bin",
        mimeType: "application/octet-stream",
        stream: oversizeStream,
      }),
    ).rejects.toBeInstanceOf(UploadTooLargeError);

    const remainingFiles = await fs.readdir(uploadsDir);
    expect(remainingFiles).toEqual([]);
  });

  it("rejects path traversal, absolute paths, empty names, and NUL bytes while sanitizing safe names", async () => {
    const uploadsDir = await makeTempDir();
    const store = new UploadStore({ uploadsDir });

    const invalidNames = [
      "",
      "   ",
      ".",
      "..",
      "../secret.txt",
      "a/../../secret.txt",
      "..\\secret.txt",
      "/etc/passwd",
      "\\Windows\\win.ini",
      "C:\\temp\\evil.txt",
      "bad\0name.png",
    ];

    for (const fileName of invalidNames) {
      await expect(
        store.saveBuffer({
          fileName,
          mimeType: "text/plain",
          data: Buffer.from("x"),
        }),
      ).rejects.toBeInstanceOf(UploadValidationError);
    }

    const sanitized = await store.saveBuffer({
      fileName: "folder/sub:photo*?.png",
      mimeType: "image/png",
      data: Buffer.from("img"),
    });
    expect(sanitized.fileName).toBe("folder_sub_photo__.png");
    expect(path.dirname(sanitized.localPath)).toBe(path.resolve(uploadsDir));

    const longName = `${"a".repeat(200)}.jpeg`;
    const bounded = await store.saveBuffer({
      fileName: longName,
      mimeType: "image/jpeg",
      data: Buffer.from("jpg"),
    });
    expect(bounded.fileName.length).toBeLessThanOrEqual(128);
    expect(bounded.fileName.endsWith(".jpeg")).toBe(true);

    const reserved = await store.saveBuffer({
      fileName: "CON.txt",
      mimeType: "text/plain",
      data: Buffer.from("ok"),
    });
    expect(reserved.fileName).toBe("_CON.txt");
  });

  it("prunes expired uploads by TTL and preserves active uploads", async () => {
    const uploadsDir = await makeTempDir();
    const store = new UploadStore({ uploadsDir, ttlMs: 1_000 });

    const first = await store.saveBuffer({
      fileName: "old.txt",
      mimeType: "text/plain",
      data: Buffer.from("old"),
    });

    // Simulate second upload having a newer timestamp without sleeping
    const second = await store.saveBuffer({
      fileName: "fresh.txt",
      mimeType: "text/plain",
      data: Buffer.from("fresh"),
    });

    const prunedEarly = await store.pruneExpired(first.createdAtMs + 500);
    expect(prunedEarly).toBe(0);
    expect(store.get(first.uploadId)).toBeDefined();

    // Force first record older than second so only first expires
    (first as { createdAtMs: number }).createdAtMs = 1_000;
    (second as { createdAtMs: number }).createdAtMs = 2_500;

    const pruned = await store.pruneExpired(2_000);
    expect(pruned).toBe(1);
    expect(store.get(first.uploadId)).toBeUndefined();
    expect(store.get(second.uploadId)).toBeDefined();

    await expect(fs.stat(first.localPath)).rejects.toThrow();
    await expect(fs.stat(second.localPath)).resolves.toBeDefined();
  });
});
