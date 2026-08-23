/**
 * M2 ValidationModule 契约类型断言。
 * 编译期验证生成的类型形状符合预期,不产出运行时代码。
 */
import type {
  ValidationIssue,
  ValidationIssueAnchor,
  ValidationRun,
  ValidationSummary,
} from "../index.js";

// 断言 1:status 必须是 RUNNING/PASSED/BLOCKED/FAILED 四个字面量的联合。
// BLOCKED=业务结论(有阻塞项),FAILED=系统故障,二者语义不同,不可混用。
const runningStatus: ValidationRun["status"] = "RUNNING";
const passedStatus: ValidationRun["status"] = "PASSED";
const blockedStatus: ValidationRun["status"] = "BLOCKED";
const failedStatus: ValidationRun["status"] = "FAILED";
void runningStatus;
void passedStatus;
void blockedStatus;
void failedStatus;

// 断言 2:severity 必须是 BLOCKING/WARNING 两个字面量的联合。
const blocking: ValidationIssue["severity"] = "BLOCKING";
const warning: ValidationIssue["severity"] = "WARNING";
void blocking;
void warning;

// 断言 3:anchor 必填且含 x/y/z 三个 number 分量——前端相机飞行目标。
const anchor: ValidationIssueAnchor = { x: 1, y: 2, z: 3 };
void anchor;

// 断言 4:ValidationIssue 可选 featureId(跨对象问题如 INPUT-001 无此字段),
// anchor 为必填引用类型。
const issue: ValidationIssue = {
  id: "11111111-1111-1111-1111-111111111111",
  validationRunId: "22222222-2222-2222-2222-222222222222",
  code: "TOPO-201",
  severity: "BLOCKING",
  message: "通道断连",
  featureId: null,
  anchor,
};
void issue;

// 断言 5:summary 的 byLayer 是字符串到数字的映射,键为规则层前缀。
const summary: ValidationSummary = {
  blockingCount: 1,
  warningCount: 0,
  byLayer: { TOPO: 1 },
};
void summary;
