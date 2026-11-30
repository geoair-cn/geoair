package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryTransform;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtLabelPointOwnership;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.TileSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerGeometryMode;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.utils.VectorTileCommonUtils;
import cn.geoair.map.dynamic.tools.GirGeoTools;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.util.GeometryFixer;

import java.util.Map;

/** V3 的完整源要素处理入口，几何派生必须早于投影、瓦片分配与密度优化。 */
public final class V3GeometryPreparation {
    /** 内部阶段标记，始终从 MVT 属性中排除；输入不能使用这个保留字段。 */
    public static final String GEOMETRY_MODE_KEY = "__gtc_mvt_geometry_mode";

    private V3GeometryPreparation() {
    }

    /** 返回独立的行和几何；空要素返回 null，派生计算失败明确终止任务。 */
    public static GirAdvOneRow prepare(GirAdvOneRow source, TileSliceParameter parameter,
            MvtLayerGeometryMode geometryMode) {
        if (source == null) {
            return null;
        }
        MvtLayerGeometryMode mode = effectiveMode(geometryMode);
        if ((mode == MvtLayerGeometryMode.LABEL_POINT || mode == MvtLayerGeometryMode.BOUNDARY)
                && source.containsKey(GEOMETRY_MODE_KEY)) {
            throw new IllegalArgumentException("源要素包含 V3 保留字段 " + GEOMETRY_MODE_KEY);
        }
        GirAdvOneRow copy = GirAdvOneRow.ofByMap(source);
        for (Map.Entry<String, Object> entry : copy.entrySet()) {
            if (entry.getValue() instanceof Geometry) {
                entry.setValue(((Geometry) entry.getValue()).copy());
            }
        }
        Geometry geometry = copy.getGeometry(parameter.getGeomFieldName());
        if (geometry == null || geometry.isEmpty()) {
            return null;
        }
        if (mode != MvtLayerGeometryMode.LABEL_POINT && mode != MvtLayerGeometryMode.BOUNDARY) {
            // ORIGINAL 与旧 CENTROID 继续使用既有修复和投影流程；CENTROID 仍在编码时求质心。
            return VectorTileCommonUtils.transformSingleFeature(copy, parameter);
        }
        if (mode == MvtLayerGeometryMode.BOUNDARY && !geometry.isValid()) {
            // 旧 V3 在求边界前会修复几何；在独立副本上保留这一行为。
            geometry = new GeometryFixer(geometry).getResult();
        }
        Geometry derived = MvtGeometryTransform.transform(geometry,
                MvtGeometryMode.valueOf(mode.name()));
        if (derived == null || derived.isEmpty()) {
            return null;
        }
        Geometry projected = GirGeoTools.defaultInstance().getSridOpt().convert(
                derived, parameter.getSourceDataSrid(), parameter.getOutGridSrid());
        if (projected == null || projected.isEmpty()) {
            throw new IllegalArgumentException("几何输出模式 " + mode + " 失败：目标坐标转换为空");
        }
        copy.put(parameter.getGeomFieldName(), projected);
        copy.put(GEOMETRY_MODE_KEY, mode);
        return copy;
    }

    static MvtLayerGeometryMode effectiveMode(MvtLayerGeometryMode mode) {
        return mode == null ? MvtLayerGeometryMode.ORIGINAL : mode;
    }

    /** 左闭右开、上闭下开；注记点不为缓冲区另行复制到相邻瓦片。 */
    public static boolean ownsLabelPoint(Geometry point, Envelope tile) {
        return MvtLabelPointOwnership.owns(point, tile);
    }

    /** 世界最外右/下边归末列/末行，不进行经度环绕。 */
    public static boolean ownsLabelPoint(Geometry point, Envelope tile, int gridSrid) {
        return MvtLabelPointOwnership.owns(point, tile, gridSrid);
    }
}
