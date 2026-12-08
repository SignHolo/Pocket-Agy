import { loadConfig } from "./config.js";
import { createServer } from "./server.js";

async function main(): Promise<void> {
  const config = loadConfig();
  const { app } = await createServer(config);

  const shutdown = async (signal: string) => {
    app.log.info({ signal }, "Shutting down Pocket Agy bridge");
    await app.close();
    process.exit(0);
  };

  process.on("SIGINT", () => void shutdown("SIGINT"));
  process.on("SIGTERM", () => void shutdown("SIGTERM"));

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
