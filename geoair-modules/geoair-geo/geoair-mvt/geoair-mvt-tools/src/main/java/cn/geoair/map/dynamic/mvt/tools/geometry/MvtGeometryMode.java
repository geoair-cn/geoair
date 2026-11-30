package cn.geoair.map.dynamic.mvt.tools.geometry;

/** 通用几何输出方式。协议使用名称，禁止使用 ordinal 持久化。 */
public enum MvtGeometryMode {
    ORIGINAL,
    CENTROID,
    BOUNDARY,
    LABEL_POINT;

    /** 缺省和空串沿用原始几何，未知名称明确拒绝。 */
    public static MvtGeometryMode parse(String value) {
        if (value == null || value.trim().isEmpty()) {
            return ORIGINAL;
        }
        try {
            return valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知几何输出模式，可用值为 ORIGINAL、CENTROID、BOUNDARY、LABEL_POINT");
        }
    }
}
