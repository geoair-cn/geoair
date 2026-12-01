package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.support.local.LocalZip3DTileStorageSupport;
import cn.geoair.map.tile.forge.core.zip.cache.SQLiteLayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.TileCentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.CentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.EocdInfo;
import cn.geoair.map.tile.forge.core.zip.decompression.DecompressionLimits;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

/** 强制重建使用同一索引文件，覆盖旧行并失效各读取器的正负缓存及正文。 */
public class ZipArchiveRebuildTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private String previous;
    private Path archive;
    private GirLayerConfigContext context;
    private final ZipFixtureHelper helper = new ZipFixtureHelper();
    private final RebuildZipHandler handler = new RebuildZipHandler();

    @Before public void setup() throws Exception {
        previous = TileTempPathConfig.getInstance().getTempPath();
        TileTempPathConfig.getInstance().setTempPath(folder.getRoot().toString());
        archive = folder.getRoot().toPath().resolve("same.zip");
        context = new GirLayerConfigContext().setDataId("rebuild").setStorageType(GirStorageType.LOCAL_ZIP)
                .setMapTileType(GirMapTileType.TILE_3D).setObjectKey(archive.toString());
        writeArchive("Old/", "old", false);
    }

    @After public void restore() { TileTempPathConfig.getInstance().setTempPath(previous); }

    @Test public void cachedPrecacheSkipsButForceRewritesExactlyOneCurrentIndexWithoutAMarker() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        support.preCacheCentralDir(context, Collections.emptyList());
        int scanned = handler.scans.get();
        support.preCacheCentralDir(context, Collections.emptyList());
        assertEquals(scanned, handler.scans.get());
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
            TileCentralDirectoryModel old = index.findByFileName("model.glb");
            assertEquals("Old/model.glb", old.getName());
            assertNotNull(old.getCrc32());
            index.insert(old);
            assertEquals(3, rows(index));
            assertNotNull(index.findReadyByFileName("model.glb"));
            assertNoArchiveSource(index);
        }
        support.rebuildCentralDir(context, Collections.emptyList());
        assertTrue(handler.scans.get() > scanned);
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
            assertEquals(2, rows(index)); assertNotNull(index.findReadyByFileName("model.glb")); assertNoArchiveSource(index);
        }
        try (Stream<Path> files = Files.list(folder.getRoot().toPath().resolve("sql_lite_meta"))) {
            assertEquals(1, files.filter(file -> file.getFileName().toString().endsWith("_tiles.sqlite")).count());
        }
    }

    @SuppressWarnings("deprecation")
    @Test public void rebuildingAndFailureLeaveLegacySourceTableAndColumnUntouched() throws Exception {
        LocalZip3DTileStorageSupport support = support();support.preCacheCentralDir(context, Collections.emptyList());
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId());
             Connection connection = DriverManager.getConnection("jdbc:sqlite:" + Paths.get(index.getTableName()).toUri());
             Statement sql = connection.createStatement()) {
            // 版本字段和表仅是遗留夹具；触发器确保新的生产SQL不再写入或删除它们。
            sql.execute("ALTER TABLE cache_status ADD COLUMN source_version TEXT DEFAULT 'legacy-status-marker'");
            sql.execute("CREATE TABLE archive_source(layer_name TEXT PRIMARY KEY,source_version TEXT NOT NULL)");
            sql.execute("INSERT INTO archive_source VALUES('rebuild','legacy-table-marker')");
            sql.execute("CREATE TRIGGER keep_legacy_status BEFORE UPDATE OF source_version ON cache_status BEGIN SELECT RAISE(ABORT,'legacy marker is read only'); END");
            for (String action : new String[]{"INSERT", "UPDATE", "DELETE"})
                sql.execute("CREATE TRIGGER keep_legacy_source_" + action.toLowerCase() + " BEFORE " + action
                        + " ON archive_source BEGIN SELECT RAISE(ABORT,'legacy source table is read only'); END");
            index.setArchiveVersion("ignored"); assertNull(index.getArchiveVersion());
            assertEquals("Old/model.glb", index.findReadyByFileName("unrelated-marker", "model.glb").getName());
            support.preCacheCentralDir(context, Collections.emptyList());
            writeArchive("New/", "new", false);support.rebuildCentralDir(context, Collections.emptyList());
            assertEquals("New/model.glb", index.findReadyByFileName("model.glb").getName());
            assertEquals("new", text(support.getTileData(context, "model.glb", "", "")));
            handler.failScan = true;
            assertThrows(IllegalStateException.class, () -> support.rebuildCentralDir(context, Collections.emptyList()));
            assertNull(index.findReadyByFileName("model.glb"));
            try (ResultSet row = sql.executeQuery("SELECT source_version FROM cache_status WHERE layer_name='rebuild'")) {
                assertTrue(row.next()); assertEquals("legacy-status-marker", row.getString(1));
            }
            try (ResultSet row = sql.executeQuery("SELECT source_version FROM archive_source WHERE layer_name='rebuild'")) {
                assertTrue(row.next()); assertEquals("legacy-table-marker", row.getString(1));
            }
        }
    }

    @Test public void forceInvalidatesAllReadersRootsEntriesMissesAndBodiesWithoutDeletingOtherCaches() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        support.preCacheCentralDir(context, Collections.emptyList());
        ZipResourceReader first = new ZipResourceReader(support), second = new ZipResourceReader(support);
        assertEquals("Old/", first.root(context).getRootPath());
        assertEquals("Old/", second.root(context).getRootPath());
        assertEquals("old", text(first.readTile(context, "model.glb")));
        assertEquals("old", text(second.readTile(context, "model.glb")));
        assertFalse(first.readTile(context, "added.glb").isExists());
        assertFalse(second.readTile(context, "added.glb").isExists());
        Path other = folder.getRoot().toPath().resolve("zip_resources").resolve(String.join("", Collections.nCopies(64, "f")));
        Files.createDirectories(other); Files.write(other.resolve("keep.bin"), new byte[]{9});
        writeArchive("New/", "new", true);
        support.rebuildCentralDir(context, Collections.emptyList());
        assertTrue(Files.isRegularFile(other.resolve("keep.bin")));
        for (ZipResourceReader reader : new ZipResourceReader[]{first, second}) {
            assertEquals("New/", reader.root(context).getRootPath());
            assertEquals("new", text(reader.readTile(context, "model.glb")));
            assertEquals("new", text(reader.readTile(context, "added.glb")));
        }
    }

    @Test public void completingIndexClearsUnavailableIndexCacheInExistingReader() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        ZipResourceReader reader = new ZipResourceReader(support);
        assertTrue(reader.readTile(context, "tileset.json").isExists());
        support.rebuildCentralDir(context, Collections.emptyList());
        handler.searches.set(0);
        assertTrue(reader.readTile(context, "model.glb").isExists());
        assertEquals(0, handler.searches.get());
    }

    @Test public void failedForceDoesNotLeaveCurrentIndexReadyAndRetryDoesNotAppend() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        support.preCacheCentralDir(context, Collections.emptyList());
        handler.failScan = true;
        try { support.rebuildCentralDir(context, Collections.emptyList()); fail("失败不能伪装为索引就绪"); }
        catch (IllegalStateException expected) { assertNotNull(expected.getCause()); }
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
            assertEquals(SQLiteLayerPerFileDao.CacheStatus.CACHE_FAILED, index.getCacheStatus());
            assertNull(index.findReadyByFileName("model.glb"));
            assertNoArchiveSource(index);
            assertEquals(0, rows(index));
        }
        handler.failScan = false;
        support.rebuildCentralDir(context, Collections.emptyList());
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) { assertEquals(2, rows(index)); }
    }

    @Test public void perCallLimitRejectsEntryBeforeExtractionWithoutChangingGlobalLimits() throws Exception {
        ZipResourceReader reader = new ZipResourceReader(support());
        long compressed = DecompressionLimits.getMaxCompressedEntrySize(), expanded = DecompressionLimits.getMaxDecompressedEntrySize();
        try { reader.readTile(context, "model.glb", 2); fail("应在提取前拒绝超限声明"); }
        catch (ZipReadException expected) { assertTrue(expected.getMessage().contains("上限")); }
        assertEquals(0, handler.extractions.get());
        assertEquals("old", text(reader.readTile(context, "model.glb", 16)));
        assertEquals(compressed, DecompressionLimits.getMaxCompressedEntrySize());
        assertEquals(expanded, DecompressionLimits.getMaxDecompressedEntrySize());
    }

    @Test public void cachedBodyMustPassTheSamePerCallLimitBeforeLoadingBytes() throws Exception {
        ZipResourceReader reader = new ZipResourceReader(support());
        assertTrue(reader.readTile(context, "model.glb").isExists());
        Files.write(reader.directory(context).resolve("model.glb"), new byte[64]);
        try { reader.readTile(context, "model.glb", 16); fail("缓存正文同样须限制大小"); }
        catch (ZipReadException expected) { assertNotNull(expected.getCause()); }
        assertEquals(1, handler.extractions.get());
        assertEquals(64, reader.readTile(context, "model.glb").getBytes().length);
    }

    @Test public void handlerCannotPublishBodyLargerThanThePerCallLimit() throws Exception {
        LocalZip3DTileStorageSupport support = new LocalZip3DTileStorageSupport(helper) {
            private final ICompressionHandler oversized = new RebuildZipHandler() {
                @Override public void readAndDecompressEntryToLocal(CentralDirectoryModel entry, String source, String output) throws IOException {
                    Files.write(Paths.get(output), new byte[17]);
                }
            };
            @Override public ICompressionHandler getICompressionHandler() { return oversized; }
        };
        ZipResourceReader reader = new ZipResourceReader(support);
        try { reader.readTile(context, "model.glb", 16); fail("实际输出超限不能发布缓存文件"); }
        catch (ZipReadException expected) { assertNotNull(expected.getCause()); }
        Path cache = reader.directory(context);
        assertFalse(Files.exists(cache.resolve("model.glb")));
        try (Stream<Path> files = Files.list(cache)) { assertFalse(files.anyMatch(Files::isRegularFile)); }
    }

    @Test(timeout = 15000) public void forceWaitsForInFlightExtractionBeforeRemovingItsOldBody() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        handler.blockExtraction = true;
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<TileRequest> reading = workers.submit(() -> support.getTileData(context, "model.glb", "", ""));
            assertTrue(handler.extracted.await(5, TimeUnit.SECONDS));
            writeArchive("New/", "new", false);
            CountDownLatch rebuilding = new CountDownLatch(1);
            Future<?> rebuild = workers.submit(() -> { rebuilding.countDown(); support.rebuildCentralDir(context, Collections.emptyList()); });
            assertTrue(rebuilding.await(5, TimeUnit.SECONDS));
            assertFalse(rebuild.isDone());
            handler.release.countDown();
            assertEquals("old", text(reading.get(5, TimeUnit.SECONDS)));
            rebuild.get(5, TimeUnit.SECONDS);
            assertEquals("new", text(support.getTileData(context, "model.glb", "", "")));
        } finally {
            handler.release.countDown(); workers.shutdownNow(); assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private LocalZip3DTileStorageSupport support() {
        return new LocalZip3DTileStorageSupport(helper) {
            @Override public ICompressionHandler getICompressionHandler() { return handler; }
        };
    }

    private void writeArchive(String prefix, String content, boolean added) throws Exception {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String name : added ? new String[]{"tileset.json", "model.glb", "added.glb"} : new String[]{"tileset.json", "model.glb"}) {
                output.putNextEntry(new ZipEntry(prefix + name));
                output.write(content.getBytes(StandardCharsets.UTF_8)); output.closeEntry();
            }
        }
    }

    private static String text(TileRequest tile) { return new String(tile.getBytes(), StandardCharsets.UTF_8); }

    private static long rows(SQLiteLayerPerFileDao index) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + Paths.get(index.getTableName()).toUri());
             Statement sql = connection.createStatement(); ResultSet result = sql.executeQuery("SELECT COUNT(*) FROM tile_central_directory")) {
            assertTrue(result.next()); return result.getLong(1);
        }
    }

    private static void assertNoArchiveSource(SQLiteLayerPerFileDao index) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + Paths.get(index.getTableName()).toUri());
             Statement sql = connection.createStatement()) {
            try (ResultSet tables = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='archive_source'")) {
                assertTrue(tables.next()); assertEquals("新索引不应创建源标识表", 0, tables.getInt(1));
            }
            try (ResultSet columns = sql.executeQuery("PRAGMA table_info(cache_status)")) {
                while (columns.next()) assertNotEquals("source_version", columns.getString("name"));
            }
        }
    }
}

/** 固定源元信息，验证显式重建即使源身份不变也能清除旧缓存。 */
class RebuildZipHandler extends CountingZipHandler {
    volatile boolean failScan, blockExtraction;
    final CountDownLatch extracted = new CountDownLatch(1), release = new CountDownLatch(1);
    @Override public String getSourceVersion(String source) { return "same-source"; }
    @Override public void scanAllEntries(EocdInfo eocd, String source, TerminatingConsumer<CentralDirectoryModel> consumer) throws IOException {
        if (failScan) throw new IOException("模拟重建扫描失败");
        super.scanAllEntries(eocd, source, consumer);
    }
    @Override public void readAndDecompressEntryToLocal(CentralDirectoryModel entry, String source, String output) throws IOException {
        super.readAndDecompressEntryToLocal(entry, source, output);
        if (blockExtraction) {
            blockExtraction = false; extracted.countDown();
            try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("等待测试释放读取超时"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        }
    }
}
