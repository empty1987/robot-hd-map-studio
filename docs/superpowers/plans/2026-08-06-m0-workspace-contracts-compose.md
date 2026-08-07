# M0-1: Workspace 脚手架 + 共享 Contracts + Docker Compose 骨架 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 搭建 Web HD Map Studio 的多语言 Monorepo 骨架,建立 OpenAPI 驱动的共享 contracts(TypeScript + Java 双端代码生成),并提供最小可跑通的 Docker Compose 基础设施(PostGIS + MinIO)。这是后续所有 M0 子计划(数据库/API、asset-worker、Web 前端、端到端演示)的地基。

**Architecture:** pnpm workspace 管理 TypeScript 包(`packages/contracts`),Maven 管理 Java 服务(`services/studio-api`)。唯一的事实来源是 `packages/contracts/openapi/studio-api.yaml`;TypeScript 侧用 `openapi-typescript` 生成类型,Java 侧用 `openapi-generator-maven-plugin` 在编译期生成 DTO,两端都不手写重复的领域类型。

**Tech Stack:** pnpm 9 + Node 20、TypeScript 5(strict)、OpenAPI 3.1、openapi-typescript、Java 21、Spring Boot 3.3、Maven、openapi-generator-maven-plugin、Docker Compose、PostGIS 16-3.4、MinIO。

## Global Constraints

- 仅实现 M0 范围:会话与点云资产登记、分块 manifest API 骨架契约、只读浏览。不得在 contracts 中提前定义 MapRevision / SemanticFeature / ValidationRun / MapPackage / DeploymentJob 等 M1+ 才需要的 schema。
- TypeScript 使用严格模式(`strict: true`),禁止 `any` 逃逸到 contracts 导出类型。
- 所有 API、错误码、领域枚举必须在 `packages/contracts/openapi/studio-api.yaml` 中定义一次,前后端通过代码生成消费,不允许手写重复类型定义(此约束贯穿全部 M0 计划)。
- Java 21、Spring Boot 3.3.x、Maven(不使用 Gradle)。
- 浏览器与机器人网关之间没有直接依赖;本计划不涉及 ROS(项目使用 ROS 1)、Lanelet2 或发布逻辑。
- 点云是只读不可变资产的原则从 contracts 的字段设计开始体现:`PointCloudAsset` 一旦创建, `sha256`/`rawUri` 字段在 schema 语义上标注为不可变(通过 OpenAPI `readOnly` 标记 + 注释,实际不可变约束由数据库层强制,属于 M0-2 计划)。

---

## 文件结构总览

```text
robot-hd-map-studio/
├── package.json                        # 根 workspace,脚本聚合
├── pnpm-workspace.yaml
├── .editorconfig
├── .nvmrc
├── .gitignore                          # 追加 Node/Java/Docker 忽略项
├── eslint.config.mjs                   # 根共享 ESLint flat config
├── .prettierrc.json
├── packages/
│   └── contracts/
│       ├── package.json
│       ├── tsconfig.json
│       ├── openapi/
│       │   └── studio-api.yaml
│       └── src/
│           ├── index.ts
│           ├── generated/
│           │   └── schema.d.ts         # openapi-typescript 生成,不提交 git
│           └── __typecheck__/
│               └── session.typecheck.ts
├── services/
│   └── studio-api/
│       ├── pom.xml
│       └── src/
│           ├── main/
│           │   ├── java/com/hdmapstudio/studioapi/StudioApiApplication.java
│           │   └── resources/application.yml
│           └── test/
│               └── java/com/hdmapstudio/studioapi/
│                   ├── StudioApiApplicationTests.java
│                   └── contracts/GeneratedContractsSmokeTest.java
└── infra/
    └── compose/
        ├── docker-compose.yml
        └── .env.example
```

---

### Task 1: 根 Workspace 脚手架

**Files:**
- Create: `package.json`
- Create: `pnpm-workspace.yaml`
- Create: `.editorconfig`
- Create: `.nvmrc`
- Modify: `.gitignore`
- Create: `README.md`(占位,M0-5 计划会补全启动说明)

**Interfaces:**
- Consumes: 无(首个任务)
- Produces: `pnpm` workspace 根,后续所有 `packages/*`、`apps/*` 任务都在此 workspace 内注册。根 `package.json` 暴露脚本:`generate`(聚合所有包的代码生成)、`lint`、`typecheck`。

- [ ] **Step 1: 创建根 `package.json`**

```json
{
  "name": "robot-hd-map-studio",
  "version": "0.0.0",
  "private": true,
  "packageManager": "pnpm@9.12.0",
  "engines": {
    "node": ">=20.0.0"
  },
  "scripts": {
    "generate": "pnpm -r --if-present run generate",
    "typecheck": "pnpm -r --if-present run typecheck",
    "lint": "eslint . --max-warnings=0",
    "format": "prettier --write ."
  },
  "devDependencies": {
    "eslint": "^9.9.0",
    "@eslint/js": "^9.9.0",
    "typescript-eslint": "^8.3.0",
    "prettier": "^3.3.3"
  }
}
```

