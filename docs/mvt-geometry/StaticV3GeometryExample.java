import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MultiLayerTileSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerGeometryMode;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3GeoJsonInputConfig;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3LayerInputConfig;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3TileOutputConfig;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3.SparkVectorTileGeneratorV3;
import org.apache.spark.sql.SparkSession;

import java.util.Arrays;

/** 静态 V3 三种模式的独立任务示例，不负责业务服务登记。 */
public final class StaticV3GeometryExample {
    private StaticV3GeometryExample() {
    }

    public static MultiLayerTileSliceParameter task(String sourceGeoJsonUri,
            String outputDirectory, MvtLayerGeometryMode mode) {
        MvtLayerSliceParameter layer = new MvtLayerSliceParameter()
                .setLayerName("features")
                .setGeomFieldName("geometry")
                .setIdFieldName("id")
                .setSourceDataSrid(4326)
                .setGeometryMode(mode)
                .setIncludeFields(Arrays.asList("id", "名称"))
                .setInputConfig(V3LayerInputConfig.geoJson(V3GeoJsonInputConfig.of(sourceGeoJsonUri)));
        return new MultiLayerTileSliceParameter()
                .setTileSetName("features")
                .setOutGridSrid(3857)
                .setMinZoom(2)
                .setMaxZoom(15)
                .setOutputConfig(V3TileOutputConfig.localDirectory(outputDirectory))
                .setLayers(Arrays.asList(layer));
    }

    public static void original(SparkSession spark, String source, String output) throws Exception {
        new SparkVectorTileGeneratorV3(spark).doGenerate(task(source, output, MvtLayerGeometryMode.ORIGINAL));
    }

    public static void boundary(SparkSession spark, String source, String output) throws Exception {
        new SparkVectorTileGeneratorV3(spark).doGenerate(task(source, output, MvtLayerGeometryMode.BOUNDARY));
    }

    public static void labelPoint(SparkSession spark, String source, String output) throws Exception {
        new SparkVectorTileGeneratorV3(spark).doGenerate(task(source, output, MvtLayerGeometryMode.LABEL_POINT));
    }
}
