package cn.geoair.map.tile.forge.core.zip.cache;

import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import cn.geoair.base.util.GutilObject;
import cn.geoair.map.dynamic.adv.query.IAdvExecutor;
import cn.geoair.map.dynamic.adv.query.apo.SqlParamMap;
import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.tile.forge.core.caches.CacheProvider;
import cn.geoair.map.tile.forge.core.caches.NoOpCacheProvider;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.hutool.core.collection.ListUtil;
import org.postgresql.PGConnection;
import java.io.IOException;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

 
public class PostgreSQLLayerPerFileDao implements LayerPerFileDao, AutoCloseable {
    public static GiLogger log = GirLoggerFactory.getLogger();
    protected final String dataId;
    protected static final String CACHE_STATUS_TABLE = "cache_status";
    private final String layerCacheTableName;
    private final IAdvExecutor iAdvExecutor;

    public enum CacheStatus {
        NOT_CACHED, CACHING, CACHED, CACHE_FAILED
    }

    public PostgreSQLLayerPerFileDao(IAdvExecutor iAdvExecutor, String dataId) {
        this(iAdvExecutor, dataId, true);
    }

    private PostgreSQLLayerPerFileDao(IAdvExecutor iAdvExecutor, String dataId, boolean initialize) {
        if (dataId == null || !dataId.matches("[a-zA-Z0-9_]+"))
            throw new IllegalArgumentException("归档数据标识只能包含字母、数字和下划线");
        this.dataId = dataId;
        this.iAdvExecutor = iAdvExecutor;
        this.layerCacheTableName = "tile_central_directory_" + dataId;
        try {
            if (initialize) init();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * 访问已由调用方准备完成的目录，不执行DDL、字段检查或缓存状态初始化。
     * 每个事务使用自己的执行器；本对象不持有、更不跨事务复用数据库连接。
     */
    public static PostgreSQLLayerPerFileDao openExisting(IAdvExecutor executor, String dataId) {
        return new PostgreSQLLayerPerFileDao(executor, dataId, false);
    }

    /**
     * 准备全量构建工作表。新表暂不维护三个查询索引，完成全量写入后必须调用
     * completeQueryIndexes，再标记完成。已经存在的表和索引保持原状，不影响在线表。
     */
    public static PostgreSQLLayerPerFileDao prepareForBulkLoad(IAdvExecutor executor, String dataId) throws SQLException {
        PostgreSQLLayerPerFileDao directory = openExisting(executor, dataId);
        directory.createLayerTableIfNotExists(false);
        directory.initCacheStatus();
        return directory;
    }

    public void init() throws SQLException {
        createLayerTableIfNotExists();
        initCacheStatus();
    }

    private void createLayerTableIfNotExists() throws SQLException {
        createLayerTableIfNotExists(true);
    }

    private void createLayerTableIfNotExists(boolean createIndexes) throws SQLException {
        if (iAdvExecutor.dIsTableExists(layerCacheTableName)) {
            if (iAdvExecutor.dGetColumnsByTable(layerCacheTableName).getDataFieldList().stream()
                    .noneMatch(field -> "crc32".equalsIgnoreCase(field.getColumnName()))) {
                iAdvExecutor.dExecuteDDL("ALTER TABLE " + layerCacheTableName + " ADD COLUMN IF NOT EXISTS crc32 BIGINT",
                        layerCacheTableName, "补充归档条目CRC");
            }
            return;
        }
        String createTableSql = String.format(
                "CREATE TABLE IF NOT EXISTS %s (" +
                        "id BIGSERIAL PRIMARY KEY, " +
                        "local_header_offset BIGINT NOT NULL, " +
                        "data_offset BIGINT, " +
                        "compression_method BIGINT NOT NULL, " +
                        "compressed_size BIGINT NOT NULL, " +
                        "uncompressed_size BIGINT NOT NULL, " +
                        "crc32 BIGINT, " +
                        "name TEXT, " +
                        "entry_size INTEGER NOT NULL, " +
                        "directory_is BOOLEAN NOT NULL, " +
                        "xyz_path TEXT, " +
                        "x TEXT, " +
                        "y TEXT, " +
                        "z TEXT, " +
                        "file_name TEXT" +
                        ")", layerCacheTableName);

        iAdvExecutor.dExecuteDDL(createTableSql, layerCacheTableName, "创建图层缓存表");
        if (createIndexes) completeQueryIndexes();
    }

    /** 全量写入成功后补齐与普通XYZ目录相同的查询索引，失败时不能启用目录。 */
    public void completeQueryIndexes() throws SQLException {
        String createIndexSql = String.format(
                "CREATE INDEX IF NOT EXISTS idx_%s_xyz_path ON %s(xyz_path);" +
                        "CREATE INDEX IF NOT EXISTS idx_%s_xyz ON %s(x,y,z);" +
                        "CREATE INDEX IF NOT EXISTS idx_%s_file ON %s(file_name)",
                dataId, layerCacheTableName,
                dataId, layerCacheTableName,
                dataId, layerCacheTableName);

        iAdvExecutor.dExecuteDDL(createIndexSql, layerCacheTableName + "_index", "创建索引");
    }

    private void initCacheStatus() throws SQLException {
        String createStatusTableSql = String.format(
                "CREATE TABLE IF NOT EXISTS %s (" +
                        "id BIGSERIAL PRIMARY KEY, " +
                        "layer_name TEXT UNIQUE NOT NULL, " +
                        "cache_status TEXT NOT NULL, " +
                        "cache_time TIMESTAMP, " +
                        "cache_size BIGINT, " +
                        "last_update TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                        ")", CACHE_STATUS_TABLE);
        if (!iAdvExecutor.dIsTableExists(CACHE_STATUS_TABLE)) {
            iAdvExecutor.dExecuteDDL(createStatusTableSql, CACHE_STATUS_TABLE, "创建状态表");
        }
        String checkSql = String.format("SELECT 1 FROM %s WHERE layer_name = #{dataId}", CACHE_STATUS_TABLE);
        Number exists = iAdvExecutor.bSelectNumber(checkSql, SqlParamMap.of().addOne("dataId", dataId));

        if (exists == null || exists.intValue() == 0) {
            String insertSql = String.format(
                    "INSERT INTO %s (layer_name, cache_status) VALUES (#{dataId}, #{status})",
                    CACHE_STATUS_TABLE);

            iAdvExecutor.bInsertBySql(insertSql,
                    SqlParamMap.of()
                            .addOne("dataId", dataId)
                            .addOne("status", CacheStatus.NOT_CACHED.name()));
            log.info("图层{}缓存状态已初始化为：NOT_CACHED", dataId);
        }
    }

    public void updateCacheStatus(CacheStatus status) throws SQLException {
        updateCacheStatus(status, 0);
    }

    public void updateCacheStatus(CacheStatus status, long cacheSize) throws SQLException {

        String sql = String.format(
                "UPDATE %s SET " +
                        "cache_status = #{status}, " +
                        "last_update = CURRENT_TIMESTAMP, " +
                        "cache_time = CASE WHEN #{status} = 'CACHED' THEN CURRENT_TIMESTAMP ELSE cache_time END, " +
                        "cache_size = CASE WHEN #{status} = 'CACHED' THEN #{cacheSize} ELSE cache_size END " +
                        "WHERE layer_name = #{dataId}",
                CACHE_STATUS_TABLE);

        iAdvExecutor.bUpdateBySql(sql,
                SqlParamMap.of()
                        .addOne("status", status.name())
                        .addOne("cacheSize", cacheSize)
                        .addOne("dataId", dataId));

        log.info("图层{}状态已更新为：{}", dataId, status);
    }

    public CacheStatus getCacheStatus() throws SQLException {
        String sql = String.format("SELECT cache_status FROM %s WHERE layer_name = #{dataId}", CACHE_STATUS_TABLE);
        GirAdvOneRow girAdvOneRow = iAdvExecutor.bSelectOne(sql, SqlParamMap.of().addOne("dataId", dataId));
        String cacheStatus = girAdvOneRow.getStr("cache_status");
        return cacheStatus == null ? CacheStatus.NOT_CACHED : CacheStatus.valueOf(cacheStatus);
    }


    @Override
    public String getTableName() {
        return layerCacheTableName;
    }

    /** 当前表仅在CACHED状态下提供条目，旧源标识列是否存在均不影响命中。 */
    @Override
    public TileCentralDirectoryModel findReadyByFileName(String fileName) {
        String sql = "SELECT t.* FROM " + layerCacheTableName + " t JOIN " + CACHE_STATUS_TABLE
                + " s ON s.layer_name=#{dataId} AND s.cache_status=#{status}"
                + " WHERE t.file_name=#{fileName} LIMIT 1";
        GirAdvOneRow row = iAdvExecutor.bSelectOne(sql, SqlParamMap.of().addOne("dataId", dataId)
                .addOne("status", CacheStatus.CACHED.name()).addOne("fileName", fileName));
        return GutilObject.isEmpty(row) ? null : row.toBeanObj(TileCentralDirectoryModel.class);
    }

    public void insert(TileCentralDirectoryModel entry) throws SQLException {
        // 命名占位符引擎将null视为缺少参数；复用已按JDBC绑定null的批次路径，不伪造偏移或CRC默认值。
        batchInsert(Collections.singletonList(entry));
    }

    @Override
    public void batchInsert(List<TileCentralDirectoryModel> entries) throws SQLException {
        if (entries == null || entries.isEmpty()) {
            return;
        }


        // 字段顺序（必须和下面map的key严格对应）
        List<String> headers = ListUtil.of(
                "local_header_offset",
                "data_offset",
                "compression_method",
                "compressed_size",
                "uncompressed_size",
                "name",
                "entry_size",
                "directory_is",
                "xyz_path",
                "x",
                "y",
                "z",
                "file_name",
                "crc32"
        );

        // 组装批量数据
        List<Map<String, Object>> rowsData = new ArrayList<>();
        for (TileCentralDirectoryModel entry : entries) {
            Map<String, Object> row = new HashMap<>();
            row.put("local_header_offset", entry.getLocalHeaderOffset());
            row.put("data_offset", entry.getDataOffset());
            row.put("compression_method", entry.getCompressionMethod());
            row.put("compressed_size", entry.getCompressedSize());
            row.put("uncompressed_size", entry.getUncompressedSize());
            row.put("name", entry.getName());
            row.put("entry_size", entry.getEntrySize());
            row.put("directory_is", entry.isDirectoryIs());
            row.put("xyz_path", entry.getXyzPath());
            row.put("x", entry.getX());
            row.put("y", entry.getY());
            row.put("z", entry.getZ());
            row.put("file_name", entry.getFileName());
            row.put("crc32", entry.getCrc32());

            rowsData.add(row);
        }

        iAdvExecutor.bInsertBatch(layerCacheTableName, headers, rowsData);
        log.info("图层{}批量插入{}条缓存数据成功", dataId, entries.size());
    }

    /**
     * 使用PostgreSQL COPY写入调用方提供的有界批次，字段及空值与batchInsert完全相同。
     * 已有事务由调用方提交或回滚；独立调用时本方法管理事务，不会提前提交外部工作。
     */
    public void batchInsertCopy(List<TileCentralDirectoryModel> entries) throws SQLException {
        if (entries == null || entries.isEmpty()) return;
        StringBuilder records = new StringBuilder(entries.size() * 192);
        for (TileCentralDirectoryModel entry : entries) {
            appendCopyField(records, entry.getLocalHeaderOffset());
            appendCopyField(records, entry.getDataOffset());
            appendCopyField(records, entry.getCompressionMethod());
            appendCopyField(records, entry.getCompressedSize());
            appendCopyField(records, entry.getUncompressedSize());
            appendCopyField(records, entry.getName());
            appendCopyField(records, entry.getEntrySize());
            appendCopyField(records, entry.isDirectoryIs());
            appendCopyField(records, entry.getXyzPath());
            appendCopyField(records, entry.getX());
            appendCopyField(records, entry.getY());
            appendCopyField(records, entry.getZ());
            appendCopyField(records, entry.getFileName());
            appendCopyField(records, entry.getCrc32());
            records.setCharAt(records.length() - 1, '\n');
        }
        Connection connection = iAdvExecutor.getConnection();
        boolean manageTransaction = false;
        Throwable failure = null;
        try {
            manageTransaction = connection.getAutoCommit();
            if (manageTransaction) connection.setAutoCommit(false);
            PGConnection postgres = connection.unwrap(PGConnection.class);
            String sql = "COPY " + iAdvExecutor.tbGetTableNameWithSchema(layerCacheTableName)
                    + " (local_header_offset,data_offset,compression_method,compressed_size,uncompressed_size,"
                    + "name,entry_size,directory_is,xyz_path,x,y,z,file_name,crc32) FROM STDIN";
            long written = postgres.getCopyAPI().copyIn(sql, new StringReader(records.toString()));
            if (written != entries.size()) throw new SQLException("归档COPY写入数量与批次不一致");
            if (manageTransaction) connection.commit();
        } catch (SQLException | IOException | RuntimeException | Error error) {
            failure = error;
            if (manageTransaction) try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
            if (error instanceof SQLException) throw (SQLException) error;
            if (error instanceof RuntimeException) throw (RuntimeException) error;
            if (error instanceof Error) throw (Error) error;
            throw new SQLException("归档COPY写入失败", error);
        } finally {
            try {
                if (manageTransaction) connection.setAutoCommit(true);
            } catch (SQLException restore) {
                if (failure != null) failure.addSuppressed(restore); else throw restore;
            } finally {
                iAdvExecutor.connectionClose(connection);
            }
        }
    }

    /** COPY文本格式必须区分SQL空值和字面量反斜杠N，并保留文件名中的分隔字符。 */
    private static void appendCopyField(StringBuilder records, Object value) {
        if (value == null) records.append("\\N");
        else {
            String text = value.toString();
            for (int i = 0; i < text.length(); i++) {
                char character = text.charAt(i);
                switch (character) {
                    case '\\': records.append("\\\\"); break;
                    case '\t': records.append("\\t"); break;
                    case '\n': records.append("\\n"); break;
                    case '\r': records.append("\\r"); break;
                    default: records.append(character);
                }
            }
        }
        records.append('\t');
    }

    public TileCentralDirectoryModel findByXyzPath(String xyzPath) throws SQLException {

        String sql = String.format("SELECT * FROM %s WHERE xyz_path = #{xyzPath}", layerCacheTableName);
        GirAdvOneRow girAdvOneRow = iAdvExecutor.bSelectOne(sql, SqlParamMap.of().addOne("xyzPath", xyzPath));
        return GutilObject.isEmpty(girAdvOneRow) ? null : girAdvOneRow.toBeanObj(TileCentralDirectoryModel.class);
    }

    public TileCentralDirectoryModel findByXyz(String x, String y, String z) throws SQLException {

        String sql = String.format("SELECT * FROM %s WHERE x = #{x} AND y = #{y} AND z = #{z}", layerCacheTableName);
        GirAdvOneRow girAdvOneRow = iAdvExecutor.bSelectOne(sql,
                SqlParamMap.of()
                        .addOne("x", x)
                        .addOne("y", y)
                        .addOne("z", z));
        return  GutilObject.isEmpty(girAdvOneRow) ? null : girAdvOneRow.toBeanObj(TileCentralDirectoryModel.class);
    }

    // 3. 根据 fileName 查询
    public TileCentralDirectoryModel findByFileName(String fileName) throws SQLException {

        String sql = String.format("SELECT * FROM %s WHERE file_name = #{fileName}", layerCacheTableName);
        GirAdvOneRow girAdvOneRow = iAdvExecutor.bSelectOne(sql,
                SqlParamMap.of().addOne("fileName", fileName));
        return GutilObject.isEmpty(girAdvOneRow)  ? null : girAdvOneRow.toBeanObj(TileCentralDirectoryModel.class);
    }

    public TileCentralDirectoryModel findById(Long id) throws SQLException {

        String sql = String.format("SELECT * FROM %s WHERE id = #{id}", layerCacheTableName);
        GirAdvOneRow girAdvOneRow = iAdvExecutor.bSelectOne(sql,
                SqlParamMap.of().addOne("id", id));
        return GutilObject.isEmpty(girAdvOneRow)  ? null : girAdvOneRow.toBeanObj(TileCentralDirectoryModel.class);
    }

    @Override
    public void findBySql(String sql, Consumer<TileCentralDirectoryModel> consumer) throws SQLException {

        iAdvExecutor.bSelectObjListStream(sql, TileCentralDirectoryModel.class, consumer);
    }

    @Override
    public void findAll(Consumer<TileCentralDirectoryModel> consumer) throws SQLException {

        String sql = String.format("SELECT * FROM %s", layerCacheTableName);
        findBySql(sql, consumer);
    }

    @Override
    public boolean cacheEnableIs(GirLayerConfigContext layerConfigContext) {
        try {
            return getCacheStatus() == CacheStatus.CACHED;
        } catch (Exception e) {
            log.error("获取缓存状态异常", e);
            return false;
        }
    }

    @Override
    public void doPreCacheStart() {
        try {
            getCacheProvider().evict("postgresql_cache_" + dataId);
            // 状态和旧行同事务重置；重复重建只覆盖当前索引，不追加旧记录。
            iAdvExecutor.tx(() -> {
                iAdvExecutor.bUpdateBySql("UPDATE " + CACHE_STATUS_TABLE
                                + " SET cache_status=#{status},cache_time=NULL,cache_size=0,last_update=CURRENT_TIMESTAMP WHERE layer_name=#{dataId}",
                        SqlParamMap.of().addOne("status", CacheStatus.CACHING.name()).addOne("dataId", dataId));
                iAdvExecutor.bUpdateBySql("DELETE FROM " + layerCacheTableName, SqlParamMap.of());
            });
            log.info("图层{}缓存开始", dataId);
        } catch (Exception e) {
            log.error("图层{}缓存启动失败", dataId, e);
            throw new IllegalStateException("归档索引初始化失败", e);
        }
    }

    @Override
    public void doPreCacheEnd() {
        try {
            completeQueryIndexes();
            CacheProvider cacheProvider = getCacheProvider();
            String cacheKey = "postgresql_cache_" + dataId;
            cacheProvider.put(cacheKey, "CACHED".getBytes(), -1);
            updateCacheStatus(CacheStatus.CACHED, 0);
            log.info("图层{}缓存完成", dataId);
        } catch (Exception e) {
            log.error("图层{}缓存结束失败", dataId, e);
            try {
                updateCacheStatus(CacheStatus.CACHE_FAILED);
            } catch (SQLException ex) {
                log.error("更新缓存失败状态失败", ex);
            }
            throw new IllegalStateException("归档索引完成状态保存失败", e);
        }
    }

    @Override
    public void doPreCacheFailed() {
        iAdvExecutor.bUpdateBySql("UPDATE " + CACHE_STATUS_TABLE
                        + " SET cache_status=#{status},last_update=CURRENT_TIMESTAMP WHERE layer_name=#{dataId}",
                SqlParamMap.of().addOne("status", CacheStatus.CACHE_FAILED.name()).addOne("dataId", dataId));
        getCacheProvider().evict("postgresql_cache_" + dataId);
    }

    @Override
    public void delCache() {
        try {

            doPreCacheStart();

            CacheProvider cacheProvider = getCacheProvider();
            String cacheKey = "postgresql_cache_" + dataId;
            if (cacheProvider.exists(cacheKey)) {
                cacheProvider.evict(cacheKey);
            }

            updateCacheStatus(CacheStatus.NOT_CACHED);
            log.info("图层{}缓存已清空", dataId);
        } catch (Exception e) {
            log.error("图层{}删除缓存失败", dataId, e);
            throw new IllegalStateException("归档索引清理失败", e);
        }
    }

    @Override
    public CacheProvider getCacheProvider() {
        return new NoOpCacheProvider();
    }

    private TileCentralDirectoryModel mapResultSetToEntry(ResultSet rs) throws SQLException {
        TileCentralDirectoryModel entry = new TileCentralDirectoryModel(
                rs.getLong("local_header_offset"),
                rs.getObject("data_offset") != null ? rs.getLong("data_offset") : null,
                rs.getLong("compression_method"),
                rs.getLong("compressed_size"),
                rs.getLong("uncompressed_size"),
                rs.getString("name"),
                rs.getInt("entry_size")
        );
        entry.setId(rs.getLong("id"));
        entry.setDirectoryIs(rs.getBoolean("directory_is"));
        entry.setXyzPath(rs.getString("xyz_path"));
        entry.setX(rs.getString("x"));
        entry.setY(rs.getString("y"));
        entry.setZ(rs.getString("z"));
        entry.setFileName(rs.getString("file_name"));
        return entry;
    }

    @Override
    public void close() {

    }

}
