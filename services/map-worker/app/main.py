"""map-worker FastAPI 入口。

模式沿用 asset-worker(M0-3):无状态、不连数据库、内部端点无鉴权(约束 9)。
快照 JSON 解析失败 → 400;worker 内部异常 → 500(见内部契约"响应(400/500)")。
"""
import logging

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

from app.config import METERS_PER_DEGREE_LAT  # noqa: F401  (约束 1:反算实现在此模块树)
from app.models import (
    ValidateRequest, ValidateResponse, PointCloudMeta,
    BuildRequest, BuildResponse,
)
from app.validation.runner import run_validation
from app.building.runner import run_build

logger = logging.getLogger("map-worker")


def create_app() -> FastAPI:
    app = FastAPI(title="map-worker")

    @app.get("/health")
    async def health() -> dict:
        return {"status": "UP"}

    @app.exception_handler(ValueError)
    async def bad_snapshot(_request: Request, exc: ValueError):
        # 快照 JSON 解析失败(快照是 studio-api 冻结的,解析失败=bug)→ 400
        logger.warning("快照解析失败: %s", exc)
        return JSONResponse(status_code=400, content={"code": "BAD_SNAPSHOT", "message": str(exc)})

    @app.post("/internal/validate", response_model=ValidateResponse)
    async def validate(request: Request, req: ValidateRequest) -> ValidateResponse:
        # 约束 10:读 X-Trace-Id 关联 studio-api 侧链路(Java 端 MapWorkerClient 发送)
        trace_id = request.headers.get("x-trace-id", "unknown")
        logger.info("校验请求 snapshotId=%s traceId=%s", req.snapshot_id, trace_id)
        # worker 内部未捕获异常由 FastAPI 默认 → 500
        return run_validation(req.snapshot_content, req.point_cloud_meta)

    @app.post("/internal/build", response_model=BuildResponse)
    async def build(request: Request, req: BuildRequest) -> BuildResponse:
        # 约束 10:读 X-Trace-Id 关联 studio-api 侧链路
        trace_id = request.headers.get("x-trace-id", "unknown")
        logger.info("构建请求 snapshotId=%s validationRunId=%s traceId=%s",
                    req.snapshot_id, req.validation_run_id, trace_id)
        # worker 内部未捕获异常由 FastAPI 默认 → 500
        result = run_build(req.snapshot_content, req.point_cloud_meta,
                           req.validation_run_id, req.snapshot_id)
        return BuildResponse(**result)

    return app


app = create_app()
