package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryTransform;
import cn.geoair.map.dynamic.mvt.dto.TileExecutorConfig;
import cn.geoair.map.dynamic.mvt.dto.TileRequestParams;
import cn.geoair.map.dynamic.mvt.exec.PostgisVectorTileExecutor;
import cn.geoair.map.dynamic.mvt.exec.dto.TileRequest;
import cn.geoair.map.dynamic.mvt.tools.param.TileExecParams;
import cn.geoair.map.dynamic.adv.query.IAdvExecutor;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.TileSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MultiLayerTileSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerGeometryMode;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3.MvtLayerSliceParameter;
import cn.geoair.map.dynamic.statics.mvt.spark.vectile.utils.TileUtils;
import cn.geoair.map.dynamic.tools.GirGeoTools;
import cn.hutool.core.codec.Base32;
import cn.hutool.core.codec.Base64;
import com.alibaba.fastjson2.JSON;
import no.ecc.vectortile.VectorTileDecoder;
import org.junit.Assert;
import org.junit.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.io.WKBWriter;
import org.locationtech.jts.io.WKTReader;
import vector_tile.VectorTile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** V3 完整源几何准备、瓦片编码与真实 PBF 解码验收，不连接数据库。 */
public class V3GeometryOutputAcceptanceTest {
    private final WKTReader reader = new WKTReader();

