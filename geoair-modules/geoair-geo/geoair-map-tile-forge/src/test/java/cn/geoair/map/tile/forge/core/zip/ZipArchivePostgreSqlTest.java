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

    @Test public void rebuildReplacesCurrentRowsFingerprintAndCrcWithoutHistory() throws Exception {
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "source")) {
            index.doPreCacheStart();
            index.batchInsert(Collections.singletonList(entry("old/model.glb", 100L)));
            index.setArchiveVersion("same-source");
            assertNull(index.findReadyByFileName("same-source", "model.glb"));
            index.doPreCacheEnd();
            assertEquals("same-source", index.getArchiveVersion());
            assertEquals(Long.valueOf(100), index.findReadyByFileName("same-source", "model.glb").getCrc32());
            index.doPreCacheStart();
            assertNull(index.getArchiveVersion());
            assertNull(index.findByFileName("model.glb"));
            index.batchInsert(Collections.singletonList(entry("new/model.glb", 200L)));
            index.setArchiveVersion("same-source");
            index.doPreCacheEnd();
            assertTrue(index.cacheEnableIs(new GirLayerConfigContext().setDataId("source")));
            TileCentralDirectoryModel current = index.findReadyByFileName("same-source", "model.glb");
            assertEquals("new/model.glb", current.getName());
            assertEquals(Long.valueOf(200), current.getCrc32());
            assertNull(index.findReadyByFileName("other-source", "model.glb"));
            assertEquals(1L, executor.bSelectNumber("SELECT COUNT(*) FROM " + index.getTableName()).longValue());
        }
    }

    @Test public void failedBuildIsUnreadableAndCanRetryFromEmptyCurrentIndex() throws Exception {
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "failed")) {
            index.doPreCacheStart(); index.insert(entry("partial/model.glb", null));
            TileCentralDirectoryModel nullable = index.findByFileName("model.glb");
            assertNotNull(nullable); assertNull(nullable.getDataOffset()); assertNull(nullable.getCrc32());
            index.setArchiveVersion("partial"); index.doPreCacheFailed();
            assertNull(index.getArchiveVersion());
            assertFalse(index.cacheEnableIs(new GirLayerConfigContext()));
            assertNull(index.findReadyByFileName("partial", "model.glb"));
            index.doPreCacheStart(); index.insert(entry("ready/model.glb", 2L));
            index.setArchiveVersion("current"); index.doPreCacheEnd();
            assertEquals(1L, executor.bSelectNumber("SELECT COUNT(*) FROM " + index.getTableName()).longValue());
            index.delCache();
            assertEquals(0L, executor.bSelectNumber("SELECT COUNT(*) FROM " + index.getTableName()).longValue());
            assertNull(index.getArchiveVersion());
        }
    }

    @Test public void upgradesLegacyCurrentCacheColumnsAndKeepsExistingRows() throws Exception {
        new PostgreSQLLayerPerFileDao(executor, "legacy").close();
        executor.dExecuteDDL("ALTER TABLE cache_status DROP COLUMN source_version", "cache_status", "准备旧缓存状态夹具");
        executor.dExecuteDDL("ALTER TABLE tile_central_directory_legacy DROP COLUMN crc32", "tile_central_directory_legacy", "准备旧缓存条目夹具");
        try (PostgreSQLLayerPerFileDao index = new PostgreSQLLayerPerFileDao(executor, "legacy")) {
            index.doPreCacheStart(); index.insert(entry("legacy/model.glb", 3L));
            index.setArchiveVersion("legacy-source"); index.doPreCacheEnd();
            assertEquals(Long.valueOf(3), index.findReadyByFileName("legacy-source", "model.glb").getCrc32());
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
