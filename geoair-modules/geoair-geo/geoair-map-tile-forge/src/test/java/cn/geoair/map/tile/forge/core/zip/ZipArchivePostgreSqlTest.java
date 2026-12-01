package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.dynamic.adv.query.dialect.pg.AdvExecutorPG;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.zip.cache.PostgreSQLLayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.TileCentralDirectoryModel;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.Collections;
import java.util.logging.Logger;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** 可选真实PG测试，每次使用独立schema，不复用业务表。连接参数只从测试环境读取。 */
public class ZipArchivePostgreSqlTest {
    private String url, user, password, schema;
    private AdvExecutorPG executor;

    @Before public void setup() throws Exception {
        url = setting("geoair.zip.pg.url", "GEOAIR_ZIP_PG_URL");
        assumeTrue("未配置本轮隔离PG，跳过真实数据库回归", url != null && !url.isEmpty());
        user = setting("geoair.zip.pg.user", "GEOAIR_ZIP_PG_USER");
        password = setting("geoair.zip.pg.password", "GEOAIR_ZIP_PG_PASSWORD");
        schema = "zip_rebuild_" + Long.toUnsignedString(System.nanoTime(), 36);
        try (Connection connection = DriverManager.getConnection(url, user, password); Statement sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
        }
        executor = new AdvExecutorPG(new RebuildPgDataSource(url, user, password, schema));
        executor.setSchemaNameGetterFunction(() -> schema);
    }

    @After public void cleanup() throws Exception {
        if (schema == null) return;
        try (Connection connection = DriverManager.getConnection(url, user, password); Statement sql = connection.createStatement()) {
            sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test public void rebuildReplacesCurrentRowsAndCrcUsingOnlyTheReadyStatus() throws Exception {
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "source")) {
            index.doPreCacheStart();
            index.batchInsert(Collections.singletonList(entry("old/model.glb", 100L)));
            assertNull(index.findReadyByFileName("model.glb"));
            index.doPreCacheEnd();
            assertEquals(Long.valueOf(100), index.findReadyByFileName("model.glb").getCrc32());
            index.doPreCacheStart();
            assertNull(index.findReadyByFileName("model.glb"));
            assertNull(index.findByFileName("model.glb"));
            index.batchInsert(Collections.singletonList(entry("new/model.glb", 200L)));
            index.doPreCacheEnd();
            assertTrue(index.cacheEnableIs(new GirLayerConfigContext().setDataId("source")));
            TileCentralDirectoryModel current = index.findReadyByFileName("model.glb");
            assertEquals("new/model.glb", current.getName());
            assertEquals(Long.valueOf(200), current.getCrc32());
            assertNull(index.findReadyByFileName("missing.glb"));
            assertEquals(1L, executor.bSelectNumber("SELECT COUNT(*) FROM " + index.getTableName()).longValue());
            assertNoSourceMarkerSchema();
        }
    }

