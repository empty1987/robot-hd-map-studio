# 阶段 1:装依赖(利用层缓存)
# 注意:build context 是仓库根目录(与 asset-worker 一致),COPY 路径须带
# services/map-worker/ 前缀,否则在仓库根找不到这些文件。
FROM python:3.11-slim AS builder
WORKDIR /app
COPY services/map-worker/pyproject.toml .
RUN pip install --no-cache-dir --prefix=/install .

# 阶段 2:运行时(精简)
FROM python:3.11-slim
WORKDIR /app
# 运行时只需 curl 做健康检查(与 asset-worker healthcheck 一致)
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /install /usr/local
COPY services/map-worker/app ./app
EXPOSE 4001
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "4001"]
