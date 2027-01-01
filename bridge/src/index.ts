import net from "node:net";
import { loadConfig } from "./config.js";
import { createServer } from "./server.js";

const LS_WATCHDOG_INTERVAL_MS = 10_000;
const LS_WATCHDOG_PROBE_TIMEOUT_MS = 2_500;
const LS_WATCHDOG_MAX_FAILURES = 3;

function parseHostPort(address: string): { host: string; port: number } | null {
  const cleaned = address.trim().replace(/^https?:\/\//i, "").replace(/\/.*$/, "");
  const lastColon = cleaned.lastIndexOf(":");
  if (lastColon <= 0) {
    return null;
  }
  const host = cleaned.slice(0, lastColon).replace(/^\[|\]$/g, "");
  const port = Number.parseInt(cleaned.slice(lastColon + 1), 10);
  if (!host || !Number.isInteger(port) || port <= 0 || port > 65535) {
    return null;
  }
  return { host, port };
}

function probeTcpReachable(host: string, port: number, timeoutMs: number): Promise<boolean> {
  return new Promise((resolve) => {
    const socket = net.createConnection({ host, port });
    let settled = false;
    const finish = (ok: boolean) => {
      if (settled) return;
      settled = true;
      socket.destroy();
      resolve(ok);
    };
    socket.setTimeout(timeoutMs);
    socket.once("connect", () => finish(true));
    socket.once("timeout", () => finish(false));
    socket.once("error", () => finish(false));
  });
}

async function main(): Promise<void> {
  const config = loadConfig();
  const { app, pairing, projectPrefs, liveEngine, acpEngine, agyCli } =
    await createServer(config);
  await Promise.all([pairing.load(), projectPrefs.load()]);
  if (process.env.POCKET_AGY_LAZY_WARMUP !== "true") {
    agyCli.warmup();
  }
  await liveEngine.enableCacheAndWarmup({
    onLog: (level, msg, meta) => {
      if (level === "warn") {
        app.log.warn(meta ?? {}, msg);
      } else {
        app.log.info(meta ?? {}, msg);
      }
    },
  });

  let shuttingDown = false;
  let lsWatchdogTimer: NodeJS.Timeout | null = null;

  const shutdown = async (signal: string, exitCode = 0) => {
    if (shuttingDown) {
      return;
    }
    shuttingDown = true;
    if (lsWatchdogTimer !== null) {
      clearInterval(lsWatchdogTimer);
      lsWatchdogTimer = null;
    }
    app.log.info({ signal, exitCode }, "Shutting down Pocket Agy bridge");
    try {
      await app.close();
      process.exit(exitCode);
    } catch (error) {
      app.log.error({ err: error }, "Error during bridge shutdown");
      process.exit(1);
    }
  };

  process.once("SIGINT", () => void shutdown("SIGINT", 0));
  process.once("SIGTERM", () => void shutdown("SIGTERM", 0));

  await app.listen({ host: config.host, port: config.port });
  app.log.info(
    {
      host: config.host,
      advertiseHost: config.advertiseHost,
      port: config.port,
      hostMode: config.hostMode,
      pairUrl: `http://${config.advertiseHost}:${config.port}/pair`,
    },
    "Pocket Agy bridge listening",
  );

  const runAcpDiscovery = (attempt: number): void => {
    void acpEngine
      .discoverCliSessions()
      .then((count) => {
        if (count > 0) {
          app.log.info(
            { recoveredAcpSessions: count },
            "Recovered existing Interactive ACP sessions from agy CLI",
          );
        }
      })
      .catch((err: unknown) => {
        app.log.warn(
          { err, attempt },
          "Background Interactive ACP session discovery failed",
        );
        if (attempt < 2 && !shuttingDown) {
          const retryTimer = setTimeout(() => runAcpDiscovery(attempt + 1), 10_000);
          retryTimer.unref();
        }
      });
  };
  if (process.env.POCKET_AGY_LAZY_WARMUP !== "true") {
    runAcpDiscovery(1);
  }

  // Self-healing sidecar liveness watchdog: on Windows, when Antigravity restarts its
  // language_server.exe, orphaned sidecar children can otherwise squat on port 7842 with
  // a dead ANTIGRAVITY_LS_ADDRESS and cause EADDRINUSE for the fresh sidecar.
  if (config.hostMode === "sidecar" && config.antigravityLsAddress) {
    const lsEndpoint = parseHostPort(config.antigravityLsAddress);
    if (lsEndpoint) {
      let consecutiveFailures = 0;
      let probeInFlight = false;
      lsWatchdogTimer = setInterval(() => {
        if (shuttingDown || probeInFlight) {
          return;
        }
        probeInFlight = true;
        void probeTcpReachable(
          lsEndpoint.host,
          lsEndpoint.port,
          LS_WATCHDOG_PROBE_TIMEOUT_MS,
        )
          .then((reachable) => {
            if (reachable) {
              consecutiveFailures = 0;
              return;
            }
            consecutiveFailures += 1;
            app.log.warn(
              {
                lsAddress: config.antigravityLsAddress,
                consecutiveFailures,
                maxFailures: LS_WATCHDOG_MAX_FAILURES,
              },
              "Antigravity Language Server probe failed",
            );
            if (consecutiveFailures >= LS_WATCHDOG_MAX_FAILURES) {
              app.log.error(
                { lsAddress: config.antigravityLsAddress },
                "Parent Antigravity Language Server is gone; exiting sidecar to release port",
              );
              void shutdown("LS_UNREACHABLE", 1);
            }
          })
          .finally(() => {
            probeInFlight = false;
          });
      }, LS_WATCHDOG_INTERVAL_MS);
      lsWatchdogTimer.unref();
    }
  }
}

main().catch((error) => {
  console.error("Failed to start Pocket Agy bridge:", error);
  process.exit(1);
});
