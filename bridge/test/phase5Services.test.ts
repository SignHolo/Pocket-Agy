import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { loadConfig } from "../src/config.js";
import { createServer } from "../src/server.js";

describe("Phase 5 services & routes (Automations, Plugins, Workspace Files & Diff)", () => {
  const tempDirs: string[] = [];

  afterEach(async () => {
    await Promise.all(
      tempDirs.splice(0).map((dir) => fs.rm(dir, { recursive: true, force: true })),
    );
  });

  it("lists/toggles automations while protecting pocket-agy, lists plugins & Crowd-Control runs, and serves workspace files & git diff", async () => {
    const root = await fs.mkdtemp(path.join(os.tmpdir(), "pocket-agy-p5-"));
    tempDirs.push(root);

    const projectsDir = path.join(root, "projects");
    const sidecarsDir = path.join(root, "sidecars");
    const pluginsDir = path.join(root, "plugins");
    const globalConfigPath = path.join(root, "config.json");
    const repoDir = path.join(root, "repo");

    await fs.mkdir(projectsDir, { recursive: true });
    await fs.mkdir(path.join(sidecarsDir, "weekly-pr"), { recursive: true });
    await fs.mkdir(path.join(sidecarsDir, "pocket-agy"), { recursive: true });
    await fs.mkdir(path.join(pluginsDir, "crowd-control"), { recursive: true });
    await fs.mkdir(path.join(repoDir, "src"), { recursive: true });
    await fs.mkdir(path.join(repoDir, ".crowd-control", "runs", "murder-20261209-01"), {
      recursive: true,
    });

    await fs.writeFile(
      path.join(projectsDir, "proj-1.json"),
      JSON.stringify({
        id: "proj-1",
        name: "Demo Repo",
        projectResources: {
          resources: [{ folderUri: `file:///${repoDir.replace(/\\/g, "/")}` }],
        },
      }),
      "utf8",
    );

    await fs.writeFile(
      path.join(sidecarsDir, "weekly-pr", "sidecar.json"),
      JSON.stringify({
        display_name: "Weekly PR Check",
        description: "Checks open pull requests",
        builtin: "schedule",
        args: ["0 9 * * 1", "agentapi", "new-conversation", "Check PRs"],
      }),
      "utf8",
    );
    await fs.writeFile(
      path.join(sidecarsDir, "pocket-agy", "sidecar.json"),
      JSON.stringify({
        display_name: "Pocket Agy Bridge",
        description: "Bridge sidecar",
        command: "node",
        args: ["index.js"],
      }),
      "utf8",
    );
    await fs.writeFile(
      globalConfigPath,
      JSON.stringify({
        sidecars: {
          "pocket-agy": { enabled: true },
          "weekly-pr": { enabled: false },
        },
      }),
      "utf8",
    );

    await fs.writeFile(
      path.join(pluginsDir, "crowd-control", "plugin.json"),
      JSON.stringify({
        name: "Crowd-Control",
        description: "Parallel Crow orchestration",
        version: "1.2.0",
      }),
      "utf8",
    );
    await fs.writeFile(
      path.join(repoDir, ".crowd-control", "runs", "murder-20261209-01", "dashboard.md"),
      "# Run Dashboard\nStatus: COMPLETED\nAll checks passed.\n",
      "utf8",
    );

    await fs.writeFile(path.join(repoDir, "src", "app.ts"), "export const x = 1;\n", "utf8");
    await fs.writeFile(path.join(repoDir, ".env"), "SECRET=do-not-expose\n", "utf8");

    const baseConfig = loadConfig({ POCKET_AGY_LOG_LEVEL: "silent" });
    const mockGit = async (args: readonly string[]) => {
      if (args[0] === "rev-parse") return "phase-5\n";
      if (args[0] === "status") return " M src/app.ts\n";
      return [
        "diff --git a/src/app.ts b/src/app.ts",
        "--- a/src/app.ts",
        "+++ b/src/app.ts",
        "@@ -1 +1,2 @@",
        "-export const x = 1;",
        "+export const x = 2;",
        "+export const y = 3;",
      ].join("\n");
    };

    const { app, pairing } = await createServer(
      {
        ...baseConfig,
        projectsDir,
        sidecarsDir,
        pluginsDir,
        globalConfigPath,
      },
      { gitRunner: mockGit },
    );

    try {
      const challenge = pairing.getOrCreateChallenge();
      const pairRes = await app.inject({
        method: "POST",
        url: "/api/v1/pair/exchange",
        payload: { pin: challenge.pin, deviceName: "Test Phone", platform: "android" },
      });
      const { accessToken } = pairRes.json() as { accessToken: string };
      const auth = { authorization: `Bearer ${accessToken}` };

      // Automations list & toggle
      const autoListRes = await app.inject({
        method: "GET",
        url: "/api/v1/automations",
        headers: auth,
      });
      expect(autoListRes.statusCode).toBe(200);
      expect(autoListRes.json().automations).toHaveLength(2);

      const toggleRes = await app.inject({
        method: "PATCH",
        url: "/api/v1/automations/weekly-pr",
        headers: auth,
        payload: { enabled: true },
      });
      expect(toggleRes.statusCode).toBe(200);
      expect(toggleRes.json().enabled).toBe(true);

      // Self-sidecar disable protection
      const selfDisableRes = await app.inject({
        method: "PATCH",
        url: "/api/v1/automations/pocket-agy",
        headers: auth,
        payload: { enabled: false },
      });
      expect(selfDisableRes.statusCode).toBe(409);

      // Plugins & Crowd-Control runs
      const pluginsRes = await app.inject({
        method: "GET",
        url: "/api/v1/plugins",
        headers: auth,
      });
      expect(pluginsRes.statusCode).toBe(200);
      expect(pluginsRes.json().plugins[0]).toMatchObject({
        id: "crowd-control",
        name: "Crowd-Control",
        hasUiPanel: true,
      });

      const ccRes = await app.inject({
        method: "GET",
        url: "/api/v1/plugins/crowd-control/runs",
        headers: auth,
      });
      expect(ccRes.statusCode).toBe(200);
      expect(ccRes.json().runs[0]).toMatchObject({
        runId: "murder-20261209-01",
        status: "COMPLETED",
      });

      // Workspace files listing (.env hidden) & content & traversal protection
      const filesRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects/proj-1/files",
        headers: auth,
      });
      expect(filesRes.statusCode).toBe(200);
      const entryNames = (filesRes.json().entries as Array<{ name: string }>).map(
        (e) => e.name,
      );
      expect(entryNames).toContain("src");
      expect(entryNames).not.toContain(".env");

      const contentRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects/proj-1/files/content?path=src/app.ts",
        headers: auth,
      });
      expect(contentRes.statusCode).toBe(200);
      expect(contentRes.json().content).toContain("export const x = 1;");

      const secretRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects/proj-1/files/content?path=.env",
        headers: auth,
      });
      expect(secretRes.statusCode).toBe(400);

      const traversalRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects/proj-1/files/content?path=../config.json",
        headers: auth,
      });
      expect(traversalRes.statusCode).toBe(400);

      // Git diff
      const diffRes = await app.inject({
        method: "GET",
        url: "/api/v1/projects/proj-1/diff",
        headers: auth,
      });
      expect(diffRes.statusCode).toBe(200);
      expect(diffRes.json()).toMatchObject({
        projectId: "proj-1",
        branch: "phase-5",
        files: [
          {
            path: "src/app.ts",
            status: "M",
            additions: 2,
            deletions: 1,
          },
        ],
      });
    } finally {
      await app.close();
    }
  });
});