- [ ] **Step 2: 创建 `pnpm-workspace.yaml`**

```yaml
packages:
  - "apps/*"
  - "packages/*"
  - "services/asset-worker"
```

`services/studio-api` 是 Maven 项目,不加入 pnpm workspace;`services/asset-worker` 是 Node/TS 服务(M0-3 计划创建),需要加入以便复用 `contracts`。

- [ ] **Step 3: 创建 `.editorconfig`**

```ini
root = true

[*]
charset = utf-8
end_of_line = lf
insert_final_newline = true
trim_trailing_whitespace = true
indent_style = space
indent_size = 2

[*.java]
indent_size = 4

[*.md]
trim_trailing_whitespace = false
```

- [ ] **Step 4: 创建 `.nvmrc`**

```text
20
```

- [ ] **Step 5: 追加 `.gitignore`**

在仓库根 `.gitignore`(当前只有隐式的空文件或不存在,需新建/追加)追加以下内容:

```gitignore
# Node
node_modules/
dist/
*.tsbuildinfo
pnpm-lock.yaml.bak

# Java / Maven
target/
*.class

# 生成产物(由 contracts 代码生成产出,不提交)
packages/contracts/src/generated/
services/studio-api/target/generated-sources/

# Docker / 本地数据卷
infra/compose/.env
infra/compose/volumes/

# IDE
.idea/
.vscode/
*.iml

# OS
.DS_Store
Thumbs.db

# CodeGraph(本地索引缓存,已有 .codegraph/.gitignore 但根层再兜底)
.codegraph/*.db
.codegraph/*.db-shm
.codegraph/*.db-wal
```

- [ ] **Step 6: 创建占位 `README.md`**

```markdown
# Web HD Map Studio

园区轮式保安机器人高清语义地图生产工作台。

> 完整产品与工程方案见 `Web_HD_Map_Studio_完整方案与Claude_Code实施蓝图.md` 及 `docs/`。当前仓库按 M0 → M1 → M2 → M3 里程碑顺序实现,详见 `CLAUDE.md`。

## 启动方式

> 本节将在 M0 各子计划完成后逐步补全(见 `docs/superpowers/plans/`)。
```

- [ ] **Step 7: 验证 workspace 根可被 pnpm 识别**

Run: `pnpm install --frozen-lockfile=false`
Expected: 命令成功退出(此时没有任何子包,`pnpm install` 应无错误地完成,生成 `pnpm-lock.yaml`)。

- [ ] **Step 8: Commit**

```bash
git add package.json pnpm-workspace.yaml .editorconfig .nvmrc .gitignore README.md pnpm-lock.yaml
git commit -m "chore: 初始化 pnpm workspace 根结构"
```

---

### Task 2: 共享 ESLint + Prettier 配置

**Files:**
- Create: `eslint.config.mjs`
- Create: `.prettierrc.json`
- Create: `.prettierignore`

**Interfaces:**
- Consumes: Task 1 的根 `package.json`(devDependencies 中的 eslint/prettier)
- Produces: 根级 `eslint.config.mjs`,供 `packages/contracts`、后续 `apps/studio-web`、`services/asset-worker` 继承(各子包如需覆盖规则,在自己目录下扩展,不重新定义基础规则)。

- [ ] **Step 1: 创建 `eslint.config.mjs`**

```javascript
// 根 ESLint flat config:所有 TS 包/应用共享的基础规则。
import js from "@eslint/js";
import tseslint from "typescript-eslint";

export default tseslint.config(
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    ignores: [
      "**/dist/**",
      "**/node_modules/**",
      "**/generated/**",
      "**/target/**",
    ],
  },
  {
    rules: {
      "@typescript-eslint/no-unused-vars": [
        "error",
        { argsIgnorePattern: "^_" },
      ],
      "@typescript-eslint/no-explicit-any": "error",
    },
  },
);
```

- [ ] **Step 2: 创建 `.prettierrc.json`**

```json
{
  "semi": true,
  "singleQuote": false,
  "trailingComma": "all",
  "printWidth": 100
}
```

- [ ] **Step 3: 创建 `.prettierignore`**

```text
dist
generated
node_modules
target
pnpm-lock.yaml
```

- [ ] **Step 4: 安装依赖并验证 lint 命令可运行**

Run: `pnpm install && pnpm lint`
Expected: 因为还没有任何 `.ts` 源文件,ESLint 报 "No files matching the pattern" 或直接通过(退出码 0)。不应出现配置解析错误。

- [ ] **Step 5: Commit**

```bash
git add eslint.config.mjs .prettierrc.json .prettierignore pnpm-lock.yaml
git commit -m "chore: 添加共享 ESLint/Prettier 配置"
```

---

