package cn.geoair.map.tile.forge.core.zip.cache;

import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import cn.geoair.map.tile.forge.core.caches.CacheProvider;
import cn.geoair.map.tile.forge.core.caches.NoOpCacheProvider;
import cn.geoair.map.tile.forge.core.caches.FileCacheProvider;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.io.IoUtil;
import cn.hutool.core.io.unit.DataSizeUtil;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.*;
import java.util.List;
import java.util.function.Consumer;


public class SQLiteLayerPerFileDao implements LayerPerFileDao, AutoCloseable {
    public static GiLogger log = GirLoggerFactory.getLogger();
    private final String baseDir;          // 数据库文件根目录
    private final String layerName;        // 图层名称

    private static final String TABLE_NAME = "tile_central_directory"; // 固定表名
    private static final String CACHE_STATUS_TABLE = "cache_status";    // 缓存状态表名

    // 缓存状态枚举
    public enum CacheStatus {
        NOT_CACHED,    // 未缓存
        CACHING,       // 缓存中
        CACHED,        // 已缓存
        CACHE_FAILED   // 缓存失败
    }

    // 构造函数：传入根目录 + 图层名称（生成独立SQLite文件）
    public SQLiteLayerPerFileDao(String layerName) {
        String tempPath = TileTempPathConfig.getInstance().getTempPath();
        if (!tempPath.endsWith("/") && !tempPath.endsWith("\\")) {
            tempPath += File.separator;
        }
        this.baseDir = tempPath + "sql_lite_meta";
        FileUtil.mkdir(this.baseDir);
        this.layerName = layerName;
    }

    // 获取图层专属SQLite文件路径
    private String getDbFilePath() {
        String format = String.format("%s%s%s_tiles.sqlite", baseDir, File.separator, layerName.replaceAll("[^a-zA-Z0-9_]", "_"));
        log.debug("sqlite路径: {}", format);
        return format;
    }

