package cn.geoair.map.dynamic.mvt.exec;

import cn.geoair.map.dynamic.adv.query.IAdvExecutor;
import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.dynamic.mvt.GirRealMvtHelper;
import cn.geoair.map.dynamic.mvt.consumer.VectorTileBuilderConsumer;
import cn.geoair.map.dynamic.mvt.consumer.VectorTileBuilderConsumerByJts;
import cn.geoair.map.dynamic.mvt.dto.TileExecutorConfig;
import cn.geoair.map.dynamic.mvt.dto.TileGlobalConfig;
import cn.geoair.map.dynamic.mvt.dto.TileRequestParams;
import cn.geoair.map.dynamic.mvt.exec.dto.TileRequest;
import cn.geoair.map.dynamic.mvt.tools.AdvMvtTileUtils;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryTransform;
import cn.geoair.map.dynamic.mvt.tools.param.TileExecParams;
import cn.hutool.core.codec.Base32;
import cn.hutool.core.codec.Base64;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import no.ecc.vectortile.VectorTileDecoder;
import org.junit.Assert;
import org.junit.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.io.WKBWriter;
import org.locationtech.jts.io.WKTReader;
import vector_tile.VectorTile;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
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

/** 实时执行链的真实 PBF 验收；IAdvExecutor 为内存模拟查询，不代表真实数据库验收。 */
public class RealMvtGeometryAcceptanceTest {
    private final WKTReader reader = new WKTReader();

