package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.dynamic.adv.query.IAdvExecutor;
import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.tile.forge.core.zip.cache.PostgreSQLLayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.TileCentralDirectoryModel;
import org.junit.Test;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.Encoding;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * PostgreSQL 批量入口的离线调用约定。不创建 JDBC 连接，也不连接数据库。
 * 只验证显式事务调用和 COPY 文本，不代替真实 PostgreSQL 事务或索引验收。
 */
public class PostgreSqlBulkLoadContractTest {

    @Test
    public void openExistingAndEmptyBatchesNeverInitializeOrAcquireAConnection() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        PostgreSQLLayerPerFileDao dao = PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "offline");
        assertEquals("tile_central_directory_offline", dao.getTableName());
        dao.batchInsertCopy(null);
        dao.batchInsertCopy(Collections.emptyList());
        dao.close();

        for (String invalid : Arrays.asList("bad-id", "x;DROP TABLE t", "", null)) {
            try {
                PostgreSQLLayerPerFileDao.openExisting(fixture.executor, invalid);
                fail("非法数据标识必须在访问执行器之前失败");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("归档数据标识"));
            }
        }
        assertTrue("只打开与空批次不能进行任何执行器访问", fixture.executorCalls.isEmpty());
        assertEquals(0, fixture.connectionsRequested);
        assertEquals(0, fixture.copyCalls);
    }

    @Test
    public void legacyConstructorStillCreatesDirectoryIndexesAndInitialStatus() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        new PostgreSQLLayerPerFileDao(fixture.executor, "legacy");

        assertEquals(3, fixture.ddlStatements.size());
        assertTrue(fixture.ddlStatements.get(0).startsWith(
                "CREATE TABLE IF NOT EXISTS tile_central_directory_legacy"));
        assertQueryIndexes(fixture.ddlStatements.get(1), "legacy");
        assertTrue(fixture.ddlStatements.get(2).startsWith("CREATE TABLE IF NOT EXISTS cache_status"));
        assertEquals(Collections.singletonList("NOT_CACHED"), fixture.statuses);
    }

    @Test
    public void bulkPreparationDefersQueryIndexesUntilCompletionBeforePublishingCached() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        PostgreSQLLayerPerFileDao dao = PostgreSQLLayerPerFileDao.prepareForBulkLoad(
                fixture.executor, "bulk");

        assertEquals("新工作表仍保留主键", true,
                fixture.ddlStatements.get(0).contains("id BIGSERIAL PRIMARY KEY"));
        assertEquals(2, fixture.ddlStatements.size());
        assertFalse(fixture.ddlStatements.toString().contains("CREATE INDEX"));
        assertEquals(Collections.singletonList("NOT_CACHED"), fixture.statuses);

        dao.doPreCacheEnd();
        assertEquals(3, fixture.ddlStatements.size());
        assertQueryIndexes(fixture.ddlStatements.get(2), "bulk");
        assertEquals(Arrays.asList("NOT_CACHED", "CACHED"), fixture.statuses);
        assertTrue(fixture.events.indexOf("ddl:indexes") < fixture.events.indexOf("status:CACHED"));
    }

    @Test
    public void failedQueryIndexesNeverPublishCachedAndPropagateCompletionFailure() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        PostgreSQLLayerPerFileDao dao = PostgreSQLLayerPerFileDao.prepareForBulkLoad(
                fixture.executor, "failed_indexes");
        fixture.indexFailure = new IllegalStateException("离线索引创建失败");

        try {
            dao.doPreCacheEnd();
            fail("索引创建失败不能把目录标记为完成");
        } catch (IllegalStateException expected) {
            assertSame(fixture.indexFailure, expected.getCause());
            assertTrue(expected.getMessage().contains("归档索引完成状态保存失败"));
        }
        assertEquals(Arrays.asList("NOT_CACHED", "CACHE_FAILED"), fixture.statuses);
        assertFalse(fixture.statuses.contains("CACHED"));
        assertFalse(dao.cacheEnableIs(null));
    }

    @Test
    public void copyTextPreservesNullLiteralBackslashNUnicodeSeparatorsAndLargeIntegers() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        TileCentralDirectoryModel first = new TileCentralDirectoryModel(
                Long.MAX_VALUE, null, 8, 4294967296L, 9007199254740993L, "中文\\路径\t一\r\n末", 46);
        first.setXyzPath("\\N");
        first.setY("");
        first.setZ("0002");
        first.setFileName("名\\N\t.pbf");
        first.setCrc32(4294967295L);
        TileCentralDirectoryModel second = new TileCentralDirectoryModel(
                1, Long.MAX_VALUE - 1, 0, 0, 0, "plain", 46);
        second.setDirectoryIs(true);
        second.setX("17");
        second.setY("18");
        second.setZ("19");

        PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "payload")
                .batchInsertCopy(Arrays.asList(first, second));

        String expected = "9223372036854775807\t\\N\t8\t4294967296\t9007199254740993"
                + "\t中文\\\\路径\\t一\\r\\n末\t46\tfalse\t\\\\N\t\\N\t\t0002\t名\\\\N\\t.pbf\t4294967295\n"
                + "1\t9223372036854775806\t0\t0\t0\tplain\t46\ttrue\t\\N\t17\t18\t19\t\\N\t\\N\n";
        assertEquals(expected, fixture.copyText);
        assertEquals("COPY \"offline\".\"tile_central_directory_payload\""
                + " (local_header_offset,data_offset,compression_method,compressed_size,uncompressed_size,"
                + "name,entry_size,directory_is,xyz_path,x,y,z,file_name,crc32) FROM STDIN", fixture.copySql);
        String[] rows = fixture.copyText.split("\n", -1);
        assertEquals("字段内换行只能转义，不能增加记录数", 3, rows.length);
        assertEquals(14, rows[0].split("\t", -1).length);
        assertEquals("\\N", rows[0].split("\t", -1)[1]);
        assertEquals("\\\\N", rows[0].split("\t", -1)[8]);
        assertEquals("", rows[0].split("\t", -1)[10]);
        assertEquals("中文\\路径\t一\r\n末", first.getName());
        assertNull(first.getDataOffset());
    }

    @Test
    public void standaloneCopyCommitsRestoresAutoCommitAndDelegatesConnectionRelease() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "success")
                .batchInsertCopy(Collections.singletonList(entry()));

        assertEquals(Arrays.asList("getConnection", "getAutoCommit", "autoCommit:false", "unwrap",
                "getCopyAPI", "copyIn", "commit", "autoCommit:true", "connectionClose"), fixture.events);
        assertEquals(1, fixture.commits);
        assertEquals(0, fixture.rollbacks);
        assertTrue(fixture.autoCommit);
        assertReleasedThroughExecutor(fixture);
    }

    @Test
    public void standaloneCopyReadFailureRollsBackRestoresAutoCommitAndKeepsOriginalCause() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        fixture.copyFailure = new IOException("离线 COPY 正文读取失败");
        try {
            PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "io_failure")
                    .batchInsertCopy(Collections.singletonList(entry()));
            fail("COPY 失败必须向调用方传播");
        } catch (SQLException expected) {
            assertSame(fixture.copyFailure, expected.getCause());
        }
        assertEquals(0, fixture.commits);
        assertEquals(1, fixture.rollbacks);
        assertTrue(fixture.autoCommit);
        assertTrue(fixture.events.indexOf("rollback") < fixture.events.indexOf("autoCommit:true"));
        assertReleasedThroughExecutor(fixture);
    }

    @Test
    public void standaloneCommitFailureRollsBackWithoutLosingTheSqlException() throws Exception {
        PgBulkContractFixture fixture = new PgBulkContractFixture();
        fixture.commitFailure = new SQLException("离线提交失败");
        try {
            PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "commit_failure")
                    .batchInsertCopy(Collections.singletonList(entry()));
            fail("commit 失败必须保留异常并尝试回滚");
        } catch (SQLException expected) {
            assertSame(fixture.commitFailure, expected);
        }
        assertEquals(1, fixture.commits);
        assertEquals(1, fixture.rollbacks);
        assertTrue(fixture.autoCommit);
        assertReleasedThroughExecutor(fixture);
    }

    @Test
    public void callerOwnedTransactionSuccessAndFailureOnlyDelegateConnectionRelease() throws Exception {
        for (boolean failCopy : Arrays.asList(false, true)) {
            PgBulkContractFixture fixture = new PgBulkContractFixture();
            fixture.autoCommit = false;
            fixture.copyFailure = failCopy ? new IOException("外部事务中的离线 COPY 失败") : null;
            try {
                PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "caller_transaction")
                        .batchInsertCopy(Collections.singletonList(entry()));
                assertFalse("失败分支必须传播异常", failCopy);
            } catch (SQLException expected) {
                assertTrue(failCopy);
                assertSame(fixture.copyFailure, expected.getCause());
            }
            assertEquals(0, fixture.commits);
            assertEquals(0, fixture.rollbacks);
            assertFalse(fixture.autoCommit);
            assertFalse(fixture.events.contains("autoCommit:false"));
            assertFalse(fixture.events.contains("autoCommit:true"));
            // 这里只核对委托入口；是否保留绑定事务连接由执行器的 holder 管理。
            assertReleasedThroughExecutor(fixture);
        }
    }

    @Test
    public void mismatchedCopyRowCountsFailAndRollbackInsteadOfPublishingSuccess() throws Exception {
        for (long returned : new long[]{0, 2}) {
            PgBulkContractFixture fixture = new PgBulkContractFixture();
            fixture.returnedCopyRows = returned;
            try {
                PostgreSQLLayerPerFileDao.openExisting(fixture.executor, "count_mismatch")
                        .batchInsertCopy(Collections.singletonList(entry()));
                fail("COPY 行数偏少或偏多都必须失败");
            } catch (SQLException expected) {
                assertTrue(expected.getMessage().contains("COPY写入数量与批次不一致"));
            }
            assertEquals(0, fixture.commits);
            assertEquals(1, fixture.rollbacks);
            assertTrue(fixture.autoCommit);
            assertReleasedThroughExecutor(fixture);
        }
    }

    private static TileCentralDirectoryModel entry() {
        TileCentralDirectoryModel entry = new TileCentralDirectoryModel(5, null, 0, 3, 3, "瓦片.pbf", 46);
        entry.setFileName("瓦片.pbf");
        return entry;
    }

    private static void assertReleasedThroughExecutor(PgBulkContractFixture fixture) {
        assertEquals(1, fixture.connectionsRequested);
        assertEquals(1, fixture.delegatedCloses);
        assertEquals("DAO 不能越过执行器直接关闭外部事务连接", 0, fixture.physicalCloses);
        assertEquals("connectionClose", fixture.events.get(fixture.events.size() - 1));
    }

    private static void assertQueryIndexes(String sql, String dataId) {
        assertTrue(sql.contains("idx_" + dataId + "_xyz_path"));
        assertTrue(sql.contains("idx_" + dataId + "_xyz"));
        assertTrue(sql.contains("idx_" + dataId + "_file"));
        assertTrue(sql.contains("(xyz_path)"));
        assertTrue(sql.contains("(x,y,z)"));
        assertTrue(sql.contains("(file_name)"));
        assertEquals(3, sql.split("CREATE INDEX IF NOT EXISTS", -1).length - 1);
    }
}

