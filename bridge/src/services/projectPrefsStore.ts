import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import { z } from "zod";

export interface ProjectPreference {
  readonly pinned: boolean;
  readonly starred: boolean;
  readonly updatedAt: string;
}

export interface UpdateProjectPreferencePatch {
  readonly pinned?: boolean | undefined;
  readonly starred?: boolean | undefined;
}

const storedPrefSchema = z.object({
  pinned: z.boolean().default(false),
  starred: z.boolean().default(false),
  updatedAt: z.string().default(() => new Date(0).toISOString()),
});

const storedFileSchema = z.object({
  version: z.literal(1).default(1),
  projects: z.record(storedPrefSchema).default({}),
});

export interface ProjectPrefsStoreOptions {
  readonly storageFilePath: string;
}

/**
 * Persists Pocket Agy-specific project pin/star preferences inside the bridge's
 * own data directory without mutating Antigravity Desktop's ~/.gemini/config/projects/*.json.
 */
export class ProjectPrefsStore {
  private readonly storageFilePath: string;
  private readonly prefs = new Map<string, ProjectPreference>();
  private loaded = false;
  private writeQueue: Promise<void> = Promise.resolve();

  public constructor(options: ProjectPrefsStoreOptions) {
    this.storageFilePath = options.storageFilePath;
  }

  public async load(): Promise<void> {
    if (this.loaded) {
      return;
    }
    this.loaded = true;
    try {
      const raw = await fs.readFile(this.storageFilePath, "utf8");
      const parsed = storedFileSchema.safeParse(JSON.parse(raw));
      if (!parsed.success) {
        return;
      }
      this.prefs.clear();
      for (const [projectId, entry] of Object.entries(parsed.data.projects)) {
        if (entry.pinned || entry.starred) {
          this.prefs.set(projectId, {
            pinned: entry.pinned,
            starred: entry.starred,
            updatedAt: entry.updatedAt,
          });
        }
      }
    } catch {
      // Missing file on first boot is normal
    }
  }

  public get(projectId: string): ProjectPreference {
    return (
      this.prefs.get(projectId) ?? {
        pinned: false,
        starred: false,
        updatedAt: "",
      }
    );
  }

  public getAll(): ReadonlyMap<string, ProjectPreference> {
    return this.prefs;
  }

  public async update(
    projectId: string,
    patch: UpdateProjectPreferencePatch,
  ): Promise<ProjectPreference> {
    await this.load();
    const existing = this.get(projectId);
    const next: ProjectPreference = {
      pinned: patch.pinned !== undefined ? patch.pinned : existing.pinned,
      starred: patch.starred !== undefined ? patch.starred : existing.starred,
      updatedAt: new Date().toISOString(),
    };

    if (!next.pinned && !next.starred) {
      this.prefs.delete(projectId);
    } else {
      this.prefs.set(projectId, next);
    }

    await this.enqueueSave();
    return next;
  }

  public async flush(): Promise<void> {
    await this.writeQueue;
  }

  private enqueueSave(): Promise<void> {
    const nextWrite = this.writeQueue.then(async () => {
      await this.saveNow();
    });
    this.writeQueue = nextWrite.catch(() => undefined);
    return nextWrite;
  }

  private async saveNow(): Promise<void> {
    const serialized: Record<string, ProjectPreference> = {};
    for (const [projectId, pref] of this.prefs) {
      serialized[projectId] = pref;
    }
    const payload = JSON.stringify(
      {
        version: 1,
        projects: serialized,
      },
      null,
      2,
    );

    await fs.mkdir(path.dirname(this.storageFilePath), { recursive: true });
    const tmpPath = `${this.storageFilePath}.${process.pid}.${crypto.randomBytes(6).toString("hex")}.tmp`;
    try {
      await fs.writeFile(tmpPath, payload, "utf8");
      await fs.rename(tmpPath, this.storageFilePath);
    } catch (err) {
      await fs.rm(tmpPath, { force: true }).catch(() => undefined);
      throw err;
    }
  }
}
