package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.config.ZipReadOptions;
import cn.geoair.map.tile.forge.core.utils.ExtractLockUtils;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.support.local.LocalZip3DTileStorageSupport;
import cn.geoair.map.tile.forge.core.zip.cache.SQLiteLayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.LayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.TileCentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.CentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.EocdInfo;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.ResultSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

public class ZipOnDemandTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private String previous;
    private Path source;
    private GirLayerConfigContext context;
    private final ZipFixtureHelper helper = new ZipFixtureHelper();
    private final CountingZipHandler handler = new CountingZipHandler();

    @Before public void setup() throws Exception {
        previous = TileTempPathConfig.getInstance().getTempPath();
        TileTempPathConfig.getInstance().setTempPath(folder.getRoot().toString());
        source = folder.getRoot().toPath().resolve("中文 + 空格.zip");
        context = new GirLayerConfigContext().setDataId("source").setStorageType(GirStorageType.LOCAL_ZIP)
                .setMapTileType(GirMapTileType.TILE_3D).setObjectKey(source.toString());
        archive("Data/tileset.json", "Data/模型/a+b 1.glb", "old model");
    }
    @After public void restore() { TileTempPathConfig.getInstance().setTempPath(previous); }

    private void archive(String metadata, String model, String content) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(source))) {
            for (String path : new String[]{metadata, model}) {
                zip.putNextEntry(new ZipEntry(path)); zip.write(content.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
        }
    }

    private LocalZip3DTileStorageSupport support() {
        return new LocalZip3DTileStorageSupport(helper) {
            @Override public ICompressionHandler getICompressionHandler() { return handler; }
        };
    }

    @Test public void noIndexAndUnavailableIndexBothReadTheSource() throws Exception {
        helper.broken = true;
        LocalZip3DTileStorageSupport support = support();
        assertTrue(support.getTileData(context, "tileset.json", "", "").isExists());
        assertArrayEquals("old model".getBytes(StandardCharsets.UTF_8), support.getTileData(context, "模型/a+b 1.glb", "", "").getBytes());
        assertEquals("索引故障短期内只检查一次", 1, helper.lookups.get());
        assertFalse(Files.exists(folder.getRoot().toPath().resolve("sql_lite_meta/source_tiles.sqlite")));
    }

    @Test public void outerRootAndExplicitPrefixKeepRelativeModelPaths() throws Exception {
        archive("tileset.json", "Data/模型/a+b 1.glb", "outside root");
        context.setTilePathPrefix("Data");
        LocalZip3DTileStorageSupport support = support();
        assertEquals("", support.preCheckZipAndGetRoot(context, handler).getRootPath());
        assertTrue(support.getTileData(context, "tileset.json", "", "").isExists());
        assertTrue(support.getTileData(context, "Data/模型/a+b 1.glb", "", "").isExists());
        assertFalse(support.getTileData(context, "模型/a+b 1.glb", "", "").isExists());
    }

    @Test public void concurrentFirstRequestsExtractOnlyOnce() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            List<Future<TileRequest>> requests = new ArrayList<>();
            for (int i = 0; i < 24; i++) requests.add(pool.submit(() -> support.getTileData(context, "模型/a+b 1.glb", "", "")));
            for (Future<TileRequest> request : requests) assertEquals("old model", new String(request.get(10, TimeUnit.SECONDS).getBytes(), StandardCharsets.UTF_8));
            assertEquals(1, handler.extractions.get());
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test public void failedExtractionLeavesNoPartialFileAndCanRetry() throws Exception {
        LocalZip3DTileStorageSupport support = support(); handler.fail = true;
        try { support.getTileData(context, "模型/a+b 1.glb", "", ""); fail("应报告提取失败"); }
        catch (ZipReadException e) { assertEquals(ZipReadFailure.EXTRACTION_FAILED, e.getFailure()); }
        try (Stream<Path> paths = Files.walk(folder.getRoot().toPath().resolve("zip_resources"))) {
            assertFalse(paths.anyMatch(Files::isRegularFile));
        }
        handler.fail = false;
        assertTrue(support.getTileData(context, "模型/a+b 1.glb", "", "").isExists());
        assertEquals(2, handler.extractions.get());
    }

    @Test public void sourceReplacementNeedsExplicitRebuildWhileCachedPrecacheStillSkips() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        support.preCacheCentralDir(context);
        assertTrue(support.getTileData(context, "模型/a+b 1.glb", "", "").isExists());
        int scanned = handler.scans.get();
        archive("Changed/tileset.json", "Changed/模型/a+b 1.glb", "new model");
        Files.setLastModifiedTime(source, FileTime.fromMillis(System.currentTimeMillis() + 10000));
        // 持久索引仅信任CACHED，不依据新ZIP元信息自动判断过期或重建。
        support.preCacheCentralDir(context);
        assertEquals(scanned, handler.scans.get());
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
            assertEquals(SQLiteLayerPerFileDao.CacheStatus.CACHED, index.getCacheStatus());
            assertEquals("Data/模型/a+b 1.glb", index.findReadyByFileName("模型/a+b 1.glb").getName());
        }
        support.rebuildCentralDir(context);
        assertTrue(handler.scans.get() > scanned);
        assertEquals("new model", new String(support.getTileData(context, "模型/a+b 1.glb", "", "").getBytes(), StandardCharsets.UTF_8));
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
            assertEquals("Changed/模型/a+b 1.glb", index.findReadyByFileName("模型/a+b 1.glb").getName());
        }
    }

    @Test public void completeCachedIndexWithoutASourceMarkerAvoidsDirectorySearch() throws Exception {
        support().preCacheCentralDir(context);
        handler.scans.set(0); handler.searches.set(0);
        assertTrue(support().getTileData(context, "模型/a+b 1.glb", "", "").isExists());
        assertEquals(0, handler.scans.get()); assertEquals(0, handler.searches.get());
    }

    @Test public void missingIsShortCachedButBrokenArchiveIsAnError() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        assertFalse(support.getTileData(context, "missing.glb", "", "").isExists());
        int searches = handler.searches.get();
        assertFalse(support.getTileData(context, "missing.glb", "", "").isExists());
        assertEquals(searches, handler.searches.get());
        Files.write(source, new byte[]{1, 2, 3});
        try { support.getTileData(context, "tileset.json", "", ""); fail("损坏归档不能当成资源不存在"); }
        catch (ZipReadException e) { assertEquals(ZipReadFailure.INVALID_ARCHIVE, e.getFailure()); }
    }

    @Test public void sourceChangedDuringExtractionDoesNotPublish() throws Exception {
        handler.mutate = true;
        try { support().getTileData(context, "tileset.json", "", ""); fail("不应发布旧源的文件"); }
        catch (ZipReadException e) { assertEquals(ZipReadFailure.SOURCE_CHANGED, e.getFailure()); }
        try (Stream<Path> files = Files.walk(folder.getRoot().toPath().resolve("zip_resources"))) { assertFalse(files.anyMatch(Files::isRegularFile)); }
    }

    @Test public void pathTraversalAndWindowsAbsolutePathsAreRejected() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        for (String path : new String[]{"../tileset.json", "a/../../x", "/x", "C:/x", "a\\x"}) {
            try { support.getTileData(context, path, "", ""); fail(path); }
            catch (ZipReadException e) { assertEquals(ZipReadFailure.INVALID_PATH, e.getFailure()); }
        }
    }

    @Test public void malformedArchivePathsCannotBeNormalizedIntoValidResources() throws Exception {
        archive("Data/tileset.json", "Data/../escaped.glb", "unsafe");
        try { support().getTileData(context, "tileset.json", "", ""); fail("非法ZIP条目必须拒绝"); }
        catch (ZipReadException e) { assertEquals(ZipReadFailure.INVALID_ARCHIVE, e.getFailure()); }
    }

    @Test public void multipleSiblingRootsRequireAnExplicitPrefix() throws Exception {
        archive("a/tileset.json", "b/tileset.json", "ambiguous");
        try { support().getTileData(context, "tileset.json", "", ""); fail("不能任意选择同级数据集"); }
        catch (ZipReadException e) { assertEquals(ZipReadFailure.ROOT_NOT_FOUND, e.getFailure()); }
        context.setTilePathPrefix("a");
        assertTrue(support().getTileData(context, "tileset.json", "", "").isExists());
    }

    @Test public void resourceWaitTimesOutAndThreadInterruptionIsPreserved() throws Exception {
        LocalZip3DTileStorageSupport support = support();
        ZipResourceReader resources = new ZipResourceReader(support);
        String key = resources.directory(context).resolve("tileset.json").toString();
        ZipReadOptions options = ZipReadOptions.getInstance(); long previousTimeout = options.getLockTimeoutMillis();
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> holder = pool.submit(() -> {
            try { ExtractLockUtils.withLock(key, () -> { held.countDown(); release.await(); return null; }); }
            catch (Exception e) { throw new IllegalStateException(e); }
        });
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS)); options.setLockTimeoutMillis(20);
            try { support.getTileData(context, "tileset.json", "", ""); fail("等待应超时"); }
            catch (ZipReadException e) { assertEquals(ZipReadFailure.WAIT_TIMEOUT, e.getFailure()); }
            Thread.currentThread().interrupt();
            try { support.getTileData(context, "tileset.json", "", ""); fail("中断应终止读取"); }
            catch (ZipReadException e) { assertEquals(ZipReadFailure.INTERRUPTED, e.getFailure()); assertTrue(Thread.currentThread().isInterrupted()); }
            finally { Thread.interrupted(); }
        } finally {
            options.setLockTimeoutMillis(previousTimeout); release.countDown(); holder.get(5, TimeUnit.SECONDS);
            pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void oldCachedIndexWithoutAMarkerIsReadOnlyAndRebuiltOnlyExplicitly() throws Exception {
        try (SQLiteLayerPerFileDao index = new SQLiteLayerPerFileDao(context.getDataId())) {
            createLegacyCachedIndex(index);String originalSchema = sqliteSchema(index);
            LocalZip3DTileStorageSupport support = support();handler.scans.set(0);handler.searches.set(0);
            assertTrue(support.getTileData(context, "tileset.json", "", "").isExists());
            assertEquals(0, handler.scans.get()); assertEquals(0, handler.searches.get());
            assertNotNull(index.findReadyByFileName("tileset.json"));
            assertEquals("只读请求不得补字段或创建archive_source", originalSchema, sqliteSchema(index));
            support.preCacheCentralDir(context);
            assertEquals("CACHED普通预缓存不能隐式重建", 0, handler.scans.get());
            // 普通预缓存沿用旧CRC补列逻辑；只读请求与预缓存的结构约束分别验证。
            try (Connection db = sqliteConnection(index);Statement sql = db.createStatement()) {
                try (ResultSet result = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='archive_source'")) {
                    assertTrue(result.next()); assertEquals("预缓存不得创建源标识表", 0, result.getInt(1));
                }
                for (String table : new String[]{"cache_status", "tile_central_directory"}) {
                    try (ResultSet result = sql.executeQuery("PRAGMA table_info(" + table + ")")) {
                        while (result.next()) assertNotEquals("预缓存不得补充源版本字段", "source_version", result.getString("name"));
                    }
                }
            }
            support.rebuildCentralDir(context);
            assertTrue(handler.scans.get() > 0);assertNotNull(index.findReadyByFileName("tileset.json"));
            try (Connection db = sqliteConnection(index);Statement sql = db.createStatement()) {
                try (ResultSet result = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='archive_source'")) {
                    assertTrue(result.next()); assertEquals(0, result.getInt(1));
                }
                try (ResultSet result = sql.executeQuery("PRAGMA table_info(cache_status)")) {
                    while(result.next())assertNotEquals("source_version", result.getString("name"));
                }
                try (ResultSet result = sql.executeQuery("EXPLAIN QUERY PLAN SELECT * FROM tile_central_directory WHERE file_name='tileset.json'")) {
                    boolean indexed = false;
                    while (result.next()) indexed |= result.getString(4).contains("idx_tile_directory_file_name");
                    assertTrue("显式重建后文件名查询必须命中索引", indexed);
                }
            }
        }
    }

    @Test public void aMissingEntryDoesNotDisableOtherReadyLookupsOrRestoreWholeIndexes() throws Exception {
        support().preCacheCentralDir(context);handler.searches.set(0);
        ZipFixtureHelper readOnlyHelper = new ZipFixtureHelper() {
            @Override public LayerPerFileDao getLayerPerFileDao(GirLayerConfigContext current) {
                return new SQLiteLayerPerFileDao(current.getDataId()) {
                    @Override public boolean cacheEnableIs(GirLayerConfigContext ignored) {throw new AssertionError("请求线程不能恢复整份索引");}
                    @Override public String getArchiveVersion() {throw new AssertionError("请求线程不能读取已移除的源标识");}
                };
            }
        };
        LocalZip3DTileStorageSupport support = new LocalZip3DTileStorageSupport(readOnlyHelper) {
            @Override public ICompressionHandler getICompressionHandler() {return handler;}
        };
        assertFalse(support.getTileData(context, "missing.glb", "", "").isExists());
        int searchesAfterMiss = handler.searches.get();assertTrue(searchesAfterMiss > 0);
        assertEquals("old model", new String(support.getTileData(context, "模型/a+b 1.glb", "", "").getBytes(), StandardCharsets.UTF_8));
        assertTrue(support.getTileData(context, "tileset.json", "", "").isExists());
        assertEquals("单条缺失不能把整份就绪索引标为不可用", searchesAfterMiss, handler.searches.get());
    }

    private void createLegacyCachedIndex(SQLiteLayerPerFileDao index) throws Exception {
        EocdInfo directory = handler.parseEocd(handler.getFileSize(source.toString()), source.toString());
        try (Connection db = sqliteConnection(index);Statement sql = db.createStatement()) {
            sql.execute("CREATE TABLE tile_central_directory(id INTEGER PRIMARY KEY AUTOINCREMENT,local_header_offset BIGINT NOT NULL,data_offset BIGINT,compression_method BIGINT NOT NULL,compressed_size BIGINT NOT NULL,uncompressed_size BIGINT NOT NULL,name TEXT,entry_size INTEGER NOT NULL,directory_is BOOLEAN NOT NULL,xyz_path TEXT,x TEXT,y TEXT,z TEXT,file_name TEXT)");
            sql.execute("CREATE TABLE cache_status(id INTEGER PRIMARY KEY AUTOINCREMENT,layer_name TEXT UNIQUE NOT NULL,cache_status TEXT NOT NULL,cache_time TIMESTAMP,cache_size BIGINT,last_update TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            sql.execute("INSERT INTO cache_status(layer_name,cache_status) VALUES('source','CACHED')");
            try (PreparedStatement insert = db.prepareStatement("INSERT INTO tile_central_directory(local_header_offset,data_offset,compression_method,compressed_size,uncompressed_size,name,entry_size,directory_is,file_name) VALUES(?,?,?,?,?,?,?,?,?)")) {
                for(String relative:new String[]{"tileset.json","模型/a+b 1.glb"}) {
                    CentralDirectoryModel entry = handler.findEntryInCentralDir(directory, "Data/" + relative, source.toString());
                    assertNotNull(entry);insert.setLong(1,entry.getLocalHeaderOffset());insert.setObject(2,entry.getDataOffset());
                    insert.setLong(3,entry.getCompressionMethod());insert.setLong(4,entry.getCompressedSize());insert.setLong(5,entry.getUncompressedSize());
                    insert.setString(6,entry.getName());insert.setInt(7,entry.getEntrySize());insert.setBoolean(8,false);insert.setString(9,relative);insert.executeUpdate();
                }
            }
        }
    }

    private Connection sqliteConnection(SQLiteLayerPerFileDao index) throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:" + Paths.get(index.getTableName()).toUri());
    }

    private String sqliteSchema(SQLiteLayerPerFileDao index) throws Exception {
        StringBuilder result = new StringBuilder();
        try (Connection db = sqliteConnection(index);Statement sql = db.createStatement();
             ResultSet row = sql.executeQuery("SELECT type,name,sql FROM sqlite_master ORDER BY type,name")) {
            while(row.next())result.append(row.getString(1)).append('|').append(row.getString(2)).append('|').append(row.getString(3)).append('\n');
        }
        return result.toString();
    }
}
