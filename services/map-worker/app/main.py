"""map-worker FastAPI 入口。

模式沿用 asset-worker(M0-3):无状态、不连数据库、内部端点无鉴权(约束 9)。
POST /internal/validate 在任务 7 接真实规则,本任务先返回空 issues 占位。
"""
from fastapi import FastAPI

from app.models import ValidateResponse, ValidationSummaryModel


def create_app() -> FastAPI:
    app = FastAPI(title="map-worker")

    @app.get("/health")
    async def health() -> dict:
        # 与 asset-worker /health 形状一致
        return {"status": "UP"}

    @app.post("/internal/validate", response_model=ValidateResponse)
    async def validate() -> ValidateResponse:
        # 占位:任务 7 接 runner 跑真实规则
        return ValidateResponse(
            issues=[],
            summary=ValidationSummaryModel(
                blocking_count=0, warning_count=0,
                by_layer={"INPUT": 0, "GEO": 0, "TOPO": 0, "BIZ": 0},
            ),
        )

    return app


app = create_app()