/** 只记录执行器及 JDBC 显式调用，未实现的方法立即失败，避免意外走进真实连接逻辑。 */
class PgBulkContractFixture {
    final List<String> executorCalls = new ArrayList<>();
    final List<String> ddlStatements = new ArrayList<>();
    final List<String> statuses = new ArrayList<>();
    final List<String> events = new ArrayList<>();
    final BaseConnection connection;
    final IAdvExecutor executor;
    final CopyManager copyManager;
    boolean autoCommit = true;
    int connectionsRequested;
    int delegatedCloses;
    int physicalCloses;
    int copyCalls;
    int commits;
    int rollbacks;
    long returnedCopyRows = -1;
    String copySql;
    String copyText;
    String status = "NOT_CACHED";
    IOException copyFailure;
    SQLException commitFailure;
    RuntimeException indexFailure;

    PgBulkContractFixture() throws SQLException {
        connection = (BaseConnection) Proxy.newProxyInstance(BaseConnection.class.getClassLoader(),
                new Class<?>[]{BaseConnection.class}, this::invokeConnection);
        copyManager = new PgBulkMemoryCopyManager(connection, this);
        executor = (IAdvExecutor) Proxy.newProxyInstance(IAdvExecutor.class.getClassLoader(),
                new Class<?>[]{IAdvExecutor.class}, this::invokeExecutor);
    }