### Task 3: contracts 包骨架 + OpenAPI M0 契约

**Files:**
- Create: `packages/contracts/package.json`
- Create: `packages/contracts/tsconfig.json`
- Create: `packages/contracts/openapi/studio-api.yaml`

**Interfaces:**
- Consumes: Task 1/2 的 workspace 与 lint 配置
- Produces: `studio-api.yaml` 中定义的 schema 名称是后续所有计划(M0-2 API、M0-3 asset-worker、M0-4 前端)引用的唯一契约来源:`MapProject`、`MapSession`、`SessionStatus`、`PointCloudAsset`、`ChunkManifest`、`ChunkDescriptor`、`TrajectoryKeyframe`、`Role`、`ErrorCode`、`ApiError`。

- [ ] **Step 1: 创建 `packages/contracts/package.json`**

```json
{
  "name": "@hdmap/contracts",
  "version": "0.0.0",
  "private": true,
  "type": "module",
  "main": "./src/index.ts",
  "types": "./src/index.ts",
  "scripts": {
    "generate": "openapi-typescript openapi/studio-api.yaml -o src/generated/schema.d.ts",
    "typecheck": "pnpm run generate && tsc --noEmit"
  },
  "devDependencies": {
    "openapi-typescript": "^7.4.0",
    "typescript": "^5.5.4"
  }
}
```

- [ ] **Step 2: 创建 `packages/contracts/tsconfig.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "module": "ESNext",
    "moduleResolution": "Bundler",
    "strict": true,
    "noUncheckedIndexedAccess": true,
    "skipLibCheck": true,
    "declaration": true,
    "outDir": "dist",
    "rootDir": "src"
  },
  "include": ["src"]
}
```

- [ ] **Step 3: 创建 `packages/contracts/openapi/studio-api.yaml`**

