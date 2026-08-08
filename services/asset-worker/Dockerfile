FROM node:20-slim AS build
WORKDIR /workspace
COPY pnpm-workspace.yaml package.json ./
COPY packages/contracts packages/contracts
COPY services/asset-worker services/asset-worker
RUN corepack enable && corepack prepare pnpm@9.12.0 --activate
RUN pnpm install --frozen-lockfile=false
RUN pnpm --filter @hdmap/contracts run generate
RUN pnpm --filter @hdmap/asset-worker run build

FROM node:20-slim
# pnpm 工作区在 node_modules 下用符号链接指向仓库根 node_modules/.pnpm 存储区
# 以及 packages/contracts 源码目录(相对路径带层级),因此运行阶段必须保留与
# 构建阶段一致的目录深度(/workspace/services/asset-worker),不能拍平到 /app
WORKDIR /workspace/services/asset-worker
# 健康检查依赖 wget;node:20-slim 基础镜像默认不含 wget/curl
RUN apt-get update && apt-get install -y --no-install-recommends wget && rm -rf /var/lib/apt/lists/*
COPY --from=build /workspace/node_modules /workspace/node_modules
COPY --from=build /workspace/packages/contracts /workspace/packages/contracts
COPY --from=build /workspace/services/asset-worker/dist ./dist
COPY --from=build /workspace/services/asset-worker/node_modules ./node_modules
COPY --from=build /workspace/services/asset-worker/package.json ./package.json
EXPOSE 4000
CMD ["node", "dist/server.js"]