    private Object invokeExecutor(Object proxy, Method method, Object[] args) {
        if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
        String name = method.getName();
        executorCalls.add(name);
        if ("dIsTableExists".equals(name)) return false;
        if ("dExecuteDDL".equals(name)) {
            String sql = (String) args[0];
            ddlStatements.add(sql);
            boolean indexes = sql.startsWith("CREATE INDEX");
            events.add(indexes ? "ddl:indexes" : "ddl:table");
            if (indexes && indexFailure != null) throw indexFailure;
            return 1;
        }
        if ("bSelectNumber".equals(name)) return 0;
        if ("bInsertBySql".equals(name) || "bUpdateBySql".equals(name)) {
            Map<?, ?> parameters = (Map<?, ?>) args[1];
            if (parameters.containsKey("status")) {
                status = String.valueOf(parameters.get("status"));
                statuses.add(status);
                events.add("status:" + status);
            }
            return 1;
        }
        if ("bSelectOne".equals(name)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cache_status", status);
            return GirAdvOneRow.ofByMap(row);
        }
        if ("getConnection".equals(name)) {
            connectionsRequested++;
            events.add("getConnection");
            return connection;
        }
        if ("connectionClose".equals(name)) {
            assertSame(connection, args[0]);
            delegatedCloses++;
            events.add("connectionClose");
            return null;
        }
        if ("tbGetTableNameWithSchema".equals(name)) return "\"offline\".\"" + args[0] + "\"";
        throw new AssertionError("离线夹具不允许额外执行器调用：" + name);
    }

