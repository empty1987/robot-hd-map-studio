import Fastify from "fastify";
import { pathToFileURL } from "node:url";

export function buildServer() {
  const app = Fastify({ logger: true });

  app.get("/health", async () => ({ status: "UP" }));

  return app;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) {
  const app = buildServer();
  app.listen({ port: Number(process.env.PORT ?? 4000), host: "0.0.0.0" });
}
