import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const bridgeRoot = path.resolve(__dirname, "..");

function loadEnvFile(filePath) {
  if (!fs.existsSync(filePath)) {
    return;
  }
  const raw = fs.readFileSync(filePath, "utf8").replace(/^\uFEFF/, "");
  for (const rawLine of raw.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) {
      continue;
    }
    const eqIndex = line.indexOf("=");
    if (eqIndex <= 0) {
      continue;
    }
    const key = line.slice(0, eqIndex).trim();
    let value = line.slice(eqIndex + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    if (key && process.env[key] === undefined) {
      process.env[key] = value;
    }
  }
}

loadEnvFile(path.join(bridgeRoot, "bridge.env"));

// Ensure this Windows user's per-user agy CLI bin directory is on PATH.
const localAppData =
  process.env.LOCALAPPDATA || path.join(os.homedir(), "AppData", "Local");
const agyBinDir = path.join(localAppData, "agy", "bin");
if (fs.existsSync(agyBinDir)) {
  const currentPath = process.env.PATH || process.env.Path || "";
  if (!currentPath.toLowerCase().includes(agyBinDir.toLowerCase())) {
    process.env.PATH = `${agyBinDir}${path.delimiter}${currentPath}`;
  }
}

process.chdir(bridgeRoot);

const entryUrl = pathToFileURL(path.join(bridgeRoot, "dist", "index.js")).href;
try {
  await import(entryUrl);
} catch (err) {
  const errText = `[${new Date().toISOString()}] ${err?.stack || err}\n`;
  try {
    const logDir = process.env.ANTIGRAVITY_EXECUTABLE_DATA_DIR || bridgeRoot;
    fs.mkdirSync(logDir, { recursive: true });
    fs.appendFileSync(path.join(logDir, "bridge-startup-error.log"), errText, "utf8");
  } catch {
    // Ignore log write failure
  }
  console.error(errText);
  process.exit(1);
}