    @Test public void failedBuildIsUnreadableAndCanRetryFromEmptyCurrentIndex() throws Exception {
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "failed")) {
            index.doPreCacheStart(); index.insert(entry("partial/model.glb", null));
            TileCentralDirectoryModel nullable = index.findByFileName("model.glb");
            assertNotNull(nullable); assertNull(nullable.getDataOffset()); assertNull(nullable.getCrc32());
            index.doPreCacheFailed();
            assertFalse(index.cacheEnableIs(new GirLayerConfigContext()));
            assertNull(index.findReadyByFileName("model.glb"));
            index.doPreCacheStart(); index.insert(entry("ready/model.glb", 2L));
            index.doPreCacheEnd();
            assertNotNull(index.findReadyByFileName("model.glb"));
            assertEquals(1L, executor.bSelectNumber("SELECT COUNT(*) FROM " + index.getTableName()).longValue());
            index.delCache();
            assertEquals(0L, executor.bSelectNumber("SELECT COUNT(*) FROM " + index.getTableName()).longValue());
            assertNull(index.findReadyByFileName("model.glb"));
            assertNoSourceMarkerSchema();
        }
    }

    @Test public void legacyCacheWithoutAMarkerIsReadyAndOnlyTheCrcColumnMayBeUpgraded() throws Exception {
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "legacy")) {
            index.doPreCacheStart(); index.insert(entry("legacy/model.glb", 3L)); index.doPreCacheEnd();
        }
        executor.dExecuteDDL("ALTER TABLE tile_central_directory_legacy DROP COLUMN crc32", "tile_central_directory_legacy", "准备旧缓存条目夹具");
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "legacy")) {
            TileCentralDirectoryModel old = index.findReadyByFileName("model.glb");
            assertNotNull(old); assertEquals("legacy/model.glb", old.getName()); assertNull(old.getCrc32());
            assertEquals(1, columnCount(index.getTableName(), "crc32"));
            assertNoSourceMarkerSchema();
            index.doPreCacheStart(); index.insert(entry("rebuilt/model.glb", 4L)); index.doPreCacheEnd();
            assertEquals(Long.valueOf(4), index.findReadyByFileName("model.glb").getCrc32());
            assertNoSourceMarkerSchema();
        }
    }

    @SuppressWarnings("deprecation")
    @Test public void deprecatedMarkerMethodsAreNoOpsAndTheOldLookupBridgesToTheReadyStatus() throws Exception {
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "compatibility")) {
            index.doPreCacheStart(); index.insert(entry("compat/model.glb", 5L));
            index.setArchiveVersion("ignored-before-ready");
            assertNull(index.getArchiveVersion()); assertNull(index.findReadyByFileName("ignored", "model.glb"));
            index.doPreCacheEnd(); index.setArchiveVersion("another-ignored-value");
            assertEquals("compat/model.glb", index.findReadyByFileName("unrelated-source", "model.glb").getName());
            assertEquals("compat/model.glb", index.findReadyByFileName(null, "model.glb").getName());
            assertNull(index.getArchiveVersion()); assertNoSourceMarkerSchema();
        }
    }

    @SuppressWarnings("deprecation")
    @Test public void legacySourceVersionColumnIsRetainedAndNeverUpdatedByBuildOrFailure() throws Exception {
        try (PostgreSQLLayerPerFileDao initial = new PostgreSQLLayerPerFileDao(executor, "old_marker")) {
            initial.doPreCacheStart(); initial.insert(entry("old/model.glb", 6L)); initial.doPreCacheEnd();
        }
        // 遗留字段只由测试夹具构造；触发器禁止生产路径对该字段做任何UPDATE。
        try (Connection connection = connection(); Statement sql = connection.createStatement()) {
            sql.execute("ALTER TABLE cache_status ADD COLUMN source_version TEXT DEFAULT 'legacy-sentinel'");
            sql.execute("CREATE FUNCTION forbid_source_marker_update() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'legacy source marker must not be changed'; END; $$");
            sql.execute("CREATE TRIGGER keep_source_marker BEFORE UPDATE OF source_version ON cache_status FOR EACH ROW EXECUTE FUNCTION forbid_source_marker_update()");
        }
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "old_marker")) {
            assertEquals("old/model.glb", index.findReadyByFileName("model.glb").getName());
            index.setArchiveVersion("must-be-ignored"); assertNull(index.getArchiveVersion());
            index.doPreCacheStart(); index.insert(entry("rebuilt/model.glb", 7L)); index.doPreCacheEnd();
            assertEquals("rebuilt/model.glb", index.findReadyByFileName("model.glb").getName());
            index.doPreCacheFailed(); assertNull(index.findReadyByFileName("model.glb"));
            assertEquals(1, columnCount("cache_status", "source_version"));
            try (Connection connection = connection(); Statement sql = connection.createStatement();
                 ResultSet row = sql.executeQuery("SELECT source_version FROM cache_status WHERE layer_name='old_marker'")) {
                assertTrue(row.next()); assertEquals("legacy-sentinel", row.getString(1));
            }
        }
    }

    private Connection connection() throws SQLException {
        Connection connection = DriverManager.getConnection(url, user, password); connection.setSchema(schema); return connection;
    }

    private int columnCount(String table, String column) throws SQLException {
        try (Connection connection = connection(); PreparedStatement sql = connection.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?")) {
            sql.setString(1, schema); sql.setString(2, table); sql.setString(3, column);
            try (ResultSet row = sql.executeQuery()) { assertTrue(row.next()); return row.getInt(1); }
        }
    }

    private void assertNoSourceMarkerSchema() throws SQLException {
        assertEquals("新库不能创建或补充源版本字段", 0, columnCount("cache_status", "source_version"));
        try (Connection connection = connection(); PreparedStatement sql = connection.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=? AND table_name='archive_source'")) {
            sql.setString(1, schema);
            try (ResultSet row = sql.executeQuery()) { assertTrue(row.next()); assertEquals(0, row.getInt(1)); }
        }
    }

    private static String setting(String property, String environment) {
        String value = System.getProperty(property);
        return value == null ? System.getenv(environment) : value;
    }

    private static TileCentralDirectoryModel entry(String name, Long crc) {
        TileCentralDirectoryModel entry = new TileCentralDirectoryModel(0, null, 0, 3, 3, name, 46);
        entry.setFileName("model.glb"); entry.setCrc32(crc); return entry;
    }
}

/** 每次连接落在本测试独立schema，供真实adv-query执行器管理事务和关闭连接。 */
class RebuildPgDataSource implements DataSource {
    private final String url, user, password, schema;
    RebuildPgDataSource(String url, String user, String password, String schema) {
        this.url = url; this.user = user; this.password = password; this.schema = schema;
    }
    public Connection getConnection() throws SQLException { return getConnection(user, password); }
    public Connection getConnection(String username, String secret) throws SQLException {
        Connection connection = DriverManager.getConnection(url, username, secret);
        connection.setSchema(schema); return connection;
    }
    public PrintWriter getLogWriter() { return null; }
    public void setLogWriter(PrintWriter writer) { }
    public void setLoginTimeout(int seconds) { }
    public int getLoginTimeout() { return 0; }
    public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
    public <T> T unwrap(Class<T> type) throws SQLException { throw new SQLException("不支持解包"); }
    public boolean isWrapperFor(Class<?> type) { return false; }
}
