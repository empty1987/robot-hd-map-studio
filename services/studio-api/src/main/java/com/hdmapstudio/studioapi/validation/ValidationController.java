package com.hdmapstudio.studioapi.validation;

import com.hdmapstudio.studioapi.contracts.ValidationIssue;
import com.hdmapstudio.studioapi.contracts.ValidationRun;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ValidationModule HTTP 端点(M2-1)。
 *
 * <p>角色矩阵与 RevisionModule 一致:写(发起校验)只有 MAP_EDITOR,
 * 读(查运行状态/问题列表)对审核与交付角色开放——他们需要看质量结论,
 * 但改不了任何判定(CLAUDE.md 模块边界:前端不改校验结果)。
 */
@RestController
@RequestMapping("/api/v1")
public class ValidationController {

    private final ValidationService validationService;

    public ValidationController(ValidationService validationService) {
        this.validationService = validationService;
    }

    /** 冻结当前草稿快照并创建校验运行。 */
    @PostMapping("/map-sessions/{sessionId}/revision/validate")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public ValidationRun startValidation(@PathVariable UUID sessionId) {
        return validationService.startValidation(sessionId);
    }

    /** 读取校验运行状态与摘要。 */
    @GetMapping("/validation-runs/{validationRunId}")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ValidationRun getValidationRun(@PathVariable UUID validationRunId) {
        return validationService.getValidationRunOrThrow(validationRunId);
    }

    /** 列出校验运行的全部问题。 */
    @GetMapping("/validation-runs/{validationRunId}/issues")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public List<ValidationIssue> listIssues(@PathVariable UUID validationRunId) {
        return validationService.listIssues(validationRunId);
    }
}
