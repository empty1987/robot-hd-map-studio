package com.hdmapstudio.studioapi.feature;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 语义对象结构性校验(M1-2)。
 *
 * <p>只校验"这个对象的形状是否合法"(必填属性齐全、几何类型/点数符合蓝图 4.2 的
 * 最低结构要求),不校验"这个对象的质量是否达标"(自交、断连、方向兼容、地面
 * 置信度、最小长度等)——后者是 M2 {@code ValidationModule} 的职责,需要跨对象
 * 空间计算能力,本类完全不涉及。
 *
 * <p>Polygon 只校验外环(`coordinates[0]`):首尾坐标相同、点数 ≥ 4。不校验内环
 * (洞),蓝图 4.2 的区域对象不需要洞,YAGNI。
 */
final class FeatureStructuralValidator {

    private static final Map<String, List<String>> REQUIRED_PROPERTIES =
            Map.of(
                    "CHANNEL", List.of("direction", "widthMeters", "speedLimitKph", "enabled"),
                    "ZONE", List.of("zoneType", "enabled"),
                    "WAYPOINT", List.of("taskType", "label", "headingDeg"),
                    "DOCK", List.of("dockType", "headingDeg", "clearanceMeters"),
                    "FACILITY", List.of("facilityType", "riskLevel"));

    private static final Map<String, String> EXPECTED_GEOMETRY_TYPE =
            Map.of(
                    "CHANNEL", "LineString",
                    "ZONE", "Polygon",
                    "WAYPOINT", "Point",
                    "DOCK", "Point",
                    "FACILITY", "LineString");

    private FeatureStructuralValidator() {}

    static void validate(String featureType, Map<String, Object> geometry, Map<String, Object> properties) {
        List<String> requiredProps = REQUIRED_PROPERTIES.get(featureType);
        if (requiredProps == null) {
            throw validationError("未知的 featureType: " + featureType);
        }
        validateProperties(requiredProps, properties);
        validateGeometry(featureType, geometry);
    }

    private static void validateProperties(List<String> required, Map<String, Object> properties) {
        List<String> missing = required.stream().filter(key -> !properties.containsKey(key)).toList();
        if (!missing.isEmpty()) {
            throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "缺少必填属性: " + String.join(",", missing),
                    Map.of("missingProperties", missing));
        }
    }

    private static void validateGeometry(String featureType, Map<String, Object> geometry) {
        String expectedType = EXPECTED_GEOMETRY_TYPE.get(featureType);
        Object actualType = geometry.get("type");
        if (!expectedType.equals(actualType)) {
            throw validationError(
                    featureType + " 要求几何类型 " + expectedType + ",实际是 " + actualType);
        }

        Object rawCoordinates = geometry.get("coordinates");
        if (!(rawCoordinates instanceof List<?> coordinates)) {
            throw validationError("geometry.coordinates 缺失或格式不对");
        }

        switch (expectedType) {
            case "Point" -> validatePoint(coordinates);
            case "LineString" -> validateLineString(coordinates);
            case "Polygon" -> validatePolygon(coordinates);
            default -> throw validationError("不支持的几何类型: " + expectedType);
        }
    }

    /** Point.coordinates 直接是 [x,y,z],不是坐标数组的数组。 */
    private static void validatePoint(List<?> coordinates) {
        if (coordinates.size() != 3) {
            throw validationError("Point 坐标必须是 [x,y,z] 三元组,实际长度 " + coordinates.size());
        }
        for (Object component : coordinates) {
            if (!(component instanceof Number)) {
                throw validationError("Point 坐标分量必须是数字,实际类型 " + describeType(component));
            }
        }
    }

    /** LineString.coordinates = [[x,y,z], [x,y,z], ...],至少 2 个点,每个点都是合法的三元组坐标。 */
    private static void validateLineString(List<?> coordinates) {
        if (coordinates.size() < 2) {
            throw validationError("LineString 坐标点数至少为 2,实际 " + coordinates.size());
        }
        for (Object point : coordinates) {
            validateCoordinatePoint(point);
        }
    }

    /**
     * Polygon.coordinates = [外环, 内环1, 内环2, ...],每个环是 [[x,y,z],...]。
     * 只校验外环(coordinates.get(0)):点数 ≥ 4、每个点都是合法的三元组坐标、首尾坐标相同(闭合)。
     */
    private static void validatePolygon(List<?> coordinates) {
        if (coordinates.isEmpty() || !(coordinates.get(0) instanceof List<?> exteriorRing)) {
            throw validationError("Polygon 缺少外环坐标");
        }
        if (exteriorRing.size() < 4) {
            throw validationError("Polygon 外环坐标点数至少为 4,实际 " + exteriorRing.size());
        }
        for (Object point : exteriorRing) {
            validateCoordinatePoint(point);
        }
        Object first = exteriorRing.get(0);
        Object last = exteriorRing.get(exteriorRing.size() - 1);
        if (!first.equals(last)) {
            throw validationError("Polygon 外环必须闭合(首尾坐标相同)");
        }
    }

    /** 校验单个坐标点本身是不是坐标数组(而不是裸数字或其它类型),再复用 {@link #validatePoint} 校验其形状。 */
    private static void validateCoordinatePoint(Object point) {
        if (!(point instanceof List<?> pointCoordinates)) {
            throw validationError("坐标点必须是 [x,y,z] 三元组数组,实际类型 " + describeType(point));
        }
        validatePoint(pointCoordinates);
    }

    private static String describeType(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static ApiException validationError(String message) {
        return new ApiException(ErrorCode.FEATURE_VALIDATION_ERROR, HttpStatus.BAD_REQUEST, message);
    }
}
