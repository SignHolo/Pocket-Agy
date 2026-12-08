import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const bridgeRoot = path.resolve(__dirname, "..");
const entrypoint = path.join(bridgeRoot, "dist", "index.js");
const sidecarDir = path.join(os.homedir(), ".gemini", "config", "sidecars", "pocket-agy");
const sidecarJsonPath = path.join(sidecarDir, "sidecar.json");
const globalConfigPath = path.join(os.homedir(), ".gemini", "config", "config.json");

async function main() {
  try {
    await fs.access(entrypoint);
  } catch {
    console.error(
      `Missing compiled entrypoint at ${entrypoint}. Run "pnpm --dir bridge build" first.`,
    );
    process.exit(1);
  }

  const templateRaw = await fs.readFile(
    path.join(bridgeRoot, "sidecar", "sidecar.template.json"),
    "utf8",
  );
  const sidecarConfig = JSON.parse(templateRaw);
  sidecarConfig.args = [entrypoint];

  await fs.mkdir(sidecarDir, { recursive: true });
  await fs.writeFile(sidecarJsonPath, `${JSON.stringify(sidecarConfig, null, 2)}\n`, "utf8");

  let globalConfig = {};
  try {
    globalConfig = JSON.parse(await fs.readFile(globalConfigPath, "utf8"));
  } catch {
    globalConfig = {};
  }

  if (typeof globalConfig.sidecars !== "object" || globalConfig.sidecars === null) {
    globalConfig.sidecars = {};
  }
  globalConfig.sidecars["pocket-agy"] = {
    ...(globalConfig.sidecars["pocket-agy"] ?? {}),
    enabled: true,
  };

  await fs.mkdir(path.dirname(globalConfigPath), { recursive: true });
  await fs.writeFile(globalConfigPath, `${JSON.stringify(globalConfig, null, 2)}\n`, "utf8");

  console.log(`Installed Antigravity 2.0 Sidecar at ${sidecarJsonPath}`);
  console.log(`Enabled "pocket-agy" in ${globalConfigPath}`);
  console.log("Restart Antigravity 2.0 Desktop App to launch Pocket Agy Bridge with live credentials.");
}

main().catch((err) => {
  console.error("Failed to install Pocket Agy Sidecar:", err);
  process.exit(1);
});
