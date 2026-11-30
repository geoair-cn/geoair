package cn.geoair.map.dynamic.mvt.tools.geometry;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.linearref.LengthIndexedLine;

/**
 * 无状态的源几何派生算法，不引用 Spark，不修改输入。
 * 长度、面积和面内点均使用输入坐标系的二维平面坐标，调用方应在投影与裁剪前调用。
 */
public final class MvtGeometryTransform {
    private MvtGeometryTransform() {
    }

    /** 空几何返回 null；派生模式遇到无效或不支持的几何时明确失败。 */
    public static Geometry transform(Geometry source, MvtGeometryMode mode) {
        MvtGeometryMode effective = mode == null ? MvtGeometryMode.ORIGINAL : mode;
        if (source == null || source.isEmpty()) {
            return null;
        }
        Geometry geometry = source.copy();
        if (effective == MvtGeometryMode.ORIGINAL) {
            return geometry;
        }
        for (Coordinate coordinate : geometry.getCoordinates()) {
            if (!Double.isFinite(coordinate.x) || !Double.isFinite(coordinate.y)) {
                throw failure(effective, "源坐标不是有限数值");
            }
        }
        if (!geometry.isValid()) {
            throw failure(effective, "源几何无效");
        }
        try {
            Geometry result;
            if (effective == MvtGeometryMode.CENTROID) {
                result = geometry.getCentroid();
            } else if (effective == MvtGeometryMode.BOUNDARY) {
                // 沿用 JTS 边界语义：线为端点，多线为 mod-2 端点，点/多点为空。
                requireSupported(geometry, effective);
                result = geometry.getBoundary();
            } else {
                result = labelPoint(geometry);
            }
            if (result == null || result.isEmpty()) {
                return null;
            }
            result.setSRID(source.getSRID());
            return result;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            // 错误不包含要素内容、SQL 或连接信息。
            throw failure(effective, "几何计算失败（" + e.getClass().getSimpleName() + "）");
        }
    }

    private static Point labelPoint(Geometry geometry) {
        requireSupported(geometry, MvtGeometryMode.LABEL_POINT);
        if (geometry instanceof Polygon || geometry instanceof MultiPolygon) {
            Point point = geometry.getInteriorPoint();
            if (point == null || point.isEmpty() || !geometry.contains(point)) {
                throw failure(MvtGeometryMode.LABEL_POINT, "无法生成严格位于有效面内部的代表点");
            }
            return point;
        }
        if (geometry instanceof Point) {
            return (Point) geometry;
        }
        if (geometry instanceof LineString) {
            return midpoint((LineString) geometry);
        }
        if (geometry instanceof MultiLineString) {
            LineString longest = null;
            for (int i = 0; i < geometry.getNumGeometries(); i++) {
                LineString line = (LineString) geometry.getGeometryN(i);
                // 严格大于：等长时保留输入顺序中最先出现的非空分段。
                if (!line.isEmpty() && (longest == null || line.getLength() > longest.getLength())) {
                    longest = line;
                }
            }
            return longest == null ? null : midpoint(longest);
        }
        Point first = null;
        for (int i = 0; i < geometry.getNumGeometries(); i++) {
            Point point = (Point) geometry.getGeometryN(i);
            if (!point.isEmpty() && (first == null
                    || point.getCoordinate().compareTo(first.getCoordinate()) < 0)) {
                first = point;
            }
        }
        // MultiPoint 选择 x、y 字典序最小的非空点，不依赖名称或瓦片。
        return first == null ? null : (Point) first.copy();
    }

    private static Point midpoint(LineString line) {
        Coordinate coordinate = new LengthIndexedLine(line).extractPoint(line.getLength() / 2.0D);
        return line.getFactory().createPoint(coordinate);
    }

    private static void requireSupported(Geometry geometry, MvtGeometryMode mode) {
        if (!(geometry instanceof Polygon || geometry instanceof MultiPolygon
                || geometry instanceof LineString || geometry instanceof MultiLineString
                || geometry instanceof Point || geometry instanceof MultiPoint)) {
            throw failure(mode, "不支持几何类型 " + geometry.getGeometryType());
        }
    }

    private static IllegalArgumentException failure(MvtGeometryMode mode, String reason) {
        return new MvtGeometryException(mode, reason);
    }
}