    // 初始化：创建图层专属数据库文件 + 表 + 缓存状态表
    public void init() throws SQLException {
        // 连接图层专属SQLite文件（不存在自动创建）
        try (Connection connection = getConnection()) {
            // 创建瓦片数据表
            String createTableSql = String.format(
                    "CREATE TABLE IF NOT EXISTS %s (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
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
                    ")", TABLE_NAME
            );

            // 创建缓存状态表
            String createStatusTableSql = String.format(
                    "CREATE TABLE IF NOT EXISTS %s (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "layer_name TEXT UNIQUE NOT NULL, " +
                    "cache_status TEXT NOT NULL, " +
                    "cache_time TIMESTAMP, " +
                    "cache_size BIGINT, " +
                    "last_update TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                    ")", CACHE_STATUS_TABLE
            );

            try (Statement stmt = connection.createStatement()) {
                stmt.execute(createTableSql);
                stmt.execute(createStatusTableSql);
                stmt.execute("CREATE TABLE IF NOT EXISTS archive_source (layer_name TEXT PRIMARY KEY, source_version TEXT NOT NULL)");
                // 仅升级可重建的索引缓存；旧条目允许CRC为空，读取器仍可从局部头恢复。
                boolean hasCrc = false;
                try (ResultSet columns = stmt.executeQuery("PRAGMA table_info(" + TABLE_NAME + ")")) {
                    while (columns.next()) hasCrc |= "crc32".equalsIgnoreCase(columns.getString("name"));
                }
                if (!hasCrc) stmt.execute("ALTER TABLE " + TABLE_NAME + " ADD COLUMN crc32 BIGINT");
                // 初始化当前图层的缓存状态（如果不存在）
                initCacheStatus(connection);
            }
            }
    }

    private Connection getConnection() throws SQLException {
        // 启用 WAL 模式 + 设置超时
        String url = "jdbc:sqlite:" + new File(getDbFilePath()).toURI() +
                     "?journal_mode=WAL" +
                     "&busy_timeout=30000" +
                     "&synchronous=NORMAL" +
                     "&cache_size=10000" +
                     "&foreign_keys=ON";

        return DriverManager.getConnection(url);
    }

    /** 查询路径不建库、不切换日志模式，也不从缓存提供者恢复整份索引。 */
    @Override
    public String getArchiveVersion() throws SQLException {
        if (!Files.isRegularFile(new File(getDbFilePath()).toPath())) return null;
        String url = "jdbc:sqlite:" + new File(getDbFilePath()).toURI() + "?mode=ro&busy_timeout=1000";
        try (Connection connection = DriverManager.getConnection(url)) {
            try (PreparedStatement table = connection.prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name='archive_source'");
                 ResultSet rows = table.executeQuery()) { if (!rows.next()) return null; }
            try (PreparedStatement query = connection.prepareStatement("SELECT source_version FROM archive_source WHERE layer_name=?")) {
            query.setString(1, layerName);
            try (ResultSet rows = query.executeQuery()) { return rows.next() ? rows.getString(1) : null; }
            }
        }
    }

    @Override
    public TileCentralDirectoryModel findReadyByFileName(String version, String fileName) throws SQLException {
        if (!Files.isRegularFile(new File(getDbFilePath()).toPath())) return null;
        String url = "jdbc:sqlite:" + new File(getDbFilePath()).toURI() + "?mode=ro&busy_timeout=1000";
        String sql = "SELECT t.* FROM tile_central_directory t "
                + "JOIN archive_source a ON a.layer_name=? AND a.source_version=? "
                + "JOIN cache_status s ON s.layer_name=a.layer_name AND s.cache_status=? "
                + "WHERE t.file_name=? LIMIT 1";
        try (Connection connection = DriverManager.getConnection(url); PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, layerName); query.setString(2, version);
            query.setString(3, CacheStatus.CACHED.name()); query.setString(4, fileName);
            try (ResultSet rows = query.executeQuery()) { return rows.next() ? mapResultSetToEntry(rows) : null; }
        }
    }

    @Override
    public void setArchiveVersion(String version) throws SQLException {
        init();
        try (Connection connection = getConnection();
             PreparedStatement update = connection.prepareStatement("INSERT OR REPLACE INTO archive_source(layer_name,source_version) VALUES(?,?)")) {
            update.setString(1, layerName);
            update.setString(2, version);
            update.executeUpdate();
        }
    }

    /**
     * 初始化当前图层的缓存状态记录
     */
    private void initCacheStatus(Connection connection) throws SQLException {
        String checkSql = String.format("SELECT 1 FROM %s WHERE layer_name = ?", CACHE_STATUS_TABLE);
        try (PreparedStatement checkStmt = connection.prepareStatement(checkSql)) {
            checkStmt.setString(1, layerName);
            try (ResultSet rs = checkStmt.executeQuery()) {
                if (!rs.next()) {
                    // 插入初始状态
                    String insertSql = String.format(
                            "INSERT OR IGNORE INTO %s (layer_name, cache_status) VALUES (?, ?)",
                            CACHE_STATUS_TABLE);
                    try (PreparedStatement insertStmt = connection.prepareStatement(insertSql)) {
                        insertStmt.setString(1, layerName);
                        insertStmt.setString(2, CacheStatus.NOT_CACHED.name());
                        insertStmt.executeUpdate();
                    }
                }
            }
        }
    }

    /**
     * 更新缓存状态
     */
    public void updateCacheStatus(CacheStatus status) throws SQLException {
        updateCacheStatus(status, 0);
    }

    /**
     * 更新缓存状态（带缓存大小）
     */
    public void updateCacheStatus(CacheStatus status, long cacheSize) throws SQLException {
        init();
        String sql = String.format(
                "UPDATE %s SET cache_status = ?, last_update = CURRENT_TIMESTAMP, " +
                "cache_time = CASE WHEN ? = 'CACHED' THEN CURRENT_TIMESTAMP ELSE cache_time END, " +
                "cache_size = CASE WHEN ? = 'CACHED' THEN ? ELSE cache_size END " +
                "WHERE layer_name = ?", CACHE_STATUS_TABLE);
        Connection connection = getConnection();
        connection.setAutoCommit(false);
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, status.name());
            stmt.setString(2, status.name());
            stmt.setString(3, status.name());
            stmt.setLong(4, cacheSize);
            stmt.setString(5, layerName);

            stmt.executeUpdate();
            connection.commit();
            log.info("图层{}缓存状态更新为:{}", layerName, status.name());
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        }finally {
            IoUtil.close(connection);
        }
    }

    /**
     * 获取当前图层的缓存状态
     */
    public CacheStatus getCacheStatus() throws SQLException {
        init();
        String sql = String.format("SELECT cache_status FROM %s WHERE layer_name = ?", CACHE_STATUS_TABLE);
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, layerName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return CacheStatus.valueOf(rs.getString("cache_status"));
                }
                return CacheStatus.NOT_CACHED;
            }
        }finally {
            IoUtil.close(connection);
        }
    }

    /**
     * 获取缓存状态详情
     */
    public CacheStatusInfo getCacheStatusInfo() throws SQLException {
        init();
        String sql = String.format(
                "SELECT * FROM %s WHERE layer_name = ?", CACHE_STATUS_TABLE);
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, layerName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    CacheStatusInfo info = new CacheStatusInfo();
                    info.setLayerName(rs.getString("layer_name"));
                    info.setCacheStatus(CacheStatus.valueOf(rs.getString("cache_status")));
                    info.setCacheTime(rs.getTimestamp("cache_time"));
                    info.setCacheSize(rs.getLong("cache_size"));
                    info.setLastUpdate(rs.getTimestamp("last_update"));
                    return info;
                }
                return null;
            }
        }finally {
            IoUtil.close(connection);
        }
    }

    @Override
    public String getTableName() {
        return getDbFilePath();
    }

    // 插入/批量插入/查询方法保持不变...
    public void insert(TileCentralDirectoryModel entry) throws SQLException {
        init();
        String sql = String.format(
                "INSERT INTO %s (local_header_offset, data_offset, compression_method, compressed_size, " +
                "uncompressed_size, name, entry_size, directory_is, xyz_path, x, y, z, file_name, crc32) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", TABLE_NAME
        );
        Connection connection = getConnection();
        connection.setAutoCommit(false);
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            setParameters(stmt, entry);
            stmt.executeUpdate();
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        }finally {
            IoUtil.close(connection);
        }
    }

    @Override
    public void batchInsert(List<TileCentralDirectoryModel> entries) throws SQLException {
        init();
        String sql = String.format(
                "INSERT INTO %s (local_header_offset, data_offset, compression_method, compressed_size, " +
                "uncompressed_size, name, entry_size, directory_is, xyz_path, x, y, z, file_name, crc32) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", TABLE_NAME
        );
        Connection connection = getConnection();
        connection.setAutoCommit(false);
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            for (TileCentralDirectoryModel entry : entries) {
                if (Thread.currentThread().isInterrupted()) throw new SQLException("归档索引写入已中断");
                setParameters(stmt, entry);
                stmt.addBatch();
            }
            stmt.executeBatch();
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }finally {
            IoUtil.close(connection);
        }
    }


    public TileCentralDirectoryModel findByXyzPath(String xyzPath) throws SQLException {
        init();
        String sql = String.format("SELECT * FROM %s WHERE xyz_path = ?", TABLE_NAME);
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, xyzPath);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToEntry(rs);
                }
                return null;
            }
        }finally {
            IoUtil.close(connection);
        }
    }

    public TileCentralDirectoryModel findByXyz(String x, String y, String z) throws SQLException {
        init();
        String sql = String.format("SELECT * FROM %s WHERE x = ? and y = ? and z = ?", TABLE_NAME);
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, x);
            stmt.setString(2, y);
            stmt.setString(3, z);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToEntry(rs);
                }
                return null;
            }
        }finally {
            IoUtil.close(connection);
        }
    }

    public TileCentralDirectoryModel findByFileName(String fileName) throws SQLException {
        init();

        String sql = String.format("SELECT * FROM %s WHERE file_name  = ?  ", TABLE_NAME);
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, fileName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToEntry(rs);
                }
                return null;
            }
        }
        finally {
            IoUtil.close(connection);
        }
    }

    public TileCentralDirectoryModel findById(Long id) throws SQLException {
        init();
        String sql = String.format("SELECT * FROM %s WHERE id = ?", TABLE_NAME);
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setLong(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToEntry(rs);
                }
                return null;
            }
        }finally {
            IoUtil.close(connection);
        }

    }

    @Override
    public void findBySql(String sql, Consumer<TileCentralDirectoryModel> consumer) throws SQLException {
        init();
        Connection connection = getConnection();
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            log.info("findBySql sql:{}", sql);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    TileCentralDirectoryModel tileCentralDirectoryEntry = mapResultSetToEntry(rs);
                    consumer.accept(tileCentralDirectoryEntry);
                }

            }
        }finally {
            IoUtil.close(connection);
        }
    }

    @Override
    public void findAll(Consumer<TileCentralDirectoryModel> consumer) throws SQLException {
        init();
        findBySql(String.format("SELECT * FROM %s  ", TABLE_NAME), consumer);
    }

    @Override
    public boolean cacheEnableIs(GirLayerConfigContext layerConfigContext) {
        String dbFilePath = getDbFilePath();
        boolean exist = FileUtil.exist(dbFilePath);
        if (!exist) {
            CacheProvider cacheProvider = getCacheProvider();
            boolean exists = cacheProvider.exists("sqlLiteCache_" + layerName);
            if (exists) {
                if(cacheProvider instanceof FileCacheProvider) {
                    Path target=new File(dbFilePath).toPath();
                    Path temporary=null;
                    try {
                        temporary=Files.createTempFile(target.getParent(),"zip-index-",".download");
                        if(!((FileCacheProvider)cacheProvider).copyTo("sqlLiteCache_"+layerName,temporary)) return false;
                        Files.move(temporary,target,StandardCopyOption.REPLACE_EXISTING);
                        return getCacheStatus()==CacheStatus.CACHED;
                    } catch(IOException | SQLException e) {
                        throw new IllegalStateException("归档索引恢复失败",e);
                    } finally {
                        if(temporary!=null) try { Files.deleteIfExists(temporary); }
                        catch(IOException e) { log.warn("清理临时索引失败",e); }
                    }
                }
                byte[] object = (byte[]) cacheProvider.getObject("sqlLiteCache_" + layerName);
                // 将字节数组写入本地SQLite文件
                FileUtil.writeBytes(object, dbFilePath);
                return true;
            } else {
                return false;
            }
        } else {
            try {
                // 先检查缓存状态
                CacheStatus status = getCacheStatus();
                if (status != CacheStatus.CACHED) {
                    return false;
                } else {
                    return true;
                }
            } catch (SQLException e) {
                log.error("获取缓存状态失败", e);
                return false;
            }
        }
    }

    @Override
    public void doPreCacheEnd() {
        try {
            // 在完成构建时建立查询索引，不能让每张瓦片的文件名查询扫描整个目录表。
            try (Connection connection = getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("CREATE INDEX IF NOT EXISTS idx_tile_directory_file_name ON tile_central_directory(file_name)");
                sql.execute("CREATE INDEX IF NOT EXISTS idx_tile_directory_xyz ON tile_central_directory(x,y,z)");
            }
            // 更新状态为缓存中
            updateCacheStatus(CacheStatus.CACHED);
            CacheProvider cacheProvider = getCacheProvider();
            File dbFile = new File(getDbFilePath());
            // 默认仅使用本机 SQLite。空缓存提供器无需将整份索引装入堆内存。
            if (cacheProvider instanceof FileCacheProvider) {
                // 单文件上传前确认 WAL 已归并，防止只备份主文件却丢失已提交的目录记录。
                try(Connection connection=getConnection();Statement sql=connection.createStatement();
                    ResultSet checkpoint=sql.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                    if(!checkpoint.next() || checkpoint.getInt(1)!=0) throw new SQLException("索引仍被读取，无法确认备份快照");
                }
                ((FileCacheProvider)cacheProvider).putFile("sqlLiteCache_"+layerName,dbFile.toPath(),-1);
            } else if (!(cacheProvider instanceof NoOpCacheProvider)) {
                cacheProvider.put("sqlLiteCache_" + layerName, FileUtil.readBytes(dbFile), -1);
            }
            log.info("图层{}缓存成功，文件大小:{}", layerName, DataSizeUtil.format(dbFile.length()));
        } catch (Exception e) {
            log.error("图层{}缓存失败", layerName, e);
            try {
                // 更新状态为缓存失败
                updateCacheStatus(CacheStatus.CACHE_FAILED);
            } catch (SQLException ex) {
                log.error("更新缓存失败状态失败", ex);
            }
            throw new IllegalStateException("归档索引完成状态保存失败", e);
        }
    }

    @Override
    public void doPreCacheStart() {
        try {
            init();
            // 已导出的备份也须失效，否则本地文件移走后可能恢复旧索引。
            getCacheProvider().evict("sqlLiteCache_" + layerName);
            try (Connection connection = getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement status = connection.prepareStatement("UPDATE cache_status SET cache_status=?,cache_size=0,cache_time=NULL,last_update=CURRENT_TIMESTAMP WHERE layer_name=?");
                     PreparedStatement source = connection.prepareStatement("DELETE FROM archive_source WHERE layer_name=?");
                     Statement entries = connection.createStatement()) {
                    // 就绪状态、旧源身份和旧行在同一事务中退出，读取不能看到半份当前索引。
                    status.setString(1, CacheStatus.CACHING.name()); status.setString(2, layerName); status.executeUpdate();
                    source.setString(1, layerName); source.executeUpdate();
                    entries.executeUpdate("DELETE FROM " + TABLE_NAME);
                    connection.commit();
                } catch (SQLException | RuntimeException e) {
                    connection.rollback();
                    throw e;
                }
            }
            log.info("图层{}缓存开始 ", layerName);
        } catch (Exception e) {
            log.error("图层{}缓存失败", layerName, e);
            try {
                // 更新状态为缓存失败
                updateCacheStatus(CacheStatus.CACHE_FAILED);
            } catch (SQLException ex) {
                log.error("更新缓存失败状态失败", ex);
            }
            throw new IllegalStateException("归档索引初始化失败", e);
        }
    }

    @Override
    public void doPreCacheFailed() {
        try {
            updateCacheStatus(CacheStatus.CACHE_FAILED);
            try (Connection connection = getConnection(); PreparedStatement source = connection.prepareStatement("DELETE FROM archive_source WHERE layer_name=?")) {
                source.setString(1, layerName); source.executeUpdate();
            }
            getCacheProvider().evict("sqlLiteCache_" + layerName);
        }
        catch (SQLException e) { throw new IllegalStateException("无法保存归档失败状态", e); }
    }

    @Override
    public void delCache() {
        CacheProvider cacheProvider = getCacheProvider();
        cacheProvider.evict("sqlLiteCache_" + layerName);
        File dbFile = new File(getDbFilePath());
        FileUtil.del(dbFile);
    }

    @Override
    public CacheProvider getCacheProvider() {
        return new NoOpCacheProvider();
    }

    // 私有辅助方法
    private void setParameters(PreparedStatement stmt, TileCentralDirectoryModel entry) throws SQLException {
        stmt.setLong(1, entry.getLocalHeaderOffset());
        stmt.setObject(2, entry.getDataOffset());
        stmt.setLong(3, entry.getCompressionMethod());
        stmt.setLong(4, entry.getCompressedSize());
        stmt.setLong(5, entry.getUncompressedSize());
        stmt.setString(6, entry.getName());
        stmt.setInt(7, entry.getEntrySize());
        stmt.setBoolean(8, entry.isDirectoryIs());
        stmt.setString(9, entry.getXyzPath());
        stmt.setString(10, entry.getX());
        stmt.setString(11, entry.getY());
        stmt.setString(12, entry.getZ());
        stmt.setString(13, entry.getFileName());
        stmt.setObject(14, entry.getCrc32());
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
        // 只读路径也兼容尚未重建的旧索引，不因缺CRC列而修改或拒绝旧缓存。
        ResultSetMetaData columns = rs.getMetaData();
        for (int i = 1; i <= columns.getColumnCount(); i++) {
            if ("crc32".equalsIgnoreCase(columns.getColumnName(i)) && rs.getObject(i) != null) {
                entry.setCrc32(rs.getLong(i));
                break;
            }
        }
        return entry;
    }

    /**
     * 缓存状态信息类
     */
    public static class CacheStatusInfo {
        private String layerName;
        private CacheStatus cacheStatus;
        private Timestamp cacheTime;
        private long cacheSize;
        private Timestamp lastUpdate;

        // Getters and Setters
        public String getLayerName() {
            return layerName;
        }

        public void setLayerName(String layerName) {
            this.layerName = layerName;
        }

        public CacheStatus getCacheStatus() {
            return cacheStatus;
        }

        public void setCacheStatus(CacheStatus cacheStatus) {
            this.cacheStatus = cacheStatus;
        }

        public Timestamp getCacheTime() {
            return cacheTime;
        }

        public void setCacheTime(Timestamp cacheTime) {
            this.cacheTime = cacheTime;
        }

        public long getCacheSize() {
            return cacheSize;
        }

        public void setCacheSize(long cacheSize) {
            this.cacheSize = cacheSize;
        }

        public Timestamp getLastUpdate() {
            return lastUpdate;
        }

        public void setLastUpdate(Timestamp lastUpdate) {
            this.lastUpdate = lastUpdate;
        }
    }

    public void close() {

    }
}
