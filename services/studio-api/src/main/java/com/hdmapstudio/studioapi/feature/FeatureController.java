package com.hdmapstudio.studioapi.feature;

import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsRequest;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** FeatureModule HTTP 端点(M1-2)。 */
@RestController
@RequestMapping("/api/v1")
public class FeatureController {

    private final FeatureService featureService;

    public FeatureController(FeatureService featureService) {
        this.featureService = featureService;
    }

    /** 幂等提交一批语义对象/关系编辑操作。 */
    @PostMapping("/map-revisions/{revisionId}/feature-operations")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public SubmitOperationsResponse submitFeatureOperations(
            @PathVariable UUID revisionId,
            @RequestHeader("X-Lock-Token") UUID lockToken,
            @Valid @RequestBody SubmitOperationsRequest request,
            Authentication authentication) {
        return featureService.submitFeatureOperations(
                revisionId,
                lockToken,
                request.getExpectedVersion(),
                authentication.getName(),
                request.getOperations());
    }

    /** 列出草稿下全部存活语义对象。 */
    @GetMapping("/map-revisions/{revisionId}/features")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public List<SemanticFeature> listFeatures(@PathVariable UUID revisionId) {
        return featureService.listFeatures(revisionId);
    }

    /** 列出草稿下全部存活对象关系。 */
    @GetMapping("/map-revisions/{revisionId}/relations")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public List<FeatureRelation> listRelations(@PathVariable UUID revisionId) {
        return featureService.listRelations(revisionId);
    }
}