```yaml
openapi: 3.1.0
info:
  title: Web HD Map Studio API
  version: "0.1.0-m0"
  description: >
    M0 阶段契约:会话与点云资产登记、分块 manifest 只读浏览、身份权限基线。
    不包含 MapRevision / SemanticFeature / ValidationRun / MapPackage /
    DeploymentJob —— 这些属于 M1 及以后里程碑,将在后续版本追加。

servers:
  - url: /api/v1

paths:
  /map-projects:
    post:
      operationId: createMapProject
      summary: 创建园区项目(M0 仅供夹具/管理脚本调用)
      security:
        - bearerAuth: [SYSTEM_WORKER]
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/CreateMapProjectRequest"
      responses:
        "201":
          description: 项目已创建
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapProject"
        "400":
          $ref: "#/components/responses/BadRequest"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"

  /map-projects/{projectId}/sessions:
    post:
      operationId: createMapSession
      summary: 为项目创建地图会话(M0 仅供夹具/管理脚本调用)
      security:
        - bearerAuth: [SYSTEM_WORKER]
      parameters:
        - $ref: "#/components/parameters/ProjectId"
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/CreateMapSessionRequest"
      responses:
        "201":
          description: 会话已创建
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapSession"
        "400":
          $ref: "#/components/responses/BadRequest"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-sessions/{sessionId}:
    get:
      operationId: getMapSession
      summary: 读取会话详情(项目、点云资产、状态)
      security:
        - bearerAuth:
            [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      responses:
        "200":
          description: 会话详情
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapSession"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-sessions/{sessionId}/point-cloud/manifest:
    get:
      operationId: getPointCloudManifest
      summary: 读取会话绑定点云资产的分块/LOD/轨迹清单(只读)
      security:
        - bearerAuth: [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      responses:
        "200":
          description: 分块 manifest
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ChunkManifest"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /gateway/assets:
    post:
      operationId: registerPointCloudAsset
      summary: 机器人网关登记点云资产(哈希、坐标系、原点、采集时间)
      security:
        - bearerAuth: [ROBOT_GATEWAY, SYSTEM_WORKER]
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/RegisterPointCloudAssetRequest"
      responses:
        "201":
          description: 资产已登记
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/PointCloudAsset"
        "400":
          $ref: "#/components/responses/BadRequest"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"

components:
  securitySchemes:
    bearerAuth:
      type: http
      scheme: bearer
      bearerFormat: JWT

  parameters:
    ProjectId:
      name: projectId
      in: path
      required: true
      schema:
        type: string
        format: uuid
    SessionId:
      name: sessionId
      in: path
      required: true
      schema:
        type: string
        format: uuid

  responses:
    BadRequest:
      description: 请求参数或业务校验失败
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"
    Unauthorized:
      description: 缺少或无效的身份令牌
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"
    Forbidden:
      description: 角色无权限执行该操作
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"
    NotFound:
      description: 资源不存在
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"

  schemas:
    Role:
      type: string
      description: 蓝图 7.1 定义的角色权限矩阵
      enum:
        - MAP_EDITOR
        - MAP_REVIEWER
        - DEPLOYMENT_MANAGER
        - ROBOT_GATEWAY
        - SYSTEM_WORKER

    SessionStatus:
      type: string
      description: 蓝图 2.2 定义的地图会话状态机(M0 只会产出 ASSET_INGESTED)
      enum:
        - ASSET_INGESTED
        - EDITING
        - VALIDATING
        - READY_FOR_APPROVAL
        - APPROVED
        - DEPLOYING
        - DELIVERED
        - FAILED
        - ROLLBACK_REQUESTED

    ErrorCode:
      type: string
      enum:
        - UNAUTHORIZED
        - FORBIDDEN
        - PROJECT_NOT_FOUND
        - SESSION_NOT_FOUND
        - ASSET_NOT_FOUND
        - ASSET_HASH_MISMATCH
        - ASSET_COORDINATE_ORIGIN_MISSING
        - ASSET_INCOMPLETE
        - VALIDATION_ERROR
        - INTERNAL_ERROR

    ApiError:
      type: object
      required: [code, message, traceId]
      properties:
        code:
          $ref: "#/components/schemas/ErrorCode"
        message:
          type: string
        traceId:
          type: string
        details:
          type: object
          additionalProperties: true

    CoordinateOrigin:
      type: object
      required: [srid, x, y, z]
      properties:
        srid:
          type: integer
        x:
          type: number
        y:
          type: number
        z:
          type: number

    CreateMapProjectRequest:
      type: object
      required: [siteId, robotModel, srid, origin]
      properties:
        siteId:
          type: string
        robotModel:
          type: string
        srid:
          type: integer
        origin:
          $ref: "#/components/schemas/CoordinateOrigin"

    MapProject:
      allOf:
        - $ref: "#/components/schemas/CreateMapProjectRequest"
        - type: object
          required: [id, createdAt]
          properties:
            id:
              type: string
              format: uuid
              readOnly: true
            createdAt:
              type: string
              format: date-time
              readOnly: true

    CreateMapSessionRequest:
      type: object
      properties:
        createdBy:
          type: string

    MapSession:
      type: object
      required: [id, projectId, status, createdAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        projectId:
          type: string
          format: uuid
        pointCloudAssetId:
          type: string
          format: uuid
          nullable: true
        status:
          $ref: "#/components/schemas/SessionStatus"
        createdBy:
          type: string
          nullable: true
        createdAt:
          type: string
          format: date-time
          readOnly: true

    RegisterPointCloudAssetRequest:
      type: object
      required: [sessionId, sha256, rawUri, srid, origin, capturedAt]
      properties:
        sessionId:
          type: string
          format: uuid
        sha256:
          type: string
          pattern: "^[a-f0-9]{64}$"
        rawUri:
          type: string
        srid:
          type: integer
        origin:
          $ref: "#/components/schemas/CoordinateOrigin"
        capturedAt:
          type: string
          format: date-time

    PointCloudAsset:
      type: object
      required: [id, sha256, rawUri, srid, origin, capturedAt, createdAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        sha256:
          type: string
          readOnly: true
          description: 上传后不可覆盖;重新建图只能新建资产版本
        rawUri:
          type: string
          readOnly: true
        manifestUri:
          type: string
          nullable: true
          description: asset-worker 生成 manifest 后写入
        srid:
          type: integer
        origin:
          $ref: "#/components/schemas/CoordinateOrigin"
        capturedAt:
          type: string
          format: date-time
        createdAt:
          type: string
          format: date-time
          readOnly: true

    ChunkDescriptor:
      type: object
      required: [chunkId, lod, boundingBox, pointCount, uri]
      properties:
        chunkId:
          type: string
        lod:
          type: integer
          minimum: 0
        boundingBox:
          type: array
          minItems: 6
          maxItems: 6
          items:
            type: number
          description: "[minX, minY, minZ, maxX, maxY, maxZ]"
        pointCount:
          type: integer
        uri:
          type: string
          description: 短时预签名访问 URL

    TrajectoryKeyframe:
      type: object
      required: [sequence, position, headingDeg, timestamp]
      properties:
        sequence:
          type: integer
        position:
          type: array
          minItems: 3
          maxItems: 3
          items:
            type: number
        headingDeg:
          type: number
        timestamp:
          type: string
          format: date-time

    ChunkManifest:
      type: object
      required: [pointCloudAssetId, srid, origin, chunks, trajectory]
      properties:
        pointCloudAssetId:
          type: string
          format: uuid
        srid:
          type: integer
        origin:
          $ref: "#/components/schemas/CoordinateOrigin"
        chunks:
          type: array
          items:
            $ref: "#/components/schemas/ChunkDescriptor"
        trajectory:
          type: array
          items:
            $ref: "#/components/schemas/TrajectoryKeyframe"
```

- [ ] **Step 4: Commit**

