package com.hdmapstudio.studioapi.feature;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.EditOperationInput;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.UpdateFeature;
import com.hdmapstudio.studioapi.revision.RevisionService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * FeatureModule 业务服务(M1-2)。
 *
 * <p>{@link #submitFeatureOperations} 先调用 {@link RevisionService#submitOperations}
 * 完成锁/版本校验与 edit_operation 审计日志写入,成功后在**同一个事务**里逐条应用
 * 提交批次里的操作。两个方法都是默认 {@code REQUIRED} 传播级别的 {@code @Transactional},
 * 跨 bean 调用天然共享同一事务——不是同一个类内部自调用,不存在 Spring AOP 代理
 * 自调用失效的问题。
 *
 * <p>不需要给 semantic_feature/feature_relation 加任何 {@code FOR UPDATE} 行锁:
 * {@code RevisionService.submitOperations} 已经对 map_revision 行加锁并持有到事务
 * 提交,同一 revisionId 下并发的两个请求在第一步就被串行化。
 */
@Service
public class FeatureService {

    private final RevisionService revisionService;
    private final SemanticFeatureRepository featureRepository;
    private final FeatureRelationRepository relationRepository;
    private final ObjectMapper objectMapper;

    public FeatureService(
            RevisionService revisionService,
            SemanticFeatureRepository featureRepository,
            FeatureRelationRepository relationRepository,
            ObjectMapper objectMapper) {
        this.revisionService = revisionService;
        this.featureRepository = featureRepository;
        this.relationRepository = relationRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public SubmitOperationsResponse submitFeatureOperations(
            UUID revisionId,
            UUID lockToken,
            long expectedVersion,
            String actorSubject,
            List<EditOperationInput> operations) {
        SubmitOperationsResponse response =
                revisionService.submitOperations(revisionId, lockToken, expectedVersion, actorSubject, operations);

        // 按提交顺序依次处理:同一批里"先建两个对象、再建它们之间的关系"要能生效,
        // 不能重排、不能并发处理。任一操作抛异常都会让本方法的 @Transactional
        // 回滚整个事务(含上面 RevisionModule 已经"写入"的 edit_operation),
        // 不需要额外的两阶段"先校验全部再写入"设计。
        for (EditOperationInput op : operations) {
            applyOperation(revisionId, op);
        }

        return response;
    }

    private void applyOperation(UUID revisionId, EditOperationInput op) {
        switch (op.getType()) {
            case "CREATE_FEATURE" -> applyCreateFeature(
                    revisionId, op.getOperationId(), FeatureOperationPayloadParser.parseCreateFeature(op.getPayload()));
            case "UPDATE_FEATURE" -> applyUpdateFeature(
                    revisionId, FeatureOperationPayloadParser.parseUpdateFeature(op.getPayload()));
            case "DELETE_FEATURE" -> applyDeleteFeature(
                    revisionId, FeatureOperationPayloadParser.parseDeleteFeature(op.getPayload()));
            case "CREATE_RELATION" -> applyCreateRelation(
                    revisionId, op.getOperationId(), FeatureOperationPayloadParser.parseCreateRelation(op.getPayload()));
            case "DELETE_RELATION" -> applyDeleteRelation(
                    revisionId, FeatureOperationPayloadParser.parseDeleteRelation(op.getPayload()));
            default -> throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "未知的操作类型: " + op.getType());
        }
    }

    private void applyCreateFeature(UUID revisionId, UUID operationId, CreateFeature payload) {
        SemanticFeatureEntity existing = featureRepository.findById(payload.featureId()).orElse(null);
        if (existing != null) {
            if (operationId.equals(existing.getCreatedByOperationId())) {
                return; // 真重试:同一 operationId 再次提交,静默成功。
            }
            throw new ApiException(
                    ErrorCode.FEATURE_CONFLICT,
                    HttpStatus.CONFLICT,
                    "featureId 已被占用: " + payload.featureId());
        }

        FeatureStructuralValidator.validate(payload.featureType(), payload.geometry(), payload.properties());

        Instant now = Instant.now();
        SemanticFeatureEntity entity = new SemanticFeatureEntity();
        entity.setId(payload.featureId());
        entity.setRevisionId(revisionId);
        entity.setFeatureType(payload.featureType());
        entity.setGeometry(writeJson(payload.geometry()));
        entity.setProperties(writeJson(payload.properties()));
        entity.setCreatedByOperationId(operationId);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        featureRepository.save(entity);
    }

    private void applyUpdateFeature(UUID revisionId, UpdateFeature payload) {
        SemanticFeatureEntity entity = requireAliveFeature(revisionId, payload.featureId());
        FeatureStructuralValidator.validate(entity.getFeatureType(), payload.geometry(), payload.properties());

        entity.setGeometry(writeJson(payload.geometry()));
        entity.setProperties(writeJson(payload.properties()));
        entity.setUpdatedAt(Instant.now());
        featureRepository.save(entity);
    }

    private void applyDeleteFeature(UUID revisionId, DeleteFeature payload) {
        SemanticFeatureEntity entity = requireAliveFeature(revisionId, payload.featureId());
        Instant now = Instant.now();
        entity.setDeletedAt(now);
        entity.setUpdatedAt(now);
        featureRepository.save(entity);

        // 级联软删除引用该对象的存活关系,否则"关系完整性"不变量被打破
        // (查询存活关系会出现指向已删除对象的悬空引用)。
        relationRepository.findByFromFeatureIdOrToFeatureId(payload.featureId(), payload.featureId()).stream()
                .filter(r -> r.getDeletedAt() == null)
                .forEach(r -> {
                    r.setDeletedAt(now);
                    relationRepository.save(r);
                });
    }

    private void applyCreateRelation(UUID revisionId, UUID operationId, CreateRelation payload) {
        FeatureRelationEntity existing = relationRepository.findById(payload.relationId()).orElse(null);
        if (existing != null) {
            if (operationId.equals(existing.getCreatedByOperationId())) {
                return; // 真重试。
            }
            throw new ApiException(
                    ErrorCode.FEATURE_CONFLICT,
                    HttpStatus.CONFLICT,
                    "relationId 已被占用: " + payload.relationId());
        }

        requireAliveFeature(revisionId, payload.fromFeatureId());
        requireAliveFeature(revisionId, payload.toFeatureId());

        FeatureRelationEntity entity = new FeatureRelationEntity();
        entity.setId(payload.relationId());
        entity.setRevisionId(revisionId);
        entity.setRelationType(payload.relationType());
        entity.setFromFeatureId(payload.fromFeatureId());
        entity.setToFeatureId(payload.toFeatureId());
        entity.setCreatedByOperationId(operationId);
        entity.setCreatedAt(Instant.now());
        relationRepository.save(entity);
    }

    private void applyDeleteRelation(UUID revisionId, DeleteRelation payload) {
        FeatureRelationEntity entity = relationRepository
                .findById(payload.relationId())
                .filter(r -> revisionId.equals(r.getRevisionId()) && r.getDeletedAt() == null)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.FEATURE_VALIDATION_ERROR,
                        HttpStatus.BAD_REQUEST,
                        "relationId 不存在或已被删除: " + payload.relationId()));
        entity.setDeletedAt(Instant.now());
        relationRepository.save(entity);
    }

    /** 查找同一草稿下存活的对象,不存在/已删除/属于别的草稿都视为校验失败。 */
    private SemanticFeatureEntity requireAliveFeature(UUID revisionId, UUID featureId) {
        return featureRepository
                .findById(featureId)
                .filter(f -> revisionId.equals(f.getRevisionId()) && f.getDeletedAt() == null)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.FEATURE_VALIDATION_ERROR,
                        HttpStatus.BAD_REQUEST,
                        "featureId 不存在或已被删除: " + featureId));
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "序列化失败");
        }
    }

    public java.util.List<SemanticFeature> listFeatures(UUID revisionId) {
        revisionService.getRevisionOrThrow(revisionId); // 校验 revisionId 存在,否则抛 404
        return featureRepository.findByRevisionIdAndDeletedAtIsNull(revisionId).stream()
                .map(this::toApiModel)
                .toList();
    }

    private SemanticFeature toApiModel(SemanticFeatureEntity entity) {
        SemanticFeature model = new SemanticFeature();
        model.setId(entity.getId());
        model.setRevisionId(entity.getRevisionId());
        model.setFeatureType(entity.getFeatureType());
        model.setGeometry(readJson(entity.getGeometry()));
        model.setProperties(readJson(entity.getProperties()));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        model.setUpdatedAt(entity.getUpdatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String value) {
        try {
            return objectMapper.readValue(value, Map.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "反序列化失败");
        }
    }

    public java.util.List<com.hdmapstudio.studioapi.contracts.FeatureRelation> listRelations(UUID revisionId) {
        revisionService.getRevisionOrThrow(revisionId);
        return relationRepository.findByRevisionIdAndDeletedAtIsNull(revisionId).stream()
                .map(this::toApiModel)
                .toList();
    }

    private com.hdmapstudio.studioapi.contracts.FeatureRelation toApiModel(FeatureRelationEntity entity) {
        var model = new com.hdmapstudio.studioapi.contracts.FeatureRelation();
        model.setId(entity.getId());
        model.setRevisionId(entity.getRevisionId());
        model.setRelationType(entity.getRelationType());
        model.setFromFeatureId(entity.getFromFeatureId());
        model.setToFeatureId(entity.getToFeatureId());
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
}
