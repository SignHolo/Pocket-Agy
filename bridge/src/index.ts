import { loadConfig } from "./config.js";
import { createServer } from "./server.js";

async function main(): Promise<void> {
  const config = loadConfig();
  const { app, pairing, projectPrefs, liveEngine, agyCli } = await createServer(config);
  await Promise.all([pairing.load(), projectPrefs.load()]);
  agyCli.warmup();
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
  const shutdown = async (signal: string) => {
    if (shuttingDown) {
      return;
    }
    shuttingDown = true;
    app.log.info({ signal }, "Shutting down Pocket Agy bridge");
    try {
      await app.close();
      process.exit(0);
    } catch (error) {
      app.log.error({ err: error }, "Error during bridge shutdown");
      process.exit(1);
    }
  };

  process.once("SIGINT", () => void shutdown("SIGINT"));
  process.once("SIGTERM", () => void shutdown("SIGTERM"));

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
}

main().catch((error) => {
  console.error("Failed to start Pocket Agy bridge:", error);
  process.exit(1);
});