```bash
git add packages/contracts/package.json packages/contracts/tsconfig.json packages/contracts/openapi/studio-api.yaml
git commit -m "feat(contracts): 定义 M0 OpenAPI 契约(会话/资产/manifest/角色/错误码)"
```

---

### Task 4: TypeScript 代码生成接线 + Typecheck 冒烟测试

**Files:**
- Create: `packages/contracts/src/index.ts`
- Create: `packages/contracts/src/__typecheck__/session.typecheck.ts`

**Interfaces:**
- Consumes: Task 3 的 `studio-api.yaml`
- Produces: `packages/contracts` 导出的类型别名 `MapProject`、`MapSession`、`PointCloudAsset`、`ChunkManifest`、`Role`、`ErrorCode`、`ApiError`,供 M0-2(Java 侧独立生成,不消费此包)、M0-3(`services/asset-worker`)、M0-4(`apps/studio-web`)通过 `import type { X } from "@hdmap/contracts"` 使用。

- [ ] **Step 1: 先验证生成命令在无 `src/index.ts` 时也能产出 `schema.d.ts`(RED)**

Run: `pnpm --filter @hdmap/contracts run generate`
Expected: 成功生成 `packages/contracts/src/generated/schema.d.ts`(此时仓库里还没有 `index.ts` 引用它,`pnpm typecheck` 会因为 `index.ts` 不存在而失败 —— 这就是本任务要修复的 RED 状态)。

Run: `pnpm --filter @hdmap/contracts run typecheck`
Expected: FAIL,报 `src/index.ts` 或入口文件缺失 / `main` 字段找不到对应文件。

- [ ] **Step 2: 创建 `packages/contracts/src/index.ts`**

```typescript
// 唯一的类型出口:所有跨包共享类型都从这里导出,
// 具体字段定义来自 openapi-typescript 生成的 generated/schema.d.ts,
// 本文件只做别名转换,禁止手写重复字段。
import type { components } from "./generated/schema.js";

export type Role = components["schemas"]["Role"];
export type SessionStatus = components["schemas"]["SessionStatus"];
export type ErrorCode = components["schemas"]["ErrorCode"];
export type ApiError = components["schemas"]["ApiError"];
export type CoordinateOrigin = components["schemas"]["CoordinateOrigin"];
export type MapProject = components["schemas"]["MapProject"];
export type MapSession = components["schemas"]["MapSession"];
export type PointCloudAsset = components["schemas"]["PointCloudAsset"];
export type ChunkDescriptor = components["schemas"]["ChunkDescriptor"];
export type TrajectoryKeyframe = components["schemas"]["TrajectoryKeyframe"];
export type ChunkManifest = components["schemas"]["ChunkManifest"];
export type RegisterPointCloudAssetRequest =
  components["schemas"]["RegisterPointCloudAssetRequest"];
export type CreateMapProjectRequest =
  components["schemas"]["CreateMapProjectRequest"];
export type CreateMapSessionRequest =
  components["schemas"]["CreateMapSessionRequest"];
```

- [ ] **Step 3: 创建类型冒烟测试 `packages/contracts/src/__typecheck__/session.typecheck.ts`**

这个文件不是运行时测试,而是编译期断言:如果生成类型的字段名或必填项发生非预期变化,`tsc --noEmit` 会直接报错。

```typescript
import type { MapSession, ChunkManifest, ApiError, Role } from "../index.js";

// 断言 1:MapSession 必须包含状态机与资产绑定字段。
const sampleSession: MapSession = {
  id: "11111111-1111-1111-1111-111111111111",
  projectId: "22222222-2222-2222-2222-222222222222",
  pointCloudAssetId: null,
  status: "ASSET_INGESTED",
  createdBy: null,
  createdAt: "2026-08-06T00:00:00Z",
};

// 断言 2:ChunkManifest 必须携带坐标基准与轨迹,防止前端在渲染前拿不到坐标系。
const sampleManifest: ChunkManifest = {
  pointCloudAssetId: sampleSession.id,
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  chunks: [],
  trajectory: [],
};

// 断言 3:角色枚举必须覆盖蓝图 7.1 的五种角色,拼写错误在这里会编译失败。
const roles: Role[] = [
  "MAP_EDITOR",
  "MAP_REVIEWER",
  "DEPLOYMENT_MANAGER",
  "ROBOT_GATEWAY",
  "SYSTEM_WORKER",
];

// 断言 4:ApiError 必须带 traceId,呼应蓝图 12.4 的可观测性要求。
const sampleError: ApiError = {
  code: "SESSION_NOT_FOUND",
  message: "session not found",
  traceId: "trace-abc",
};

void sampleSession;
void sampleManifest;
void roles;
void sampleError;
```

- [ ] **Step 4: 运行 typecheck 验证通过(GREEN)**

Run: `pnpm --filter @hdmap/contracts run typecheck`
Expected: PASS,退出码 0,无 TypeScript 错误。

- [ ] **Step 5: 运行 lint 验证无 `any` 逃逸**