    @Test
    public void parametersKeepNewAndLegacyModesAcrossJsonBase32CopyAndJavaSerialization() throws Exception {
        Assert.assertEquals(Arrays.asList("ORIGINAL", "CENTROID", "BOUNDARY", "LABEL_POINT"),
                Arrays.asList(Arrays.stream(MvtLayerGeometryMode.values()).map(Enum::name).toArray(String[]::new)));
        for (MvtLayerGeometryMode mode : MvtLayerGeometryMode.values()) {
            MvtLayerSliceParameter layer = layer(mode).setIncludeFields(new ArrayList<>(Arrays.asList("名称")));
            MultiLayerTileSliceParameter task = task(3857, layer);
            Assert.assertEquals(mode, JSON.parseObject(JSON.toJSONString(task), MultiLayerTileSliceParameter.class)
                    .getLayers().get(0).getGeometryMode());
            Assert.assertEquals(mode, MultiLayerTileSliceParameter.fromBase32(task.toBase32())
                    .getLayers().get(0).getGeometryMode());
            MultiLayerTileSliceParameter copy = task.copy();
            Assert.assertEquals("copy不能清空原任务的共享图层列表", 1, task.getLayers().size());
            Assert.assertEquals(mode, copy.getLayers().get(0).getGeometryMode());
            copy.getLayers().get(0).getIncludeFields().add("副本新增字段");
            Assert.assertEquals(Collections.singletonList("名称"), layer.getIncludeFields());
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(task);
            }
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                MultiLayerTileSliceParameter restored = (MultiLayerTileSliceParameter) in.readObject();
                Assert.assertEquals(mode, restored.getLayers().get(0).getGeometryMode());
            }
        }
        MultiLayerTileSliceParameter legacy = MultiLayerTileSliceParameter.fromBase32(Base32.encode(
                "{\"tileSetName\":\"legacy\",\"layers\":[{\"layerName\":\"features\"}]}"));
        Assert.assertEquals(MvtLayerGeometryMode.ORIGINAL, legacy.getLayers().get(0).getGeometryMode());
        assertUnknownModeRejected("{\"layers\":[{\"layerName\":\"features\",\"geometryMode\":\"FUTURE_MODE\"}]}");
    }

    @Test
    public void preparationUsesCompleteSourceGeometryBeforeProjectionAndLeavesSharedInputUnchanged() throws Exception {
        final Geometry polygon = reader.read("POLYGON ((110 28, 118 28, 118 30, 112 30, 112 36, 110 36, 110 28))");
        polygon.setSRID(4490);
        final GirAdvOneRow original = row("业务-1", polygon);
        final byte[] originalWkb = new WKBWriter().write(polygon);
        Geometry expected = GirGeoTools.defaultInstance().getSridOpt().convert(
                MvtGeometryTransform.transform(polygon, MvtGeometryMode.LABEL_POINT), 4490, 3857);
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            List<Callable<GirAdvOneRow>> calls = new ArrayList<>();
            for (MvtLayerGeometryMode mode : Arrays.asList(MvtLayerGeometryMode.ORIGINAL,
                    MvtLayerGeometryMode.BOUNDARY, MvtLayerGeometryMode.LABEL_POINT)) {
                final MvtLayerGeometryMode selected = mode;
                calls.add(() -> prepare(original, selected, 4490, 3857));
            }
            List<Future<GirAdvOneRow>> output = workers.invokeAll(calls);
            Assert.assertEquals(2, output.get(0).get().getGeometry("geom").getDimension());
            Assert.assertEquals(1, output.get(1).get().getGeometry("geom").getDimension());
            GirAdvOneRow label = output.get(2).get();
            Assert.assertTrue(label.getGeometry("geom").equalsExact(expected, 1E-7));
            Assert.assertNotSame(original, label);
            Assert.assertNotSame(polygon, output.get(0).get().getGeometry("geom"));
        } finally {
            workers.shutdownNow();
        }
        Assert.assertArrayEquals(originalWkb, new WKBWriter().write(polygon));
        Assert.assertEquals(3, original.size());
        Assert.assertSame(polygon, original.get("geom"));
    }

    @Test
    public void crossingFourTilesKeepsOneFixedAnchorAcrossZoomsAndBufferSettings() throws Exception {
        Geometry polygon = reader.read("POLYGON ((-3000000 -3000000, 3000000 -3000000,"
                + "3000000 3000000, -3000000 3000000, -3000000 -3000000))");
        GirAdvOneRow prepared = prepare(row("区域-A", polygon), MvtLayerGeometryMode.LABEL_POINT, 3857, 3857);
        Assert.assertEquals(new Coordinate(0, 0), prepared.getGeometry("geom").getCoordinate());
        for (int zoom : new int[]{2, 4, 6}) {
            for (int buffer : new int[]{0, 8, 256}) {
                MvtLayerSliceParameter layer = layer(MvtLayerGeometryMode.LABEL_POINT)
                        .setSimplificationLevel(20).setCoalesceDistance(4096);
                MultiLayerTileSliceParameter task = task(3857, layer).setBuffer(buffer);
                int half = 1 << (zoom - 1);
                int count = 0;
                for (int x = half - 1; x <= half; x++) {
                    for (int y = half - 1; y <= half; y++) {
                        for (VectorTileDecoder.Feature feature : decode(encodeAt(
                                Collections.singletonList(prepared), task, zoom, x, y))) {
                            count++;
                            Assert.assertEquals("瓦片边界点归属于右侧瓦片", half, x);
                            Assert.assertEquals("瓦片边界点归属于下侧瓦片", half, y);
                            assertWorldPoint(feature, TileUtils.getTileEnvelope(zoom, x, y, 3857), 0, 0);
                            Assert.assertEquals("区域-A", feature.getAttributes().get("id"));
                        }
                    }
                }
                Assert.assertEquals("buffer不得为同一固定锚点制造另一归属", 1, count);
            }
        }
    }

    @Test
    public void crossingTwoTilesHasStableInteriorAnchorAndOneFeaturePerRecord() throws Exception {
        Geometry polygon = reader.read("POLYGON ((-2000000 -1500000, 2000000 -1500000,"
                + "2000000 -500000, -2000000 -500000, -2000000 -1500000))");
        GirAdvOneRow prepared = prepare(row("two-tiles", polygon), MvtLayerGeometryMode.LABEL_POINT, 3857, 3857);
        for (int zoom : new int[]{2, 3, 5}) {
            MvtLayerSliceParameter layer = layer(MvtLayerGeometryMode.LABEL_POINT);
            MultiLayerTileSliceParameter task = task(3857, layer).setBuffer(128);
            int half = 1 << (zoom - 1);
            int count = 0;
            for (int x = half - 1; x <= half; x++) {
                for (VectorTileDecoder.Feature feature : decode(encodeAt(
                        Collections.singletonList(prepared), task, zoom, x, half))) {
                    count++;
                    assertWorldPoint(feature, TileUtils.getTileEnvelope(zoom, x, half, 3857), 0, -1000000);
                }
            }
            Assert.assertEquals(1, count);
        }
    }

    @Test
    public void sameNameFeaturesKeepSeparateIdsAndCoordinatesUnderAggressiveOptimization() throws Exception {
        MvtLayerSliceParameter layer = layer(MvtLayerGeometryMode.LABEL_POINT)
                .setFeatureLimitEnabled(true).setFeatureLimit(2).setCoalesceDistance(4096)
                .setCoalesceDensestAsNeeded(true).setSimplificationLevel(30).setGenerateIds(true);
        MultiLayerTileSliceParameter task = task(3857, layer)
                .setTileSizeLimitEnabled(true).setTileSizeLimit("1B").setTileSizeOptimizeRounds(2);
        List<GirAdvOneRow> rows = Arrays.asList(
                prepare(row("同名-A", reader.read("POINT (1000000 -1000000)")),
                        MvtLayerGeometryMode.LABEL_POINT, 3857, 3857),
                prepare(row("同名-B", reader.read("POINT (2000000 -2000000)")),
                        MvtLayerGeometryMode.LABEL_POINT, 3857, 3857));
        byte[] bytes = encodeAt(rows, task, 2, 2, 2);
        List<VectorTileDecoder.Feature> features = decode(bytes);
        Assert.assertEquals(2, features.size());
        Set<Object> ids = new HashSet<>();
        Set<Coordinate> coordinates = new HashSet<>();
        for (VectorTileDecoder.Feature feature : features) {
            ids.add(feature.getAttributes().get("id"));
            coordinates.add(feature.getGeometry().getCoordinate());
            Assert.assertEquals("同名区域", feature.getAttributes().get("名称"));
            Assert.assertEquals("features", feature.getLayerName());
            Assert.assertFalse(feature.getAttributes().containsKey(V3GeometryPreparation.GEOMETRY_MODE_KEY));
        }
        Assert.assertEquals(new HashSet<>(Arrays.asList("同名-A", "同名-B")), ids);
        Assert.assertEquals(2, coordinates.size());
        for (VectorTile.Tile.Feature feature : VectorTile.Tile.parseFrom(bytes).getLayers(0).getFeaturesList()) {
            Assert.assertFalse("字符串业务ID不能换成瓦片内序号", feature.hasId());
        }
    }

    @Test
    public void realBoundaryRetainsHoleAndOmitsTileCutEdges() throws Exception {
        Geometry polygon = reader.read("POLYGON ((-8000000 -8000000, 8000000 -8000000,"
                + "8000000 8000000, -8000000 8000000, -8000000 -8000000),"
                + "(500000 -500000, 1500000 -500000, 1500000 -1500000, 500000 -1500000, 500000 -500000))");
        GirAdvOneRow prepared = prepare(row("with-hole", polygon), MvtLayerGeometryMode.BOUNDARY, 3857, 3857);
        MvtLayerSliceParameter layer = layer(MvtLayerGeometryMode.BOUNDARY).setSimplificationLevel(0);
        List<VectorTileDecoder.Feature> features = decode(encodeAt(Collections.singletonList(prepared),
                task(3857, layer).setBuffer(0), 3, 4, 4));
        Assert.assertEquals(1, features.size());
        Geometry output = features.get(0).getGeometry();
        Assert.assertEquals(1, output.getDimension());
        Assert.assertEquals("外环在该瓦片外，只有孔洞边界可见", 1, output.getNumGeometries());
        for (Coordinate coordinate : output.getCoordinates()) {
            Assert.assertTrue("不得输出裁剪框边线", coordinate.x > 0 && coordinate.x < 4096
                    && coordinate.y > 0 && coordinate.y < 4096);
        }
        Geometry covering = reader.read("POLYGON ((-8000000 -8000000, 8000000 -8000000,"
                + "8000000 8000000, -8000000 8000000, -8000000 -8000000))");
        Assert.assertTrue("被面完全覆盖但没有真实边界的瓦片应无边界要素", decode(encodeAt(
                Collections.singletonList(prepare(row("covering", covering), MvtLayerGeometryMode.BOUNDARY,
                        3857, 3857)), task(3857, layer), 3, 4, 4)).isEmpty());
    }

    @Test
    public void boundaryPbfIncludesOuterAndInnerRingsWhenBothAreVisible() throws Exception {
        Geometry polygon = reader.read("POLYGON ((1000000 -1000000, 3000000 -1000000,"
                + "3000000 -3000000, 1000000 -3000000, 1000000 -1000000),"
                + "(1500000 -1500000, 1500000 -2500000, 2500000 -2500000, 2500000 -1500000, 1500000 -1500000))");
        List<VectorTileDecoder.Feature> features = decode(encodeAt(Collections.singletonList(prepare(
                row(42, polygon), MvtLayerGeometryMode.BOUNDARY, 3857, 3857)),
                task(3857, layer(MvtLayerGeometryMode.BOUNDARY)), 2, 2, 2));
        Assert.assertEquals(1, features.size());
        Assert.assertEquals(1, features.get(0).getGeometry().getDimension());
        Assert.assertEquals(2, features.get(0).getGeometry().getNumGeometries());
    }

    @Test
    public void pointLineMultilineAndMultipointEncodeOneDeterministicLabelEach() throws Exception {
        String[] sources = {
                "POINT (1000000 -1000000)",
                "LINESTRING (500000 -1000000, 2500000 -1000000, 2500000 -1500000)",
                "MULTILINESTRING (EMPTY, (1000000 -1000000,3000000 -1000000),"
                        + "(5000000 -1000000,7000000 -1000000))",
                "MULTIPOINT ((5000000 -1000000),(500000 -500000),(500000 -2000000))"
        };
        double[][] expected = {{1000000, -1000000}, {1750000, -1000000},
                {2000000, -1000000}, {500000, -2000000}};
        for (int i = 0; i < sources.length; i++) {
            Geometry geometry = reader.read(sources[i]);
            GirAdvOneRow prepared = prepare(row("点线-" + i, geometry), MvtLayerGeometryMode.LABEL_POINT,
                    3857, 3857);
            List<VectorTileDecoder.Feature> decoded = decode(encodeAt(Collections.singletonList(prepared),
                    task(3857, layer(MvtLayerGeometryMode.LABEL_POINT)), 2, 2, 2));
            Assert.assertEquals(sources[i], 1, decoded.size());
            assertWorldPoint(decoded.get(0), TileUtils.getTileEnvelope(2, 2, 2, 3857),
                    expected[i][0], expected[i][1]);
        }
    }

    @Test
    public void geographic4490GridUsesActualCoordinatesAndSeparateAxisTileMatrix() throws Exception {
        Geometry point = reader.read("POINT (113.25 30.75)");
        point.setSRID(4490);
        GirAdvOneRow prepared = prepare(row("经纬度", point), MvtLayerGeometryMode.LABEL_POINT, 4490, 4490);
        Envelope tile = TileUtils.getTileEnvelope(4, 13, 2, 4490);
        Assert.assertEquals(112.5, tile.getMinX(), 1E-10);
        Assert.assertEquals(135, tile.getMaxX(), 1E-10);
        Assert.assertEquals(22.5, tile.getMinY(), 1E-10);
        Assert.assertEquals(45, tile.getMaxY(), 1E-10);
        List<VectorTileDecoder.Feature> features = decode(encodeAt(Collections.singletonList(prepared),
                task(4490, layer(MvtLayerGeometryMode.LABEL_POINT)), 4, 13, 2));
        Assert.assertEquals(1, features.size());
        assertWorldPoint(features.get(0), tile, 113.25, 30.75);
        try {
            encodeAt(Collections.singletonList(prepared),
                    task(4490, layer(MvtLayerGeometryMode.LABEL_POINT)), 4, 2, 13);
            Assert.fail("交换轴后行号超出现有4490矩阵，不能作为有效瓦片");
        } catch (Exception expected) {
            Assert.assertNotNull(expected.getMessage());
        }

        Geometry mercator = prepare(row("投影", point), MvtLayerGeometryMode.LABEL_POINT, 4490, 3857)
                .getGeometry("geom");
        double expectedX = 6378137.0 * Math.toRadians(113.25);
        double expectedY = 6378137.0 * Math.log(Math.tan(Math.PI / 4 + Math.toRadians(30.75) / 2));
        Assert.assertEquals(expectedX, mercator.getCoordinate().x, 1);
        Assert.assertEquals(expectedY, mercator.getCoordinate().y, 1);
    }

    @Test
    public void pbfIdentityAndAllowedChineseFieldsRemainExact() throws Exception {
        MvtLayerSliceParameter layer = layer(MvtLayerGeometryMode.LABEL_POINT)
                .setIncludeFields(Arrays.asList("名称")).setGenerateIds(true);
        List<GirAdvOneRow> rows = Arrays.asList(
                prepare(row(42L, reader.read("POINT (1000000 -1000000)")),
                        MvtLayerGeometryMode.LABEL_POINT, 3857, 3857),
                prepare(row(Long.MAX_VALUE, reader.read("POINT (2000000 -1000000)")),
                        MvtLayerGeometryMode.LABEL_POINT, 3857, 3857));
        byte[] bytes = encodeAt(rows, task(3857, layer), 2, 2, 2);
        VectorTile.Tile tile = VectorTile.Tile.parseFrom(bytes);
        Assert.assertEquals(1, tile.getLayersCount());
        Assert.assertEquals("features", tile.getLayers(0).getName());
        Assert.assertEquals(4096, tile.getLayers(0).getExtent());
        boolean safe = false;
        boolean large = false;
        List<VectorTileDecoder.Feature> features = decode(bytes);
        for (int i = 0; i < features.size(); i++) {
            VectorTileDecoder.Feature feature = features.get(i);
            Assert.assertEquals("同名区域", feature.getAttributes().get("名称"));
            if ("9223372036854775807".equals(feature.getAttributes().get("id"))) {
                large = true;
                Assert.assertFalse(tile.getLayers(0).getFeatures(i).hasId());
            } else {
                safe = true;
                Assert.assertEquals(42, ((Number) feature.getAttributes().get("id")).longValue());
                Assert.assertTrue(tile.getLayers(0).getFeatures(i).hasId());
                Assert.assertEquals(42, tile.getLayers(0).getFeatures(i).getId());
            }
        }
        Assert.assertTrue(safe && large);
    }

    @Test
    public void originalCentroidAndBoundaryPreserveLegacyIdAttributeAndGenerateIdsSwitch() throws Exception {
        Geometry polygon = reader.read("POLYGON ((1000000 -1000000, 3000000 -1000000,"
                + "3000000 -3000000, 1000000 -3000000, 1000000 -1000000))");
        for (MvtLayerGeometryMode mode : Arrays.asList(MvtLayerGeometryMode.ORIGINAL,
                MvtLayerGeometryMode.CENTROID, MvtLayerGeometryMode.BOUNDARY)) {
            for (boolean generateIds : new boolean[]{false, true}) {
                MvtLayerSliceParameter layer = layer(mode).setGenerateIds(generateIds);
                List<GirAdvOneRow> rows = Arrays.asList(
                        prepare(row(42L, polygon), mode, 3857, 3857),
                        prepare(row(Long.MAX_VALUE, polygon), mode, 3857, 3857));
                byte[] bytes = encodeAt(rows, task(3857, layer), 2, 2, 2);
                List<VectorTileDecoder.Feature> decoded = decode(bytes);
                VectorTile.Tile.Layer pbf = VectorTile.Tile.parseFrom(bytes).getLayers(0);
                Assert.assertEquals(mode.name(), 2, decoded.size());
                Assert.assertTrue("旧大整数ID属性不能自动改成字符串", decoded.get(1).getAttributes().get("id") instanceof Number);
                Assert.assertEquals(Long.MAX_VALUE, ((Number) decoded.get(1).getAttributes().get("id")).longValue());
                Assert.assertEquals(42L, ((Number) decoded.get(0).getAttributes().get("id")).longValue());
                Assert.assertEquals(generateIds, pbf.getFeatures(0).hasId());
                Assert.assertEquals(generateIds, pbf.getFeatures(1).hasId());
                if (generateIds) {
                    Assert.assertEquals("旧显式generateIds开关仍保留瓦片内序号语义", 1, pbf.getFeatures(0).getId());
                    Assert.assertEquals(2, pbf.getFeatures(1).getId());
                }
            }
        }
    }

    @Test
    public void actualPbfStatisticsFollowDerivedOutputType() throws Exception {
        Geometry polygon = reader.read("POLYGON ((1000000 -1000000, 3000000 -1000000,"
                + "3000000 -3000000, 1000000 -3000000, 1000000 -1000000))");
        for (MvtLayerGeometryMode mode : Arrays.asList(MvtLayerGeometryMode.ORIGINAL,
                MvtLayerGeometryMode.BOUNDARY, MvtLayerGeometryMode.LABEL_POINT)) {
            GirAdvOneRow prepared = prepare(row("stats", polygon), mode, 3857, 3857);
            String tile = GirGeoTools.defaultInstance().getTileGridBingMapOpt().xyzToQuadKey(2, 2, 2);
            V3EncodedTile result = (V3EncodedTile) MultiLayerMvtEncoderV3.encode(tile,
                    V3TileFeatureGroup.single("features", Collections.singletonList(prepared)), task(3857, layer(mode)));
            Assert.assertEquals(mode == MvtLayerGeometryMode.LABEL_POINT ? 1 : 0, result.getPointFeatures());
            Assert.assertEquals(mode == MvtLayerGeometryMode.BOUNDARY ? 1 : 0, result.getLineFeatures());
            Assert.assertEquals(mode == MvtLayerGeometryMode.ORIGINAL ? 1 : 0, result.getPolygonFeatures());
        }
    }

    @Test
    public void realtimeAndStaticUseSameFullSourcePointBeforeProjectionAndOptimization() throws Exception {
        Geometry polygon = reader.read("POLYGON ((113 29, 114 29, 114 29.2, 113.2 29.2,"
                + "113.2 30, 113 30, 113 29))");
        List<MvtLayerGeometryMode> modes = Arrays.asList(MvtLayerGeometryMode.ORIGINAL,
                MvtLayerGeometryMode.BOUNDARY, MvtLayerGeometryMode.LABEL_POINT);
        for (int grid : new int[]{3857, 4490}) {
            int x = 13;
            int y = grid == 3857 ? 6 : 2;
            for (MvtLayerGeometryMode mode : modes) {
                MvtLayerSliceParameter layer = layer(mode).setSourceDataSrid(4490).setGenerateIds(true);
                if (mode == MvtLayerGeometryMode.LABEL_POINT) {
                    layer.setSimplificationLevel(30).setCoalesceDistance(4096);
                }
                List<VectorTileDecoder.Feature> statics = decode(encodeAt(Collections.singletonList(prepare(
                        row(42L, polygon), mode, 4490, grid)), task(grid, layer).setBuffer(8), 4, x, y));
                TileRequestParams params = new TileRequestParams();
                params.setDsId("memory-fixture");
                params.setSchemaName("public");
                params.setSrid("4490");
                params.setGeomFieldName("geom");
                params.setGeoIs(grid == 4490);
                params.setKeepFieldList(Arrays.asList("id", "名称"));
                params.setIdFieldName("id");
                params.setGeometryMode(MvtGeometryMode.valueOf(mode.name()));
                GirAdvOneRow input = row(42L, polygon);
                input.remove("geom");
                input.put("geo_root", Base64.encode(new WKBWriter().write(polygon)));
                IAdvExecutor query = (IAdvExecutor) Proxy.newProxyInstance(IAdvExecutor.class.getClassLoader(),
                        new Class<?>[]{IAdvExecutor.class}, (proxy, method, args) -> {
                            if ("bSelectList".equals(method.getName())) {
                                return Collections.singletonList(input);
                            }
                            return null;
                        });
                PostgisVectorTileExecutor executor = new PostgisVectorTileExecutor(params, "features", query) {
                    @Override
                    public String getExecSql(TileExecParams ignored) {
                        return "SELECT complete_source_geometry";
                    }
                };
                executor.setTileExecutorConfig(new TileExecutorConfig()
                        .setDensityOptStrategy(TileExecutorConfig.DensityOptStrategy.DENSITY_MERGING));
                TileRequest result = executor.getTileData(4, x, y);
                Assert.assertTrue(result.isSuccessIs());
                List<VectorTileDecoder.Feature> realtime = decode(result.getPbfInfo().getData());
                Assert.assertEquals(1, realtime.size());
                Assert.assertEquals(1, statics.size());
                Assert.assertTrue(mode + " / " + grid,
                        statics.get(0).getGeometry().equalsExact(realtime.get(0).getGeometry(), 1));
                Assert.assertEquals(statics.get(0).getAttributes(), realtime.get(0).getAttributes());
            }
        }
    }

    @Test
    public void browserFixturesWhenRequested() throws Exception {
        String requested = System.getProperty("mvt.fixture.directory");
        if (requested == null || requested.trim().isEmpty()) {
            return;
        }
        Path root = Paths.get(requested).toAbsolutePath().normalize();
        Assert.assertTrue("fixture目录必须使用绝对路径", Paths.get(requested).isAbsolute());
        Geometry first = reader.read("POLYGON ((-3000000 -3000000, 4000000 -3000000,"
                + "4000000 3000000, -3000000 3000000, -3000000 -3000000))");
        Geometry second = reader.read("POLYGON ((1600000 -2000000, 2000000 -2000000,"
                + "2000000 -1600000, 1600000 -1600000, 1600000 -2000000))");
        for (MvtLayerGeometryMode mode : Arrays.asList(MvtLayerGeometryMode.ORIGINAL,
                MvtLayerGeometryMode.BOUNDARY, MvtLayerGeometryMode.LABEL_POINT)) {
            List<GirAdvOneRow> rows = Arrays.asList(prepare(row("区域-A", first), mode, 3857, 3857),
                    prepare(row("区域-B", second), mode, 3857, 3857));
            MultiLayerTileSliceParameter task = task(3857, layer(mode));
            for (int zoom = 2; zoom <= 5; zoom++) {
                int half = 1 << (zoom - 1);
                int radius = zoom <= 3 ? 1 : 1 << (zoom - 3);
                for (int x = half - radius; x <= half + radius; x++) {
                    for (int y = half - radius; y <= half + radius; y++) {
                        byte[] bytes = encodeAt(rows, task, zoom, x, y);
                        if (decode(bytes).isEmpty()) {
                            continue;
                        }
                        Path file = root.resolve(mode.name()).resolve(Integer.toString(zoom))
                                .resolve(Integer.toString(x)).resolve(y + ".pbf");
                        Files.createDirectories(file.getParent());
                        Files.write(file, bytes);
                    }
                }
            }
        }
    }

    private static MvtLayerSliceParameter layer(MvtLayerGeometryMode mode) {
        return new MvtLayerSliceParameter().setLayerName("features").setGeomFieldName("geom")
                .setIdFieldName("id").setSourceDataSrid(3857).setGeometryMode(mode);
    }

    private static MultiLayerTileSliceParameter task(int grid, MvtLayerSliceParameter layer) {
        return new MultiLayerTileSliceParameter().setTileSetName("geometry-acceptance")
                .setOutGridSrid(grid).setMinZoom(2).setMaxZoom(6).setGzipPbf(false)
                .setTileSizeLimitEnabled(false).setLayers(new ArrayList<>(Collections.singletonList(layer)));
    }

    private static GirAdvOneRow row(Object id, Geometry geometry) {
        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        values.put("id", id);
        values.put("名称", "同名区域");
        values.put("geom", geometry);
        return GirAdvOneRow.ofByMap(values);
    }

    private static GirAdvOneRow prepare(GirAdvOneRow row, MvtLayerGeometryMode mode, int source, int grid) {
        TileSliceParameter parameter = new TileSliceParameter().setGeomFieldName("geom")
                .setIdFieldName("id").setSourceDataSrid(source).setOutGridSrid(grid);
        return V3GeometryPreparation.prepare(row, parameter, mode);
    }

    private static byte[] encodeAt(List<GirAdvOneRow> rows, MultiLayerTileSliceParameter task,
            int zoom, int x, int y) throws Exception {
        V3TileFeatureGroup group = V3TileFeatureGroup.single("features", rows);
        String tileId = GirGeoTools.defaultInstance().getTileGridBingMapOpt().xyzToQuadKey(x, y, zoom);
        return MultiLayerMvtEncoderV3.encode(tileId, group, task).getData();
    }

    private static List<VectorTileDecoder.Feature> decode(byte[] bytes) throws Exception {
        if (bytes == null || bytes.length == 0) {
            return Collections.emptyList();
        }
        VectorTileDecoder decoder = new VectorTileDecoder();
        decoder.setAutoScale(false);
        return decoder.decode(bytes).asList();
    }

    private static void assertWorldPoint(VectorTileDecoder.Feature feature, Envelope envelope,
            double expectedX, double expectedY) {
        Assert.assertTrue(feature.getGeometry() instanceof Point);
        Coordinate screen = feature.getGeometry().getCoordinate();
        double x = envelope.getMinX() + screen.x / feature.getExtent() * envelope.getWidth();
        double y = envelope.getMaxY() - screen.y / feature.getExtent() * envelope.getHeight();
        Assert.assertEquals(expectedX, x, envelope.getWidth() / feature.getExtent());
        Assert.assertEquals(expectedY, y, envelope.getHeight() / feature.getExtent());
    }

    private static void assertUnknownModeRejected(String json) {
        try {
            MultiLayerTileSliceParameter.fromBase32(Base32.encode(json));
            Assert.fail("任务的未知模式必须明确失败");
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}
