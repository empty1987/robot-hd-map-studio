package com.hdmapstudio.studioapi.feature;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.common.ApiException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeatureStructuralValidatorTest {

    private static Map<String, Object> lineString(Object... points) {
        return Map.of("type", "LineString", "coordinates", List.of(points));
    }

    private static Map<String, Object> polygon(List<?> ring) {
        return Map.of("type", "Polygon", "coordinates", List.of(ring));
    }

    private static Map<String, Object> point(double x, double y, double z) {
        return Map.of("type", "Point", "coordinates", List.of(x, y, z));
    }

    @Test
    void channelWithValidLineStringAndAllRequiredPropertiesPasses() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(10, 0, 0));
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatCode(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void channelMissingWidthMetersFailsWithMissingPropertiesDetail() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(10, 0, 0));
        Map<String, Object> properties = Map.of("direction", "BIDIRECTIONAL", "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException apiException = (ApiException) e;
                    @SuppressWarnings("unchecked")
                    List<String> missing =
                            (List<String>) apiException.getDetails().get("missingProperties");
                    org.assertj.core.api.Assertions.assertThat(missing).contains("widthMeters");
                });
    }

    @Test
    void channelWithPointGeometryInsteadOfLineStringFails() {
        Map<String, Object> geometry = point(0, 0, 0);
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("LineString");
    }

    @Test
    void channelWithSinglePointLineStringFails() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0));
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("2");
    }

    @Test
    void zoneWithClosedPolygonAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = polygon(
                List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(10, 10, 0), List.of(0, 0, 0)));
        Map<String, Object> properties = Map.of("zoneType", "NO_ENTRY", "enabled", true);

        assertThatCode(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void zoneWithUnclosedPolygonFails() {
        Map<String, Object> geometry = polygon(
                List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(10, 10, 0), List.of(1, 1, 0)));
        Map<String, Object> properties = Map.of("zoneType", "NO_ENTRY", "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("闭合");
    }

    @Test
    void zoneWithFewerThanFourRingPointsFails() {
        Map<String, Object> geometry =
                polygon(List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(0, 0, 0)));
        Map<String, Object> properties = Map.of("zoneType", "NO_ENTRY", "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void zoneMissingZoneTypeFails() {
        Map<String, Object> geometry = polygon(
                List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(10, 10, 0), List.of(0, 0, 0)));
        Map<String, Object> properties = Map.of("enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void waypointWithValidPointAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = point(1, 2, 0.5);
        Map<String, Object> properties = Map.of("taskType", "PATROL_POINT", "label", "gate-1", "headingDeg", 90);

        assertThatCode(() -> FeatureStructuralValidator.validate("WAYPOINT", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void waypointWithLineStringGeometryInsteadOfPointFails() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(1, 0, 0));
        Map<String, Object> properties = Map.of("taskType", "PATROL_POINT", "label", "gate-1", "headingDeg", 90);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("WAYPOINT", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Point");
    }

    @Test
    void dockWithValidPointAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = point(1, 2, 0.5);
        Map<String, Object> properties =
                Map.of("dockType", "CHARGING", "headingDeg", 180, "clearanceMeters", 1.5);

        assertThatCode(() -> FeatureStructuralValidator.validate("DOCK", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void dockMissingClearanceMetersFails() {
        Map<String, Object> geometry = point(1, 2, 0.5);
        Map<String, Object> properties = Map.of("dockType", "CHARGING", "headingDeg", 180);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("DOCK", geometry, properties))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException apiException = (ApiException) e;
                    @SuppressWarnings("unchecked")
                    List<String> missing =
                            (List<String>) apiException.getDetails().get("missingProperties");
                    org.assertj.core.api.Assertions.assertThat(missing).contains("clearanceMeters");
                });
    }

    @Test
    void facilityWithValidLineStringAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(2, 0, 0));
        Map<String, Object> properties = Map.of("facilityType", "STOP_LINE", "riskLevel", "LOW");

        assertThatCode(() -> FeatureStructuralValidator.validate("FACILITY", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void facilityMissingRiskLevelFails() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(2, 0, 0));
        Map<String, Object> properties = Map.of("facilityType", "STOP_LINE");

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("FACILITY", geometry, properties))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException apiException = (ApiException) e;
                    @SuppressWarnings("unchecked")
                    List<String> missing =
                            (List<String>) apiException.getDetails().get("missingProperties");
                    org.assertj.core.api.Assertions.assertThat(missing).contains("riskLevel");
                });
    }

    @Test
    void unknownFeatureTypeFails() {
        Map<String, Object> geometry = point(0, 0, 0);
        assertThatThrownBy(() -> FeatureStructuralValidator.validate("SPACESHIP", geometry, Map.of()))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void pointWithNestedArrayCoordinatesInsteadOfNumbersFails() {
        Map<String, Object> geometry =
                Map.of("type", "Point", "coordinates", List.of(List.of(1, 2), List.of(3, 4), List.of(5, 6)));
        Map<String, Object> properties = Map.of("taskType", "PATROL_POINT", "label", "gate-1", "headingDeg", 90);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("WAYPOINT", geometry, properties))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((ApiException) e).getCode())
                        .isEqualTo(com.hdmapstudio.studioapi.contracts.ErrorCode.FEATURE_VALIDATION_ERROR));
    }

    @Test
    void lineStringWithBareNumberCoordinatesInsteadOfPointArrayFails() {
        Map<String, Object> geometry = Map.of("type", "LineString", "coordinates", List.of(1, 2));
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((ApiException) e).getCode())
                        .isEqualTo(com.hdmapstudio.studioapi.contracts.ErrorCode.FEATURE_VALIDATION_ERROR));
    }
}