    @Test
    public void jsonBase32AndCopyPreserveEveryModeAndOldParameters() {
        for (MvtGeometryMode mode : MvtGeometryMode.values()) {
            TileRequestParams params = params(mode, 3857, false);
            params.setKeepFieldList(new ArrayList<>(Arrays.asList("id", "名称")));
            params.putTempVariable("nested", JSON.parseObject("{\"value\":1}"));
            Assert.assertEquals(mode, TileRequestParams.fromJson(JSON.toJSONString(params)).getGeometryMode());
            Assert.assertEquals(mode, TileRequestParams.fromBase32(params.toBase32()).getGeometryMode());
            TileRequestParams copied = params.copy();
            Assert.assertEquals(mode, copied.getGeometryMode());
            copied.getKeepFieldList().add("副本字段");
            copied.getTempVariables().getJSONObject("nested").put("value", 2);
            Assert.assertEquals(Arrays.asList("id", "名称"), params.getKeepFieldList());
            Assert.assertEquals(1, params.getTempVariables().getJSONObject("nested").getIntValue("value"));
        }
        for (String oldJson : Arrays.asList("{}", "{\"geometryMode\":null}", "{\"geometryMode\":\"\"}")) {
            Assert.assertEquals(MvtGeometryMode.ORIGINAL, TileRequestParams.fromJson(oldJson).getGeometryMode());
            Assert.assertEquals(MvtGeometryMode.ORIGINAL,
                    TileRequestParams.fromBase32(Base32.encode(oldJson)).getGeometryMode());
        }
        for (String unknown : Arrays.asList("FUTURE", "label_point", "1")) {
            String json = "{\"geometryMode\":\"" + unknown + "\"}";
            try {
                TileRequestParams.fromJson(json);
                Assert.fail("未知模式不能静默变成 ORIGINAL");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("模式"));
            }
            try {
                TileRequestParams.fromBase32(Base32.encode(json));
                Assert.fail("Base32 中未知模式必须失败");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("模式"));
            }
        }
    }

    @Test
    public void completeCacheIdentitySeparatesModesLayersTilesAndFields() {
        Set<String> keys = new HashSet<>();
        for (MvtGeometryMode mode : MvtGeometryMode.values()) {
            TileRequestParams params = params(mode, 3857, false);
            String key = params.cacheKey("features", 4, 8, 8);
            Assert.assertEquals(64, key.length());
            Assert.assertEquals(key, params.copy().cacheKey("features", 4, 8, 8));
            keys.add(key);
            Assert.assertNotEquals(key, params.cacheKey("other", 4, 8, 8));
            Assert.assertNotEquals(key, params.cacheKey("features", 4, 9, 8));
            TileRequestParams otherFields = params.copy();
            otherFields.setKeepFieldList(Collections.singletonList("名称"));
            Assert.assertNotEquals(key, otherFields.cacheKey("features", 4, 8, 8));
        }
        Assert.assertEquals(MvtGeometryMode.values().length, keys.size());
    }

    @Test
    public void directJsonParsingRejectsUnknownAndOrdinalModes() {
        for (String json : Arrays.asList("{\"geometryMode\":\"FUTURE\"}",
                "{\"geometryMode\":\"label_point\"}", "{\"geometryMode\":2}",
                "{\"geometryMode\":\"2\"}")) {
            try {
                JSON.parseObject(json, TileRequestParams.class);
                Assert.fail("直接 JSON 反序列化不得把未知或 ordinal 值当作合法模式");
            } catch (RuntimeException expected) {
                Assert.assertNotNull(expected.getMessage());
            }
        }
        Assert.assertEquals(MvtGeometryMode.ORIGINAL,
                JSON.parseObject("{\"geometryMode\":\"\"}", TileRequestParams.class).getGeometryMode());
    }

    @Test
    public void copyingTemporaryVariablesKeepsGeometryAndOpaqueObjectTypes() throws Exception {
        TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
        Geometry geometry = reader.read("POINT (1000000 -1000000)");
        Object opaque = new Object();
        JSONObject nested = new JSONObject();
        nested.put("geometry", geometry);
        nested.put("opaque", opaque);
        params.putTempVariable("geometry", geometry);
        params.putTempVariable("opaque", opaque);
        params.putTempVariable("nested", nested);
        TileRequestParams copy = params.copy();
        Assert.assertTrue(copy.getTempVariable("geometry") instanceof Geometry);
        Assert.assertNotSame(geometry, copy.getTempVariable("geometry"));
        Assert.assertTrue(geometry.equalsExact((Geometry) copy.getTempVariable("geometry")));
        ((Geometry) copy.getTempVariable("geometry")).getCoordinate().x = 2000000;
        Assert.assertEquals(1000000, geometry.getCoordinate().x, 0);
        Assert.assertSame("不识别的自定义对象沿用旧引用语义，不经JSON改类型", opaque, copy.getTempVariable("opaque"));
        Assert.assertTrue(copy.getTempVariable("nested") instanceof JSONObject);
        JSONObject copiedNested = (JSONObject) copy.getTempVariable("nested");
        Assert.assertNotSame(nested, copiedNested);
        Assert.assertTrue(copiedNested.get("geometry") instanceof Geometry);
        Assert.assertNotSame(geometry, copiedNested.get("geometry"));
        Assert.assertSame(opaque, copiedNested.get("opaque"));
    }

    @Test
    public void explicitBusinessIdMustBeIncludedInAllowedOutputFields() {
        TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
        params.setIdFieldName("id");
        params.setKeepFieldList(Collections.singletonList("名称"));
        try {
            executor(params, Collections.emptyList(), false);
            Assert.fail("显式业务ID未获准输出时应在构造执行器时拒绝");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("业务标识字段"));
            Assert.assertTrue(expected.getMessage().contains("允许输出字段"));
        }
        params.setKeepFieldAll(true);
        Assert.assertNotNull(executor(params, Collections.emptyList(), false));
        params.setKeepFieldAll(false);
        params.setKeepFieldList(Arrays.asList("id", "名称"));
        Assert.assertNotNull(executor(params, Collections.emptyList(), false));
        params.setKeepFields("名称");
        try {
            executor(params, Collections.emptyList(), false);
            Assert.fail("旧keepFields优先时仍应校验其实际白名单");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("业务标识字段"));
        }
    }

    @Test
    public void omittedModeMatchesExplicitOriginalPbfIncludingLayerAndAttributes() throws Exception {
        Geometry polygon = reader.read("POLYGON ((1000000 -1000000, 3000000 -1000000,"
                + "3000000 -3000000, 1000000 -3000000, 1000000 -1000000))");
        List<GirAdvOneRow> rows = Collections.singletonList(sourceRow("业务-1", polygon));
        TileRequestParams old = TileRequestParams.fromJson("{\"dsId\":\"memory-fixture\",\"schemaName\":\"public\","
                + "\"tbNameOrSql\":\"source\",\"srid\":\"3857\",\"geomFieldName\":\"geom\","
                + "\"keepFieldList\":[\"id\",\"名称\"]}");
        TileRequestParams explicit = old.copy();
        explicit.setGeometryMode(MvtGeometryMode.ORIGINAL);
        TileRequest a = executor(old, rows, false).getTileData(2, 2, 2);
        TileRequest b = executor(explicit, rows, false).getTileData(2, 2, 2);
        Assert.assertTrue(a.isSuccessIs());
        Assert.assertTrue(b.isSuccessIs());
        Assert.assertArrayEquals(a.getPbfInfo().getData(), b.getPbfInfo().getData());
        VectorTile.Tile tile = VectorTile.Tile.parseFrom(a.getPbfInfo().getData());
        Assert.assertEquals("features", tile.getLayers(0).getName());
        Assert.assertEquals(VectorTile.Tile.GeomType.POLYGON, tile.getLayers(0).getFeatures(0).getType());
        Assert.assertFalse("旧调用没有业务ID字段配置时保持原 feature.id 行为", tile.getLayers(0).getFeatures(0).hasId());
        Assert.assertEquals("业务-1", decode(a).get(0).getAttributes().get("id"));
        Assert.assertEquals("同名区域", decode(a).get(0).getAttributes().get("名称"));
    }

    @Test
    public void fullSourceAnchorAtFourTileIntersectionHasSingleOwnerForEveryZoom() throws Exception {
        Geometry polygon = reader.read("POLYGON ((-3000000 -3000000, 3000000 -3000000,"
                + "3000000 3000000, -3000000 3000000, -3000000 -3000000))");
        PostgisVectorTileExecutor executor = executor(params(MvtGeometryMode.LABEL_POINT, 3857, false),
                Collections.singletonList(sourceRow("four-tiles", polygon)), false);
        executor.setTileExecutorConfig(new TileExecutorConfig()
                .setDensityOptStrategy(TileExecutorConfig.DensityOptStrategy.DENSITY_MERGING));
        for (int zoom : new int[]{2, 4, 6}) {
            int half = 1 << (zoom - 1);
            int count = 0;
            for (int x = half - 1; x <= half; x++) {
                for (int y = half - 1; y <= half; y++) {
                    TileRequest request = executor.getTileData(zoom, x, y);
                    Assert.assertTrue(request.isSuccessIs());
                    for (VectorTileDecoder.Feature feature : decode(request)) {
                        count++;
                        Assert.assertEquals(half, x);
                        Assert.assertEquals(half, y);
                        assertWorldPoint(feature, AdvMvtTileUtils.getTileRect(zoom, x, y, 3857), 0, 0);
                    }
                }
            }
            Assert.assertEquals(1, count);
        }
    }

    @Test
    public void concurrentExecutorsKeepOriginalBoundaryAndLabelIsolatedFromSharedRows() throws Exception {
        Geometry polygon = reader.read("POLYGON ((1000000 -1000000, 3000000 -1000000,"
                + "3000000 -3000000, 1000000 -3000000, 1000000 -1000000))");
        final GirAdvOneRow original = sourceRow("same-record", polygon);
        final List<GirAdvOneRow> rows = Collections.singletonList(original);
        String base64Before = original.getStr("geo_root");
        TileRequestParams sharedParams = params(MvtGeometryMode.ORIGINAL, 3857, false);
        List<PostgisVectorTileExecutor> executors = new ArrayList<>();
        for (MvtGeometryMode mode : Arrays.asList(MvtGeometryMode.ORIGINAL,
                MvtGeometryMode.BOUNDARY, MvtGeometryMode.LABEL_POINT)) {
            sharedParams.setGeometryMode(mode);
            executors.add(executor(sharedParams, rows, false));
        }
        sharedParams.setGeometryMode(MvtGeometryMode.ORIGINAL);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<Callable<TileRequest>> work = new ArrayList<>();
            for (PostgisVectorTileExecutor executor : executors) {
                work.add(() -> executor.getTileData(2, 2, 2));
            }
            List<Future<TileRequest>> output = pool.invokeAll(work);
            for (int i = 0; i < output.size(); i++) {
                TileRequest request = output.get(i).get();
                Assert.assertTrue(request.isSuccessIs());
                Assert.assertEquals(2 - i, decode(request).get(0).getGeometry().getDimension());
            }
        } finally {
            pool.shutdownNow();
        }
        Assert.assertEquals(base64Before, original.get("geo_root"));
        Assert.assertFalse(original.containsKey("geom"));
        Assert.assertEquals(3, original.size());
    }

    @Test
    public void boundaryNeverIncludesTileCutEdgesAndKeepsHole() throws Exception {
        Geometry polygon = reader.read("POLYGON ((-8000000 -8000000, 8000000 -8000000,"
                + "8000000 8000000, -8000000 8000000, -8000000 -8000000),"
                + "(500000 -500000, 1500000 -500000, 1500000 -1500000, 500000 -1500000, 500000 -500000))");
        TileRequest request = executor(params(MvtGeometryMode.BOUNDARY, 3857, false),
                Collections.singletonList(sourceRow("hole", polygon)), false).getTileData(3, 4, 4);
        Assert.assertTrue(request.isSuccessIs());
        List<VectorTileDecoder.Feature> features = decode(request);
        Assert.assertEquals(1, features.size());
        Geometry geometry = features.get(0).getGeometry();
        Assert.assertEquals(1, geometry.getDimension());
        Assert.assertEquals(1, geometry.getNumGeometries());
        Assert.assertEquals(Long.valueOf(1), request.getGeometryStatistics().get("lineFeatures"));
        Assert.assertEquals(Long.valueOf(0), request.getGeometryStatistics().get("polygonFeatures"));
        for (Coordinate coordinate : geometry.getCoordinates()) {
            Assert.assertTrue(coordinate.x > 0 && coordinate.x < 4096
                    && coordinate.y > 0 && coordinate.y < 4096);
        }
    }

    @Test
    public void sameTextDoesNotMergeDistinctIdsAndLargeIdKeepsPrecision() throws Exception {
        TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
        params.setIdFieldName("id");
        PostgisVectorTileExecutor executor = executor(params, Arrays.asList(
                sourceRow(42L, reader.read("POINT (1000000 -1000000)")),
                sourceRow(Long.MAX_VALUE, reader.read("POINT (2000000 -1000000)")),
                sourceRow("42", reader.read("POINT (3000000 -1000000)"))), false);
        executor.setTileExecutorConfig(new TileExecutorConfig()
                .setDensityOptStrategy(TileExecutorConfig.DensityOptStrategy.DENSITY_MERGING));
        TileRequest request = executor.getTileData(2, 2, 2);
        Assert.assertTrue(request.isSuccessIs());
        List<VectorTileDecoder.Feature> features = decode(request);
        Assert.assertEquals(3, features.size());
        VectorTile.Tile.Layer layer = VectorTile.Tile.parseFrom(request.getPbfInfo().getData()).getLayers(0);
        Set<Object> ids = new HashSet<>();
        for (int i = 0; i < features.size(); i++) {
            Object id = features.get(i).getAttributes().get("id");
            ids.add(id);
            Assert.assertEquals("同名区域", features.get(i).getAttributes().get("名称"));
            if (id instanceof Number) {
                Assert.assertEquals(42, ((Number) id).longValue());
                Assert.assertTrue(layer.getFeatures(i).hasId());
                Assert.assertEquals(42, layer.getFeatures(i).getId());
            } else {
                Assert.assertFalse(layer.getFeatures(i).hasId());
            }
        }
        Assert.assertTrue(ids.contains("42"));
        Assert.assertTrue(ids.contains("9223372036854775807"));
    }

    @Test
    public void labelModePreservesMoreThanDensityThresholdDistinctIdsAtSameCoordinate() throws Exception {
        Geometry point = reader.read("POINT (1000000 -1000000)");
        List<GirAdvOneRow> rows = new ArrayList<>();
        for (int i = 0; i < 3001; i++) {
            rows.add(sourceRow("业务-" + i, point));
        }
        TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
        params.setIdFieldName("id");
        PostgisVectorTileExecutor executor = executor(params, rows, false);
        executor.setTileExecutorConfig(new TileExecutorConfig()
                .setDensityOptStrategy(TileExecutorConfig.DensityOptStrategy.DENSITY_MERGING));
        TileRequest result = executor.getTileData(2, 2, 2);
        Assert.assertTrue(result.isSuccessIs());
        List<VectorTileDecoder.Feature> features = decode(result);
        Assert.assertEquals("超过原密度阈值仍然不能按坐标或文字合并不同要素", 3001, features.size());
        Set<Object> ids = new HashSet<>();
        for (VectorTileDecoder.Feature feature : features) {
            ids.add(feature.getAttributes().get("id"));
            Assert.assertEquals("同名区域", feature.getAttributes().get("名称"));
        }
        Assert.assertEquals(3001, ids.size());
        Assert.assertEquals(Long.valueOf(3001), result.getGeometryStatistics().get("pointFeatures"));
    }

    @Test
    public void geographicSourceAnd4490CompatibleGridKeepAxisOrderAndActualProjection() throws Exception {
        Geometry point = reader.read("POINT (113.25 30.75)");
        TileRequest geographic = executor(params(MvtGeometryMode.LABEL_POINT, 4490, true),
                Collections.singletonList(sourceRow("经纬度", point)), false).getTileData(4, 13, 2);
        Assert.assertTrue(geographic.isSuccessIs());
        Assert.assertEquals(1, decode(geographic).size());
        Envelope envelope = AdvMvtTileUtils.getTileRect(4, 13, 2, 4326);
        Assert.assertEquals(112.5, envelope.getMinX(), 1E-10);
        Assert.assertEquals(22.5, envelope.getMinY(), 1E-10);
        assertWorldPoint(decode(geographic).get(0), envelope, 113.25, 30.75);
        double expectedX = 6378137.0 * Math.toRadians(113.25);
        double expectedY = 6378137.0 * Math.log(Math.tan(Math.PI / 4 + Math.toRadians(30.75) / 2));
        int x = (int) Math.floor((expectedX + Math.PI * 6378137.0) / (2 * Math.PI * 6378137.0) * 16);
        int y = (int) Math.floor((Math.PI * 6378137.0 - expectedY) / (2 * Math.PI * 6378137.0) * 16);
        TileRequest projected = executor(params(MvtGeometryMode.LABEL_POINT, 4490, false),
                Collections.singletonList(sourceRow("投影", point)), false).getTileData(4, x, y);
        Assert.assertTrue(projected.isSuccessIs());
        Assert.assertEquals(1, decode(projected).size());
        assertWorldPoint(decode(projected).get(0), AdvMvtTileUtils.getTileRect(4, x, y, 3857), expectedX, expectedY);
    }

    @Test
    public void tableAndSqlQueriesSelectFullGeometryAndQuoteAllowedChineseFields() {
        IAdvExecutor query = query(Collections.emptyList(), false);
        for (String source : Arrays.asList("行政区", "select id, 名称, geom from 行政区")) {
            TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
            params.setTbNameOrSql(source);
            PostgisVectorTileExecutor executor = new PostgisVectorTileExecutor(params, "features", query);
            String sql = executor.getExecSql(AdvMvtTileUtils.getTileExecParamsNotHasSql(2, 2, 2, 3857, 3857));
            Assert.assertTrue(sql, sql.contains("ST_AsBinary(public.ST_Force2D(root_tt.geom))"));
            Assert.assertTrue(sql, sql.contains("root_tt.\"名称\""));
            Assert.assertTrue(sql, sql.contains("root_tt.\"id\""));
            Assert.assertFalse(sql, sql.contains("ST_Intersection"));
            Assert.assertFalse(sql, sql.contains("ST_Simplify"));
            Assert.assertFalse(sql, sql.contains("ST_Centroid"));
        }
    }

    @Test
    public void emptyUnsupportedInvalidAndQueryFailureAreExplicitAndSanitized() throws Exception {
        TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
        TileRequest noRows = executor(params, Collections.emptyList(), false).getTileData(2, 2, 2);
        Assert.assertTrue(noRows.isSuccessIs());
        Assert.assertTrue(decode(noRows).isEmpty());
        Assert.assertEquals(Long.valueOf(0), noRows.getGeometryStatistics().get("sourceFeatures"));
        TileRequest empty = executor(params, Collections.singletonList(sourceRow("empty", reader.read("POLYGON EMPTY"))),
                false).getTileData(2, 2, 2);
        Assert.assertTrue(empty.isSuccessIs());
        Assert.assertTrue(decode(empty).isEmpty());
        Assert.assertEquals(Long.valueOf(1), empty.getGeometryStatistics().get("sourceFeatures"));
        Assert.assertEquals(Long.valueOf(1), empty.getGeometryStatistics().get("emptyGeometryFeatures"));
        for (String wkt : Arrays.asList("POLYGON ((0 0, 8 8, 0 8, 8 0, 0 0))",
                "GEOMETRYCOLLECTION (POINT (1 2), LINESTRING (0 0, 1 1))")) {
            TileRequest failed = executor(params, Collections.singletonList(sourceRow("failed", reader.read(wkt))),
                    false).getTileData(2, 2, 2);
            Assert.assertFalse(failed.isSuccessIs());
            Assert.assertEquals(Long.valueOf(1), failed.getGeometryStatistics().get("failedGeometryFeatures"));
            String error = new String(failed.getPbfInfo().getData(), StandardCharsets.UTF_8);
            Assert.assertTrue(error, error.contains("LABEL_POINT"));
            Assert.assertFalse(error, error.contains("password"));
        }
        TileRequest queryFailure = executor(params, Collections.emptyList(), true).getTileData(2, 2, 2);
        Assert.assertFalse(queryFailure.isSuccessIs());
        String error = new String(queryFailure.getPbfInfo().getData(), StandardCharsets.UTF_8);
        Assert.assertTrue(error.contains("LABEL_POINT"));
        Assert.assertFalse(error.contains("jdbc:"));
        Assert.assertFalse(error.contains("sensitive-password"));
        Assert.assertFalse(error.contains("SELECT"));
    }

    @Test
    public void pagedDerivedQueryFailureCannotMasqueradeAsSuccessfulEmptyTile() {
        TileRequestParams params = params(MvtGeometryMode.LABEL_POINT, 3857, false);
        PostgisVectorTileExecutor executor = executor(params,
                Collections.singletonList(GirAdvOneRow.ofByMap(Collections.emptyMap())), true);
        executor.setTileExecutorConfig(new TileExecutorConfig()
                .setLowLevelOptStrategy(TileExecutorConfig.LowLevelOptStrategy.PAGING).setPagingThreshold(0));
        TileRequest request = executor.getTileData(2, 2, 2);
        Assert.assertFalse("派生模式不能跳过失败页后报告成功", request.isSuccessIs());
        String error = new String(request.getPbfInfo().getData(), StandardCharsets.UTF_8);
        Assert.assertTrue(error.contains("LABEL_POINT"));
        Assert.assertFalse(error.contains("sensitive-password"));
    }

    @Test
    public void legacyHelperAndCustomTransformCompileAndRunWithoutNewAbstractMethods() throws Exception {
        GirRealMvtHelper helper = new GirRealMvtHelper() {
            @Override
            public VectorTileBuilderConsumer getVectorTileBuilderConsumer(Envelope envelope, String layer,
                    int srid, TileGlobalConfig config) {
                return VectorTileBuilderConsumerByJts.create(envelope, layer, srid, config);
            }
        };
        TileRequestParams params = params(MvtGeometryMode.ORIGINAL, 3857, false);
        TileGlobalConfig config = new TileGlobalConfig().setTileRequestParams(params);
        Envelope envelope = AdvMvtTileUtils.getTileRect(2, 2, 2, 3857);
        VectorTileBuilderConsumer builder = helper.getVectorTileBuilderConsumer(envelope, "features", 3857, config);
        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        Geometry original = reader.read("POINT (1000000 -1000000)");
        values.put("geom", original);
        values.put("id", "old-helper");
        GirAdvOneRow row = GirAdvOneRow.ofByMap(values);
        builder.setCustomTransformConsumer((feature, global) -> {
            feature.put("扩展属性", "旧扩展仍然有效");
            feature.getGeometry("geom").getCoordinate().x = 2000000;
        });
        builder.accept(row);
        VectorTileDecoder decoder = new VectorTileDecoder();
        decoder.setAutoScale(false);
        List<VectorTileDecoder.Feature> decoded = decoder.decode(builder.build()).asList();
        Assert.assertEquals(1, decoded.size());
        Assert.assertEquals("旧扩展仍然有效", decoded.get(0).getAttributes().get("扩展属性"));
        Assert.assertFalse(row.containsKey("扩展属性"));
        Assert.assertEquals(1000000, original.getCoordinate().x, 0);
        Assert.assertTrue(helper.checkTileRequestParams(params, "features").isSuccess());
        VectorTileBuilderConsumer withoutConfig = VectorTileBuilderConsumerByJts.create(
                envelope, "legacy-no-config", 3857, null);
        withoutConfig.accept(row);
        Assert.assertEquals(1, decoder.decode(withoutConfig.build()).asList().size());
    }

    private static TileRequestParams params(MvtGeometryMode mode, int sourceSrid, boolean geographic) {
        TileRequestParams params = new TileRequestParams();
        params.setDsId("memory-fixture");
        params.setSchemaName("public");
        params.setTbNameOrSql("source");
        params.setSrid(Integer.toString(sourceSrid));
        params.setGeomFieldName("geom");
        params.setKeepFieldList(Arrays.asList("id", "名称"));
        params.setGeometryMode(mode);
        params.setGeoIs(geographic);
        return params;
    }

    private static GirAdvOneRow sourceRow(Object id, Geometry geometry) {
        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        values.put("id", id);
        values.put("名称", "同名区域");
        values.put("geo_root", Base64.encode(new WKBWriter().write(geometry)));
        return GirAdvOneRow.ofByMap(values);
    }

    private static PostgisVectorTileExecutor executor(TileRequestParams params, List<GirAdvOneRow> rows,
            boolean failQuery) {
        return new PostgisVectorTileExecutor(params, "features", query(rows, failQuery)) {
            @Override
            public String getExecSql(TileExecParams ignored) {
                return "SELECT full_source_geometry";
            }
        };
    }

    private static IAdvExecutor query(List<GirAdvOneRow> rows, boolean failQuery) {
        return (IAdvExecutor) Proxy.newProxyInstance(IAdvExecutor.class.getClassLoader(),
                new Class<?>[]{IAdvExecutor.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if ("bSelectList".equals(name)) {
                        if (failQuery) {
                            throw new IllegalStateException("jdbc:postgresql://internal/db password=sensitive-password SELECT secret");
                        }
                        return rows;
                    }
                    if ("pCount".equals(name)) {
                        return (long) rows.size();
                    }
                    if ("tbTableIsSqlView".equals(name)) {
                        return args[0].toString().toLowerCase().startsWith("select");
                    }
                    if ("tbRemoveSqlSpaces".equals(name)) {
                        return args[0];
                    }
                    if ("tbGetTableNameWithSchema".equals(name)) {
                        return args[1] + "." + args[0];
                    }
                    if ("tbBuildAsTable".equals(name)) {
                        return args[0] + " AS " + args[1];
                    }
                    if ("tbQuoteFieldName".equals(name)) {
                        return "\"" + args[0] + "\"";
                    }
                    if ("toString".equals(name)) {
                        return "MemoryQueryFixture";
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    if (method.getReturnType() == long.class) {
                        return 0L;
                    }
                    return null;
                });
    }

    private static List<VectorTileDecoder.Feature> decode(TileRequest request) throws Exception {
        byte[] bytes = request.getPbfInfo().getData();
        if (bytes == null || bytes.length == 0) {
            return Collections.emptyList();
        }
        VectorTileDecoder decoder = new VectorTileDecoder();
        decoder.setAutoScale(false);
        return decoder.decode(bytes).asList();
    }

    private static void assertWorldPoint(VectorTileDecoder.Feature feature, Envelope envelope,
            double expectedX, double expectedY) {
        Assert.assertEquals(0, feature.getGeometry().getDimension());
        Coordinate coordinate = feature.getGeometry().getCoordinate();
        Assert.assertEquals(expectedX, envelope.getMinX() + coordinate.x / feature.getExtent() * envelope.getWidth(),
                envelope.getWidth() / feature.getExtent());
        Assert.assertEquals(expectedY, envelope.getMaxY() - coordinate.y / feature.getExtent() * envelope.getHeight(),
                envelope.getHeight() / feature.getExtent());
    }
}
