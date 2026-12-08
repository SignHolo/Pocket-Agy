import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import { createServer } from "../src/server.js";

describe("Pocket Agy bridge HTTP server", () => {
  const tempDirs: string[] = [];

  afterEach(async () => {
    await Promise.all(
      tempDirs.splice(0).map((dir) => fs.rm(dir, { recursive: true, force: true })),
    );
  });

  it("exposes /health, pairs via PIN, and lists Antigravity projects", async () => {
    const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-test-"));
    tempDirs.push(tempDir);

    await fs.writeFile(
      path.join(tempDir, "sample-project.json"),
      JSON.stringify({
        id: "proj-1",
        name: "Pocket Agy",
        projectResources: {
          resources: [{ folderUri: "file:///c%3A/Users/Asus/Documents/GitHub/Agy%20Remote" }],
        },
        isWorkspaceOnly: false,
      }),
      "utf8",
    );

    const baseConfig = loadConfig({
      POCKET_AGY_LOG_LEVEL: "silent",
      POCKET_AGY_ADVERTISE_HOST: "192.168.1.6",
      POCKET_AGY_PORT: "7842",
    });

    const { app, pairing } = await createServer({
      ...baseConfig,
      projectsDir: tempDir,
    });

    try {
      const healthRes = await app.inject({ method: "GET", url: "/health" });
      expect(healthRes.statusCode).toBe(200);
      expect(healthRes.json()).toMatchObject({
        status: "ok",
        service: "@pocket-agy/bridge",
        hostMode: "standalone",
      });

      const unauthRes = await app.inject({ method: "GET", url: "/api/v1/projects" });
      expect(unauthRes.statusCode).toBe(401);

      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Test Phone", platform: "android" },
      });
      expect(pairRes.statusCode).toBe(200);
      const { accessToken } = pairRes.json() as { accessToken: string };

      const projectsRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects",
        headers: { authorization: `Bearer ${accessToken}` },
      });
      expect(projectsRes.statusCode).toBe(200);
      expect(projectsRes.json()).toEqual({
        projects: [
          {
            id: "proj-1",
            name: "Pocket Agy",
            folders: ["c:/Users/Asus/Documents/GitHub/Agy Remote"],
            isWorkspaceOnly: false,
          },
        ],
      });
    } finally {
      await app.close();
    }
  });
});
