package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.dynamic.mvt.tools.model.MvtLayerMetadata;
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.pbf.PbfTileReader;
import cn.geoair.map.tile.forge.core.zip.cache.SQLiteLayerPerFileDao;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** 可选真实大包验收；只读原ZIP，在临时目录建立完整索引并逐片核对49个已留存样本。 */
public class PbfRealArchiveAcceptanceTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void indexesOriginalArchiveAndMatchesAllRecordedSamples() throws Exception {
        String archivePath = System.getProperty("pbf.real.archive");
        Assume.assumeTrue("设置pbf.real.archive后执行真实样包验收", archivePath != null && !archivePath.isEmpty());
        Path archive = Paths.get(archivePath);
        assertTrue("真实样包必须是本地普通文件", Files.isRegularFile(archive));
        JSONObject evidence = readEvidence();
        long originalBytes = Files.size(archive);
        FileTime originalModified = Files.getLastModifiedTime(archive);
        assertEquals(evidence.getLong("sourceFileBytes").longValue(), originalBytes);
        String previousTemp = TileTempPathConfig.getInstance().getTempPath();
        TileTempPathConfig.getInstance().setTempPath(folder.getRoot().getAbsolutePath());
        long started = System.nanoTime();
        try {
            GirLayerConfigContext context = new GirLayerConfigContext().setDataId("pbf_real_acceptance")
                    .setStorageType(GirStorageType.LOCAL_ZIP).setMapTileType(GirMapTileType.PBF_TILES)
                    .setObjectKey(archive.toString()).setTilePathPrefix(evidence.getStr("rootPath"))
                    .setFormat("pbf");
            PbfTileReader reader = new PbfTileReader(new ZipFixtureHelper());
            assertEquals(evidence.getStr("rootPath"), reader.resolveRoot(context).getRootPath());

            // 使用正式重建入口写入单份当前索引；原包、备份瓦片和附带ZIP均不展开。
            reader.rebuildIndex(context);
            final AtomicLong count = new AtomicLong();
            final Map<Integer, Long> perZoom = new LinkedHashMap<>();
            try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
                assertTrue("完整构建后索引应可用", index.cacheEnableIs(context));
                index.findAll(entry -> {
                    count.incrementAndGet();
                    Integer zoom = entry.getZAsInt();
                    Long previous = perZoom.get(zoom);
                    perZoom.put(zoom, previous == null ? 1L : previous + 1L);
                });
            }
            assertEquals(evidence.getLong("validTileCount").longValue(), count.get());
            JSONObject expectedZooms = evidence.getJSONObject("tilesPerZoom");
            assertEquals(expectedZooms.size(), perZoom.size());
            for (String zoom : expectedZooms.keySet()) {
                assertEquals("层级数量 " + zoom, expectedZooms.getLong(zoom), perZoom.get(Integer.valueOf(zoom)));
            }

            JSONArray samples = evidence.getJSONArray("samples");
            assertEquals(49, samples.size());
            for (int i = 0; i < samples.size(); i++) {
                JSONObject sample = samples.getJSONObject(i);
                String entryName = sample.getStr("entryName");
                String relative = entryName.substring(context.getTilePathPrefix().length());
                TileRequest tile = reader.readTile(context, relative);
                assertTrue("样片必须存在 " + relative, tile.isExists());
                byte[] bytes = tile.getBytes();
                assertEquals(relative, sample.getLong("zipEntryBytes").longValue(), bytes.length);
                CRC32 crc = new CRC32();
                crc.update(bytes);
                assertEquals(relative, sample.getLong("zipEntryCrc32").longValue(), crc.getValue());
                assertEquals(relative, sample.getStr("zipEntrySha256"), sha256(bytes));
                MvtTileMetadata metadata = reader.readMetadata(context, relative);
                assertNotNull(metadata);
                assertEquals(relative, sample.getBool("internalGzip"), Boolean.valueOf(metadata.isGzip()));
                assertEquals(relative, sample.getLong("pbfBytes").longValue(), metadata.getDecodedBytes());
                assertLayers(sample.getJSONArray("layers"), metadata, relative);
                assertArrayEquals("同一索引重复读取正文一致 " + relative, bytes, reader.readTile(context, relative).getBytes());
            }
            long indexBytes = Files.size(folder.getRoot().toPath().resolve("sql_lite_meta/pbf_real_acceptance_tiles.sqlite"));
            System.out.println("PBF_REAL_ACCEPTANCE indexed=" + count.get() + ", samples=" + samples.size()
                    + ", indexBytes=" + indexBytes + ", elapsedMillis=" + (System.nanoTime() - started) / 1000000L);
        } finally {
            TileTempPathConfig.getInstance().setTempPath(previousTemp);
            // 大包始终只读；用大小和修改时间检查误写，临时索引由TemporaryFolder在测试退出时删除。
            assertEquals(originalBytes, Files.size(archive));
            assertEquals(originalModified, Files.getLastModifiedTime(archive));
        }
    }

    private JSONObject readEvidence() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/pbf/mapboxTiles_4292.samples.json");
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            assertNotNull("正式样本对照资源必须存在", input);
            byte[] buffer = new byte[8192];
            int size;
            while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
            return JSONUtil.parseObj(new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private void assertLayers(JSONArray expected, MvtTileMetadata actual, String path) {
        assertEquals(path, expected.size(), actual.getLayers().size());
        for (int i = 0; i < expected.size(); i++) {
            JSONObject layer = expected.getJSONObject(i);
            MvtLayerMetadata parsed = actual.getLayers().get(i);
            assertEquals(path, layer.getStr("name"), parsed.getName());
            assertEquals(path, layer.getInt("version").intValue(), parsed.getVersion());
            assertEquals(path, layer.getInt("extent").intValue(), parsed.getExtent());
            assertEquals(path, layer.getLong("featureCount").longValue(), parsed.getFeatureCount());
            Map<String, String> fields = new LinkedHashMap<>();
            JSONObject expectedFields = layer.getJSONObject("fields");
            for (String field : expectedFields.keySet()) fields.put(field, expectedFields.getStr(field));
            assertEquals(path, fields, parsed.getFields());
            assertEquals(path, new LinkedHashSet<>(layer.getJSONArray("geometryTypes").toList(String.class)), parsed.getGeometryTypes());
        }
    }

    private String sha256(byte[] bytes) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder text = new StringBuilder();
        for (byte value : hash) {
            text.append(Character.forDigit((value & 255) >>> 4, 16));
            text.append(Character.forDigit(value & 15, 16));
        }
        return text.toString();
    }
}