    private Object invokeConnection(Object proxy, Method method, Object[] args) throws SQLException {
        if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
        String name = method.getName();
        // CopyManager 构造只读取这些属性，不会访问 QueryExecutor 或发送网络请求。
        if ("getEncoding".equals(name)) return Encoding.getJVMEncoding("UTF-8");
        if ("getQueryExecutor".equals(name)) return null;
        if ("getAutoCommit".equals(name)) {
            events.add("getAutoCommit");
            return autoCommit;
        }
        if ("setAutoCommit".equals(name)) {
            autoCommit = (Boolean) args[0];
            events.add("autoCommit:" + autoCommit);
            return null;
        }
        if ("unwrap".equals(name)) {
            assertEquals(PGConnection.class, args[0]);
            events.add("unwrap");
            return connection;
        }
        if ("getCopyAPI".equals(name)) {
            events.add("getCopyAPI");
            return copyManager;
        }
        if ("commit".equals(name)) {
            commits++;
            events.add("commit");
            if (commitFailure != null) throw commitFailure;
            return null;
        }
        if ("rollback".equals(name)) {
            rollbacks++;
            events.add("rollback");
            return null;
        }
        if ("close".equals(name)) {
            physicalCloses++;
            return null;
        }
        throw new AssertionError("离线夹具不允许额外 JDBC 调用：" + name);
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        if ("equals".equals(method.getName())) return proxy == args[0];
        if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
        return "离线 PostgreSQL 批量写入代理";
    }
}

/** COPY 正文进入内存 Reader，绝不调用父类的 PostgreSQL 网络实现。 */
class PgBulkMemoryCopyManager extends CopyManager {
    private final PgBulkContractFixture fixture;

    PgBulkMemoryCopyManager(BaseConnection connection, PgBulkContractFixture fixture) throws SQLException {
        super(connection);
        this.fixture = fixture;
    }

    @Override
    public long copyIn(String sql, Reader from) throws SQLException, IOException {
        fixture.copyCalls++;
        fixture.events.add("copyIn");
        fixture.copySql = sql;
        if (fixture.copyFailure != null) throw fixture.copyFailure;
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[37];
        int length;
        while ((length = from.read(buffer)) != -1) text.append(buffer, 0, length);
        fixture.copyText = text.toString();
        if (fixture.returnedCopyRows >= 0) return fixture.returnedCopyRows;
        long rows = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') rows++;
        return rows;
    }
}
