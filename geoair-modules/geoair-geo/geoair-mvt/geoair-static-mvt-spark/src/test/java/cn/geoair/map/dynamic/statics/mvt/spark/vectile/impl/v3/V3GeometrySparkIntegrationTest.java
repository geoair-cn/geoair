package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MultiLayerTileSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerGeometryMode;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3GeoJsonInputConfig;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3GeoJsonMode;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3LayerInputConfig;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.V3TileOutputConfig;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.utils.TileUtils;
import no.ecc.vectortile.VectorTileDecoder;
import org.apache.spark.sql.SparkSession;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 本机 Spark 真实读取、序列化、分配、聚合、写出及 PBF 解码，不使用数据库。 */
public class V3GeometrySparkIntegrationTest {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private SparkSession spark;

    @Before
    public void setUp() {
        spark = SparkSession.builder().appName("v3-geometry-output-test").master("local[2]")
                .config("spark.ui.enabled", "false").config("spark.driver.host", "127.0.0.1")
                .config("spark.sql.shuffle.partitions", "2").getOrCreate();
        spark.sparkContext().setLogLevel("WARN");
    }

    @After
    public void tearDown() {
        if (spark != null) {
            spark.stop();
            SparkSession.clearActiveSession();
            SparkSession.clearDefaultSession();
        }
    }

    @Test
    public void fullSparkPipelineKeepsCrossTileAnchorAndReportsActualGeometryTypes() throws Exception {
        Path source = writeGeoJson("cross.geojson", "{\"type\":\"Polygon\",\"coordinates\":[["
                + "[-1000000,-1000000],[1000000,-1000000],[1000000,1000000],"
                + "[-1000000,1000000],[-1000000,-1000000]]]}");
        Path output = temporaryFolder.newFolder("cross-tiles").toPath();
        List<MvtLayerSliceParameter> layers = new ArrayList<>();
        for (MvtLayerGeometryMode mode : Arrays.asList(MvtLayerGeometryMode.ORIGINAL,
                MvtLayerGeometryMode.BOUNDARY, MvtLayerGeometryMode.LABEL_POINT)) {
            layers.add(layer(source, mode, 3857).setSimplificationLevel(0)
                    .setCoalesceDistance(4096).setCoalesceDensestAsNeeded(true));
        }
        MultiLayerTileSliceParameter task = task(output, 3857).setMinZoom(2).setMaxZoom(4)
                .setBuffer(256).setLayers(layers);
        SparkVectorTileGeneratorV3 generator = new SparkVectorTileGeneratorV3(spark);
        generator.doGenerate(task);

        Map<Integer, Integer> labelCountByZoom = new HashMap<>();
        long points = 0;
        long lines = 0;
        long polygons = 0;
        List<Path> tiles;
        try (Stream<Path> walk = Files.walk(output)) {
            tiles = walk.filter(path -> path.toString().endsWith(".pbf")).collect(Collectors.toList());
        }
        Assert.assertFalse(tiles.isEmpty());
        for (Path file : tiles) {
            Path relative = output.relativize(file);
            int z = Integer.parseInt(relative.getName(0).toString());
            int x = Integer.parseInt(relative.getName(1).toString());
            int y = Integer.parseInt(relative.getName(2).toString().replace(".pbf", ""));
            VectorTileDecoder decoder = new VectorTileDecoder();
            decoder.setAutoScale(false);
            for (VectorTileDecoder.Feature feature : decoder.decode(Files.readAllBytes(file))) {
                Assert.assertEquals("跨瓦片业务ID", feature.getAttributes().get("id"));
                Assert.assertEquals("同名区域", feature.getAttributes().get("名称"));
                Assert.assertFalse(feature.getAttributes().containsKey(V3GeometryPreparation.GEOMETRY_MODE_KEY));
                int dimension = feature.getGeometry().getDimension();
                if ("LABEL_POINT".equals(feature.getLayerName())) {
                    points++;
                    labelCountByZoom.put(z, labelCountByZoom.getOrDefault(z, 0) + 1);
                    Assert.assertEquals(1 << (z - 1), x);
                    Assert.assertEquals(1 << (z - 1), y);
                    Assert.assertEquals(0, dimension);
                    Envelope envelope = TileUtils.getTileEnvelope(z, x, y, 3857);
                    Coordinate point = feature.getGeometry().getCoordinate();
                    Assert.assertEquals(0, envelope.getMinX() + point.x / 4096 * envelope.getWidth(),
                            envelope.getWidth() / 4096);
                    Assert.assertEquals(0, envelope.getMaxY() - point.y / 4096 * envelope.getHeight(),
                            envelope.getHeight() / 4096);
                } else if ("BOUNDARY".equals(feature.getLayerName())) {
                    lines++;
                    Assert.assertEquals(1, dimension);
                    assertNoFalseTileEdge(feature.getGeometry());
                } else {
                    polygons++;
                    Assert.assertEquals(2, dimension);
                }
            }
        }
        Assert.assertEquals(Integer.valueOf(1), labelCountByZoom.get(2));
        Assert.assertEquals(Integer.valueOf(1), labelCountByZoom.get(3));
        Assert.assertEquals(Integer.valueOf(1), labelCountByZoom.get(4));
        V3TileWriteStats stats = generator.getLastStats();
        Assert.assertEquals(3, stats.getFeaturesRead());
        Assert.assertEquals(tiles.size(), stats.getTilesWritten());
        Assert.assertEquals(points, stats.getPointFeaturesWritten());
        Assert.assertEquals(lines, stats.getLineFeaturesWritten());
        Assert.assertEquals(polygons, stats.getPolygonFeaturesWritten());
        Assert.assertEquals(0, stats.getGeometryFailures());
        Assert.assertEquals(0, stats.getEmptyGeometryFeatures());
        Assert.assertEquals(3, points);
        Assert.assertTrue(lines > 0 && polygons > 0);
    }