Run: `pnpm lint`
Expected: PASS(`src/generated/**` 已在 `eslint.config.mjs` 中被 ignore,不会因生成代码报错)。

- [ ] **Step 6: Commit**

注意 `src/generated/` 已在 `.gitignore` 中排除,不提交生成产物,只提交源文件:

```bash
git add packages/contracts/src/index.ts packages/contracts/src/__typecheck__/session.typecheck.ts pnpm-lock.yaml
git commit -m "feat(contracts): 接入 TypeScript 代码生成与类型冒烟测试"
```

---

### Task 5: studio-api Maven 骨架(最小 Spring Boot 应用)

**Files:**
- Create: `services/studio-api/pom.xml`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/StudioApiApplication.java`
- Create: `services/studio-api/src/main/resources/application.yml`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/StudioApiApplicationTests.java`

**Interfaces:**
- Consumes: 无跨包依赖(纯 Java 骨架)
- Produces: 可通过 `mvn spring-boot:run` 启动、`/actuator/health` 返回 200 的最小应用,供 Task 6 接入生成模型、M0-2 计划接入真实业务端点。

- [ ] **Step 1: 创建 `services/studio-api/pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.3.4</version>
    <relativePath/>
  </parent>

  <groupId>com.hdmapstudio</groupId>
  <artifactId>studio-api</artifactId>
  <version>0.0.1-m0</version>
  <name>studio-api</name>
  <description>Web HD Map Studio - 会话/草稿/锁/审计/审批业务与会话服务</description>

  <properties>
    <java.version>21</java.version>
    <openapi-generator.version>7.8.0</openapi-generator.version>
  </properties>

  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-actuator</artifactId>
    </dependency>
    <dependency>
      <groupId>com.fasterxml.jackson.datatype</groupId>
      <artifactId>jackson-datatype-jsr310</artifactId>
    </dependency>
    <dependency>
      <groupId>io.swagger.core.v3</groupId>
      <artifactId>swagger-annotations</artifactId>
      <version>2.2.22</version>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

- [ ] **Step 2: 创建启动类 `StudioApiApplication.java`**

```java
package com.hdmapstudio.studioapi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class StudioApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(StudioApiApplication.class, args);
    }
}
```

- [ ] **Step 3: 创建 `application.yml`**

```yaml
server:
  port: 8080

management:
  endpoints:
    web:
      exposure:
        include: health,info

spring:
  application:
    name: studio-api
```

- [ ] **Step 4: 写失败的上下文加载测试(RED)**

先确认测试文件在没有主类正确配置时会失败。创建测试:

```java
package com.hdmapstudio.studioapi;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class StudioApiApplicationTests {

    @Test
    void contextLoads() {
    }
}
```

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: 在 Step 1-3 完成前运行会因缺少主类 FAIL;完成 Step 1-3 后应 PASS。此步骤按顺序执行时,先写测试文件,再确认它此刻已经能通过(因为 Step 1-3 已经创建了必需文件)属于合理的脚手架顺序 —— 关键验证点是下一步的显式运行。

- [ ] **Step 5: 运行测试验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: PASS,`BUILD SUCCESS`。

- [ ] **Step 6: 启动应用验证健康检查**

Run: `mvn -f services/studio-api/pom.xml spring-boot:run &` 等待启动后 `curl -sf http://localhost:8080/actuator/health`,再停止进程。
Expected: 返回 `{"status":"UP"}`。

- [ ] **Step 7: Commit**

```bash
git add services/studio-api/pom.xml services/studio-api/src
git commit -m "chore(studio-api): 初始化最小 Spring Boot 骨架与健康检查"
```

---

### Task 6: Java 代码生成接线(openapi-generator-maven-plugin)

**Files:**
- Modify: `services/studio-api/pom.xml`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java`

**Interfaces:**
- Consumes: Task 3 的 `packages/contracts/openapi/studio-api.yaml`(通过相对路径 `../../packages/contracts/openapi/studio-api.yaml` 引用,跨语言复用同一份契约文件)
- Produces: `com.hdmapstudio.studioapi.contracts.*` 包下的生成模型(`MapProject`、`MapSession`、`PointCloudAsset`、`ChunkManifest`、`Role`、`ErrorCode` 等),供 M0-2 计划的 Controller/Service 直接使用,不再手写 DTO。

- [ ] **Step 1: 在 `pom.xml` 的 `<dependencies>` 中新增生成代码运行所需依赖**

```xml
    <dependency>
      <groupId>jakarta.validation</groupId>
      <artifactId>jakarta.validation-api</artifactId>
    </dependency>
    <dependency>
      <groupId>com.fasterxml.jackson.core</groupId>
      <artifactId>jackson-annotations</artifactId>
    </dependency>
