package com.hdmapstudio.studioapi.feature;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.common.ApiException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FeatureOperationPayloadParserTest {

    @Test
    void parseCreateFeatureExtractsAllFields() {
        UUID featureId = UUID.randomUUID();
        Map<String, Object> geometry = Map.of("type", "Point", "coordinates", java.util.List.of(1, 2, 3));
        Map<String, Object> properties = Map.of("taskType", "PATROL_POINT");
        Map<String, Object> payload = Map.of(
                "featureId", featureId.toString(),
                "featureType", "WAYPOINT",
                "geometry", geometry,
                "properties", properties);

        var parsed = FeatureOperationPayloadParser.parseCreateFeature(payload);

        assertThat(parsed.featureId()).isEqualTo(featureId);
        assertThat(parsed.featureType()).isEqualTo("WAYPOINT");
        assertThat(parsed.geometry()).isEqualTo(geometry);
        assertThat(parsed.properties()).isEqualTo(properties);
    }

    @Test
    void parseCreateFeatureRejectsMissingFeatureId() {
        Map<String, Object> payload = Map.of(
                "featureType", "WAYPOINT",
                "geometry", Map.of("type", "Point"),
                "properties", Map.of());

        assertThatThrownBy(() -> FeatureOperationPayloadParser.parseCreateFeature(payload))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("featureId");
    }

    @Test
    void parseCreateFeatureRejectsMalformedFeatureId() {
        Map<String, Object> payload = Map.of(
                "featureId", "not-a-uuid",
                "featureType", "WAYPOINT",
                "geometry", Map.of("type", "Point"),
                "properties", Map.of());

        assertThatThrownBy(() -> FeatureOperationPayloadParser.parseCreateFeature(payload))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("featureId");
    }

    @Test
    void parseUpdateFeatureExtractsFeatureIdGeometryProperties() {
        UUID featureId = UUID.randomUUID();
        Map<String, Object> geometry = Map.of("type", "Point", "coordinates", java.util.List.of(1, 2, 3));
        Map<String, Object> properties = Map.of("label", "gate-1");
        Map<String, Object> payload = Map.of(
                "featureId", featureId.toString(), "geometry", geometry, "properties", properties);

        var parsed = FeatureOperationPayloadParser.parseUpdateFeature(payload);

        assertThat(parsed.featureId()).isEqualTo(featureId);
        assertThat(parsed.geometry()).isEqualTo(geometry);
        assertThat(parsed.properties()).isEqualTo(properties);
    }

    @Test
    void parseDeleteFeatureExtractsFeatureId() {
        UUID featureId = UUID.randomUUID();
        var parsed = FeatureOperationPayloadParser.parseDeleteFeature(
                Map.of("featureId", featureId.toString()));

        assertThat(parsed.featureId()).isEqualTo(featureId);
    }

    @Test
    void parseCreateRelationExtractsAllFieldsAndValidatesRelationType() {
        UUID relationId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        Map<String, Object> payload = Map.of(
                "relationId", relationId.toString(),
                "relationType", "CONNECTS",
                "fromFeatureId", from.toString(),
                "toFeatureId", to.toString());

        var parsed = FeatureOperationPayloadParser.parseCreateRelation(payload);

        assertThat(parsed.relationId()).isEqualTo(relationId);
        assertThat(parsed.relationType()).isEqualTo("CONNECTS");
        assertThat(parsed.fromFeatureId()).isEqualTo(from);
        assertThat(parsed.toFeatureId()).isEqualTo(to);
    }

    @Test
    void parseCreateRelationRejectsUnknownRelationType() {
        Map<String, Object> payload = Map.of(
                "relationId", UUID.randomUUID().toString(),
                "relationType", "TELEPORTS_TO",
                "fromFeatureId", UUID.randomUUID().toString(),
                "toFeatureId", UUID.randomUUID().toString());

        assertThatThrownBy(() -> FeatureOperationPayloadParser.parseCreateRelation(payload))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("relationType");
    }

    @Test
    void parseDeleteRelationExtractsRelationId() {
        UUID relationId = UUID.randomUUID();
        var parsed = FeatureOperationPayloadParser.parseDeleteRelation(
                Map.of("relationId", relationId.toString()));

        assertThat(parsed.relationId()).isEqualTo(relationId);
    }
}
