import cn.geoair.map.dynamic.mvt.dto.TileRequestParams;
import cn.geoair.map.dynamic.mvt.exec.ITileExecutor;
import cn.geoair.map.dynamic.mvt.exec.TileExecutorFactory;
import cn.geoair.map.dynamic.mvt.exec.dto.TileRequest;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;

import java.util.Arrays;

/** 实时三种模式的接入示例；数据源应事先由调用方登记。 */
public final class RealMvtGeometryExample {
    private RealMvtGeometryExample() {
    }

    public static TileRequestParams parameters(String dsId, String schema, String tableOrSql,
            String srid, MvtGeometryMode mode) {
        TileRequestParams params = new TileRequestParams();
        params.setDsId(dsId);
        params.setSchemaName(schema);
        params.setTbNameOrSql(tableOrSql);
        params.setSrid(srid);
        params.setGeomFieldName("geom");
        params.setIdFieldName("id");
        params.setKeepFieldList(Arrays.asList("id", "名称"));
        params.setGeometryMode(mode);
        params.setMinZoom(0);
        params.setGeoIs(false);
        return params;
    }

    public static TileRequest original(String dsId, String schema, String table,
            String srid, int z, int x, int y) {
        return tile(parameters(dsId, schema, table, srid, MvtGeometryMode.ORIGINAL), z, x, y);
    }

    public static TileRequest boundary(String dsId, String schema, String table,
            String srid, int z, int x, int y) {
        return tile(parameters(dsId, schema, table, srid, MvtGeometryMode.BOUNDARY), z, x, y);
    }

    public static TileRequest labelPoint(String dsId, String schema, String table,
            String srid, int z, int x, int y) {
        return tile(parameters(dsId, schema, table, srid, MvtGeometryMode.LABEL_POINT), z, x, y);
    }

    /** 表与 SQL 使用同一入口；SQL 必须返回完整原始几何及所选属性。 */
    public static TileRequest tile(TileRequestParams params, int z, int x, int y) {
        ITileExecutor executor = TileExecutorFactory.getInstance(params, "features");
        TileRequest result = executor.getTileData(z, x, y);
        if (!result.isSuccessIs()) {
            throw new IllegalStateException("实时瓦片生成失败，请检查结果中的错误信息");
        }
        return result;
    }
}
