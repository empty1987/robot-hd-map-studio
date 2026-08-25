package com.hdmapstudio.studioapi.mappackage;

import com.hdmapstudio.studioapi.contracts.MapPackage;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * PackageModule HTTP 端点(M2-6)。
 *
 * <p>角色矩阵与 ValidationModule 一致:写(触发构建)只有 MAP_EDITOR,
 * 读(查候选包)对审核与交付角色开放。
 */
@RestController
@RequestMapping("/api/v1")
public class PackageController {

    private final PackageService packageService;

    public PackageController(PackageService packageService) {
        this.packageService = packageService;
    }

    /** 对已通过校验的运行触发构建,幂等:已有候选包直接返回。 */
    @PostMapping("/validation-runs/{validationRunId}/build")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public MapPackage build(@PathVariable UUID validationRunId) {
        return packageService.build(validationRunId);
    }

    /** 查询校验运行对应的候选包,不存在则 404。 */
    @GetMapping("/validation-runs/{validationRunId}/package")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapPackage getPackage(@PathVariable UUID validationRunId) {
        return packageService.getByValidationRunId(validationRunId);
    }

    /** 按包 ID 查询候选包(APP 寻址方式;M2-6 的 validationRunId 寻址保留给 Web)。 */
    @GetMapping("/map-packages/{mapPackageId}")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapPackage getPackageById(@PathVariable UUID mapPackageId) {
        return packageService.getById(mapPackageId);
    }
}