```

- [ ] **Step 2: 在 `pom.xml` 的 `<build><plugins>` 中新增 `openapi-generator-maven-plugin`**

```xml
      <plugin>
        <groupId>org.openapitools</groupId>
        <artifactId>openapi-generator-maven-plugin</artifactId>
        <version>${openapi-generator.version}</version>
        <executions>
          <execution>
            <id>generate-domain-models</id>
            <phase>generate-sources</phase>
            <goals>
              <goal>generate</goal>
            </goals>
            <configuration>
              <inputSpec>${project.basedir}/../../packages/contracts/openapi/studio-api.yaml</inputSpec>
              <generatorName>spring</generatorName>
              <generateApis>false</generateApis>
              <generateApiTests>false</generateApiTests>
              <generateApiDocumentation>false</generateApiDocumentation>
              <generateModels>true</generateModels>
              <generateModelTests>false</generateModelTests>
              <generateModelDocumentation>false</generateModelDocumentation>
              <generateSupportingFiles>false</generateSupportingFiles>
              <modelPackage>com.hdmapstudio.studioapi.contracts</modelPackage>
              <configOptions>
                <useJakartaEe>true</useJakartaEe>
                <useSpringBoot3>true</useSpringBoot3>
                <serializableModel>true</serializableModel>
                <dateLibrary>java8</dateLibrary>
              </configOptions>
            </configuration>
          </execution>
        </executions>
      </plugin>
```

- [ ] **Step 3: 写失败的冒烟测试(RED),验证生成模型存在且字段正确**

```java
package com.hdmapstudio.studioapi.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GeneratedContractsSmokeTest {

    @Test
    void mapSessionHasStatusAndProjectBinding() {
        MapSession session = new MapSession();
        session.setId(java.util.UUID.randomUUID());
        session.setProjectId(java.util.UUID.randomUUID());
        session.setStatus(SessionStatus.ASSET_INGESTED);

        assertThat(session.getStatus()).isEqualTo(SessionStatus.ASSET_INGESTED);
        assertThat(session.getProjectId()).isNotNull();
    }

    @Test
    void pointCloudAssetCarriesHashAndOrigin() {
        PointCloudAsset asset = new PointCloudAsset();
        asset.setSha256("a".repeat(64));

        CoordinateOrigin origin = new CoordinateOrigin();
        origin.setSrid(4547);
        origin.setX(0.0);
        origin.setY(0.0);
        origin.setZ(0.0);
        asset.setOrigin(origin);

        assertThat(asset.getSha256()).hasSize(64);
        assertThat(asset.getOrigin().getSrid()).isEqualTo(4547);
    }
}
```

Run(在新增插件配置之前,先确认此测试因找不到 `MapSession`/`PointCloudAsset`/`CoordinateOrigin`/`SessionStatus` 类而编译失败): `mvn -q -f services/studio-api/pom.xml test`
Expected: FAIL,编译错误 "cannot find symbol"。

- [ ] **Step 4: 触发代码生成并验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml generate-sources test`
Expected: `generate-sources` 阶段在 `target/generated-sources/openapi/src/main/java/com/hdmapstudio/studioapi/contracts/` 下产出模型类;测试 PASS。

- [ ] **Step 5: 确认生成目录已被 `.gitignore` 排除,不提交生成代码**

Run: `git status --short services/studio-api/target`
Expected: 无输出(该目录已在 Task 1 的 `.gitignore` 中排除)。

- [ ] **Step 6: Commit**

```bash
git add services/studio-api/pom.xml services/studio-api/src/test
git commit -m "feat(studio-api): 接入 OpenAPI 生成模型,验证与 contracts 一致"
```

---

### Task 7: Docker Compose 基础设施骨架(PostGIS + MinIO)

**Files:**
- Create: `infra/compose/docker-compose.yml`
- Create: `infra/compose/.env.example`

**Interfaces:**
- Consumes: 无(纯基础设施,不依赖应用代码)
- Produces: `postgres` 服务(供 M0-2 计划的 Flyway 迁移和 Studio API 连接)、`minio` 服务(供 M0-3 asset-worker 和 M0-2 API 生成/读取预签名 URL)。服务名 `postgres`、`minio` 是后续计划里 `application.yml`/环境变量中数据源地址的固定约定,不可更改。

- [ ] **Step 1: 创建 `infra/compose/.env.example`**

```env
POSTGRES_DB=hdmap_studio
POSTGRES_USER=hdmap
POSTGRES_PASSWORD=hdmap_dev_password

MINIO_ROOT_USER=hdmap_minio
MINIO_ROOT_PASSWORD=hdmap_minio_dev_password
MINIO_BUCKET=hdmap-point-cloud
```

- [ ] **Step 2: 创建 `infra/compose/docker-compose.yml`**