    @Test
    public void fullSpark4490PipelineAssignsKnownLongitudeLatitudeToCorrectTile() throws Exception {
        Path source = writeGeoJson("geographic.geojson", "{\"type\":\"Point\",\"coordinates\":[114,30]}");
        Path output = temporaryFolder.newFolder("geographic-tiles").toPath();
        MultiLayerTileSliceParameter task = task(output, 4490).setMinZoom(4).setMaxZoom(4)
                .setLayers(Arrays.asList(layer(source, MvtLayerGeometryMode.LABEL_POINT, 4490)));
        SparkVectorTileGeneratorV3 generator = new SparkVectorTileGeneratorV3(spark);
        generator.doGenerate(task);
        Path tile = output.resolve("4/13/2.pbf");
        Assert.assertTrue("现有经纬度矩阵 z4 的已知位置应分配到 x13/y2", Files.isRegularFile(tile));
        VectorTileDecoder decoder = new VectorTileDecoder();
        decoder.setAutoScale(false);
        List<VectorTileDecoder.Feature> features = decoder.decode(Files.readAllBytes(tile)).asList();
        Assert.assertEquals(1, features.size());
        Envelope envelope = TileUtils.getTileEnvelope(4, 13, 2, 4490);
        Coordinate screen = features.get(0).getGeometry().getCoordinate();
        Assert.assertEquals(114, envelope.getMinX() + screen.x / 4096 * envelope.getWidth(), envelope.getWidth() / 4096);
        Assert.assertEquals(30, envelope.getMaxY() - screen.y / 4096 * envelope.getHeight(), envelope.getHeight() / 4096);
        Assert.assertEquals(1, generator.getLastStats().getPointFeaturesWritten());
        Assert.assertEquals(0, generator.getLastStats().getLineFeaturesWritten());
        Assert.assertEquals(0, generator.getLastStats().getPolygonFeaturesWritten());
        Assert.assertEquals(1, generator.getLastStats().getTilesWritten());
    }

    @Test
    public void invalidLabelGeometryFailsSparkTaskAndRetainsFailureStatistics() throws Exception {
        Path source = writeGeoJson("invalid-bowtie.geojson", "{\"type\":\"Polygon\",\"coordinates\":[["
                + "[0,0],[10,10],[0,10],[10,0],[0,0]]]}");
        Path output = temporaryFolder.getRoot().toPath().resolve("failed-tiles");
        MultiLayerTileSliceParameter task = task(output, 3857).setMinZoom(2).setMaxZoom(2)
                .setLayers(Arrays.asList(layer(source, MvtLayerGeometryMode.LABEL_POINT, 3857)));
        SparkVectorTileGeneratorV3 generator = new SparkVectorTileGeneratorV3(spark);
        try {
            generator.doGenerate(task);
            Assert.fail("无效面生成注记点必须终止真实Spark任务，不能伪装为空瓦片成功");
        } catch (Exception expected) {
            Assert.assertNotNull(expected.getMessage());
        }
        Assert.assertNotNull("失败任务也必须暴露最终可获得的统计快照", generator.getLastStats());
        Assert.assertTrue("失败任务几何失败次数必须至少包含已知失败记录",
                generator.getLastStats().getGeometryFailures() >= 1);
        Assert.assertEquals(0, generator.getLastStats().getTilesWritten());
        if (Files.exists(output)) {
            try (Stream<Path> walk = Files.walk(output)) {
                Assert.assertEquals("失败任务不得写出伪PBF", 0,
                        walk.filter(path -> path.toString().endsWith(".pbf")).count());
            }
        }
    }

    private Path writeGeoJson(String name, String geometry) throws Exception {
        Path source = temporaryFolder.newFile(name).toPath();
        Files.write(source, ("{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\","
                + "\"id\":\"跨瓦片业务ID\",\"properties\":{\"名称\":\"同名区域\"},\"geometry\":"
                + geometry + "}]}").getBytes(StandardCharsets.UTF_8));
        return source;
    }

    private static MvtLayerSliceParameter layer(Path source, MvtLayerGeometryMode mode, int sourceSrid) {
        return new MvtLayerSliceParameter().setLayerName(mode.name()).setIdFieldName("id")
                .setSourceDataSrid(sourceSrid).setGeometryMode(mode)
                .setInputConfig(V3LayerInputConfig.geoJson(V3GeoJsonInputConfig.of(source.toUri().toString())
                        .setMode(V3GeoJsonMode.FEATURE_COLLECTION).setMinPartitionNum(1)));
    }

    private static MultiLayerTileSliceParameter task(Path output, int grid) {
        return new MultiLayerTileSliceParameter().setTileSetName("geometry-spark-integration")
                .setOutGridSrid(grid).setReducePartitionNum(2).setTileSizeLimitEnabled(false).setGzipPbf(false)
                .setOutputConfig(V3TileOutputConfig.localDirectory(output.toString()).setWriteMetadata(false));
    }

    private static void assertNoFalseTileEdge(Geometry geometry) {
        for (int i = 0; i < geometry.getNumGeometries(); i++) {
            Coordinate[] coordinates = geometry.getGeometryN(i).getCoordinates();
            for (int j = 1; j < coordinates.length; j++) {
                Coordinate a = coordinates[j - 1];
                Coordinate b = coordinates[j];
                Assert.assertFalse("真实边界不得包含瓦片裁剪产生的竖线", a.x == b.x && (a.x == 0 || a.x == 4096));
                Assert.assertFalse("真实边界不得包含瓦片裁剪产生的横线", a.y == b.y && (a.y == 0 || a.y == 4096));
            }
        }
    }
}
