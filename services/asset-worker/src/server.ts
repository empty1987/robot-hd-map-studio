import Fastify from "fastify";
import { pathToFileURL } from "node:url";
import { StorageClient } from "./storageClient.js";
import { StudioApiClient } from "./studioApiClient.js";
import { processAsset, Sha256MismatchError, type ProcessAssetRequest } from "./processAsset.js";

export function buildServer() {
  const app = Fastify({ logger: true });

  const storage = new StorageClient({
    endpoint: process.env.MINIO_ENDPOINT ?? "http://localhost:9000",
    accessKeyId: process.env.MINIO_ACCESS_KEY ?? "hdmap_minio",
    secretAccessKey: process.env.MINIO_SECRET_KEY ?? "hdmap_minio_dev_password",
    bucket: process.env.MINIO_BUCKET ?? "hdmap-point-cloud",
  });
  const studioApi = new StudioApiClient({
    baseUrl: process.env.STUDIO_API_URL ?? "http://localhost:8080",
  });

  app.get("/health", async () => ({ status: "UP" }));

  app.post<{ Body: ProcessAssetRequest }>("/internal/process-asset", async (request, reply) => {
    try {
      const manifest = await processAsset(request.body, { storage, studioApi });
      return reply.status(200).send(manifest);
    } catch (error) {
      if (error instanceof Sha256MismatchError) {
        return reply.status(400).send({ code: "ASSET_HASH_MISMATCH", message: error.message });
      }
      request.log.error(error);
      return reply.status(500).send({ code: "INTERNAL_ERROR", message: "processing failed" });
    }
  });

  return app;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) {
  const app = buildServer();
  app.listen({ port: Number(process.env.PORT ?? 4000), host: "0.0.0.0" });
}
