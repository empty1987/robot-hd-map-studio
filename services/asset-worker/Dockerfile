# 编译阶段:Node 侧构建产物(TypeScript -> dist)
FROM node:20-slim AS build
WORKDIR /workspace
COPY pnpm-workspace.yaml package.json ./
COPY packages/contracts packages/contracts
COPY services/asset-worker services/asset-worker
RUN corepack enable && corepack prepare pnpm@9.12.0 --activate
RUN pnpm install --frozen-lockfile=false
RUN pnpm --filter @hdmap/contracts run generate
RUN pnpm --filter @hdmap/asset-worker run build

# 编译阶段:PotreeConverter 从源码编译(BSD-2-clause,没有官方预编译 Linux 二进制)。
# 用较旧的 Ubuntu 22.04(glibc 2.35)编译——glibc 向后兼容,编译产物能在运行时阶段
# 更新的 Ubuntu 24.04(glibc 2.39)上直接运行,不需要跟运行时阶段用同一基础镜像。
# 依赖已实测确认(源码 CMakeLists.txt):cmake、build-essential(g++/make)、libtbb-dev。
FROM ubuntu:22.04 AS potree-converter-build
RUN apt-get update && apt-get install -y --no-install-recommends \
    git ca-certificates cmake build-essential libtbb-dev \
    && rm -rf /var/lib/apt/lists/*
# --depth 1 只拉最新提交;不指定分支,跟随仓库默认分支(已实测确认默认分支可直接
# cmake+make 编译成功,不依赖某个可能改名/不存在的具名分支)。
RUN git clone --depth 1 https://github.com/potree/PotreeConverter.git /tmp/potree-converter
WORKDIR /tmp/potree-converter/build
RUN cmake .. -DCMAKE_BUILD_TYPE=Release && cmake --build . --config Release -j"$(nproc)"

# 运行时镜像:Ubuntu 24.04,与官方 pdal/pdal Docker 镜像同一基础发行版(同 glibc 版本),
# 因此可以直接拷贝其 conda 环境里编译好的 pdal 二进制,不需要自己解决 PDAL 的 apt 打包
# 缺失问题(已实测确认:Debian bookworm 和 Ubuntu 24.04 官方仓库都没有 pdal 这个包)。
FROM ubuntu:24.04
WORKDIR /workspace/services/asset-worker

# 装 Node.js 20(NodeSource 官方源,与其余服务保持同一 Node 大版本)+ wget(健康检查用)
# + libtbb12(PotreeConverter 编译产物的运行时动态库依赖,只在编译阶段有不够,运行时也要装)。
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl ca-certificates gnupg wget libtbb12 \
    && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && rm -rf /var/lib/apt/lists/*

# 从官方 pdal/pdal 镜像拷贝完整 conda 环境(而非用 apt 安装——官方仓库没有可用的 pdal 包)。
COPY --from=pdal/pdal:latest /opt/conda/envs/pdal /opt/conda/envs/pdal
ENV PATH="/opt/conda/envs/pdal/bin:${PATH}"
ENV PROJ_DATA="/opt/conda/envs/pdal/share/proj"
ENV GDAL_DATA="/opt/conda/envs/pdal/share/gdal"

# PotreeConverter 动态链接 liblaszip.so(PotreeConverter 仓库 vendor 进来的 LASzip
# 子模块编译产物,跟可执行文件在同一 build 目录下,不在系统标准库路径),实测确认不拷贝
# 这个 .so 会导致 "error while loading shared libraries: liblaszip.so" 运行时报错。
COPY --from=potree-converter-build /tmp/potree-converter/build/PotreeConverter /usr/local/bin/PotreeConverter
COPY --from=potree-converter-build /tmp/potree-converter/build/liblaszip.so /usr/local/lib/liblaszip.so
RUN ldconfig

COPY --from=build /workspace/node_modules /workspace/node_modules
COPY --from=build /workspace/packages/contracts /workspace/packages/contracts
COPY --from=build /workspace/services/asset-worker/dist ./dist
COPY --from=build /workspace/services/asset-worker/node_modules ./node_modules
COPY --from=build /workspace/services/asset-worker/package.json ./package.json

EXPOSE 4000
CMD ["node", "dist/server.js"]