```yaml
name: hdmap-studio

services:
  postgres:
    image: postgis/postgis:16-3.4
    environment:
      POSTGRES_DB: ${POSTGRES_DB}
      POSTGRES_USER: ${POSTGRES_USER}
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}
    ports:
      - "5432:5432"
    volumes:
      - postgres-data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${POSTGRES_USER} -d ${POSTGRES_DB}"]
      interval: 5s
      timeout: 5s
      retries: 10

  minio:
    image: minio/minio:RELEASE.2024-08-29T01-40-52Z
    command: server /data --console-address ":9001"
    environment:
      MINIO_ROOT_USER: ${MINIO_ROOT_USER}
      MINIO_ROOT_PASSWORD: ${MINIO_ROOT_PASSWORD}
    ports:
      - "9000:9000"
      - "9001:9001"
    volumes:
      - minio-data:/data
    healthcheck:
      test: ["CMD", "mc", "ready", "local"]
      interval: 5s
      timeout: 5s
      retries: 10

volumes:
  postgres-data:
  minio-data:
```

`studio-api`(M0-2)、`asset-worker`(M0-3)、`studio-web`(M0-4)三个服务块会在各自计划里以 `docker compose -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.override.yml`(或直接追加到本文件)方式补充,本任务只负责基础设施两个服务。

- [ ] **Step 3: 验证 compose 配置语法正确**

Run: `cp infra/compose/.env.example infra/compose/.env && docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env config --quiet`
Expected: 退出码 0,无输出(语法与变量插值均正确)。

- [ ] **Step 4: 验证服务能启动且健康检查通过**

Run: `docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d`
等待约 15 秒后运行: `docker compose -f infra/compose/docker-compose.yml ps --format json`
Expected: `postgres` 和 `minio` 两个服务的 `Health` 字段均为 `healthy`。

Run(清理): `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 5: Commit**

```bash
git add infra/compose/docker-compose.yml infra/compose/.env.example
git commit -m "feat(infra): 添加 PostGIS/MinIO Docker Compose 基础设施骨架"
```

---

### Task 8: 根脚本收尾与全量 Bootstrap 验证

**Files:**
- Modify: `package.json`(根)
- Modify: `README.md`

**Interfaces:**
- Consumes: Task 1–7 全部产物
- Produces: 一条命令 `pnpm run bootstrap` 验证整个 M0-1 骨架自洽,供 M0-5 计划(端到端一键启动)复用同一套脚本约定。

- [ ] **Step 1: 在根 `package.json` 的 `scripts` 中新增 `bootstrap` 脚本**

```json
    "bootstrap": "pnpm install && pnpm run generate && pnpm run typecheck && pnpm run lint"
```

(完整 `scripts` 块此时应为:)

```json
  "scripts": {
    "generate": "pnpm -r --if-present run generate",
    "typecheck": "pnpm -r --if-present run typecheck",
    "lint": "eslint . --max-warnings=0",
    "format": "prettier --write .",
    "bootstrap": "pnpm install && pnpm run generate && pnpm run typecheck && pnpm run lint"
  }
```

- [ ] **Step 2: 更新 `README.md` 的启动方式章节**

```markdown
## 启动方式(M0-1:workspace/contracts/compose 骨架)

```bash
# 1. 安装依赖、生成 contracts 类型、类型检查、lint
pnpm run bootstrap

# 2. 启动基础设施(PostGIS + MinIO)
cp infra/compose/.env.example infra/compose/.env
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d

# 3. 构建并测试 studio-api(会自动生成 Java 端 contracts 模型)
mvn -q -f services/studio-api/pom.xml test
```

> 完整应用(会话 API、asset-worker、Web 前端)将随 M0-2 至 M0-5 计划逐步接入,详见 `docs/superpowers/plans/`。
```

- [ ] **Step 3: 端到端验证整条骨架命令链**

依次运行:

```bash
pnpm run bootstrap
cp infra/compose/.env.example infra/compose/.env
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d
mvn -q -f services/studio-api/pom.xml test
docker compose -f infra/compose/docker-compose.yml down -v
```

Expected: 全部命令退出码为 0。

- [ ] **Step 4: Commit**

```bash
git add package.json README.md
git commit -m "chore: 补全 bootstrap 脚本与 M0-1 启动说明"
```

---

## 完成后交给下一个计划的契约

- `packages/contracts/openapi/studio-api.yaml` 中的 schema 名称与字段是固定接口,M0-2(数据库表结构映射)、M0-3(asset-worker manifest 生成)、M0-4(前端 api-client 类型)三个计划必须直接复用,不得另起字段名。
- `infra/compose/docker-compose.yml` 中的服务名 `postgres`(5432)、`minio`(9000/9001)是后续计划里连接字符串的固定约定。
- `services/studio-api` 的 Maven 坐标 `com.hdmapstudio:studio-api`、生成模型包 `com.hdmapstudio.studioapi.contracts` 是 M0-2 计划编写 Controller/Repository 时的基础包路径(建议业务代码放在 `com.hdmapstudio.studioapi.session` / `com.hdmapstudio.studioapi.asset` 等子包)。
