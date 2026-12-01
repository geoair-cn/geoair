package cn.geoair.map.tile.forge.core.zip.cache;

import cn.geoair.map.tile.forge.core.caches.CacheProvider;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;

import java.io.Closeable;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Consumer;

/**
 * @author ：zhangjun
 * @date ：Created in 2025/11/21 16:13
 * @description： TODO
 */
public interface LayerPerFileDao extends Closeable {

    /** 兼容旧调用方；当前索引不再保存源标识，新调用链不使用此方法。 */
    @Deprecated
    default String getArchiveVersion() throws SQLException { return null; }

    /** 兼容旧调用方的空操作，不再写入索引源标识。 */
    @Deprecated
    default void setArchiveVersion(String version) throws SQLException { }

    /**
     * 只查询已经完成的当前索引。内置实现同时检查完成状态，不创建或恢复索引文件。
     * 旧自定义DAO未实现此入口时返回null，由调用方从ZIP读取。
     */
    default TileCentralDirectoryModel findReadyByFileName(String fileName) throws SQLException { return null; }

    /** 兼容旧方法签名，源标识参数已弃用，只查询当前索引。 */
    @Deprecated
    default TileCentralDirectoryModel findReadyByFileName(String ignoredSource, String fileName) throws SQLException {
        return findReadyByFileName(fileName);
    }

    void init() throws SQLException;

    String getTableName();

    void insert(TileCentralDirectoryModel entry) throws SQLException;

    void batchInsert(List<TileCentralDirectoryModel> entries) throws SQLException;

    TileCentralDirectoryModel findByXyzPath(String xyzPath) throws SQLException;

    TileCentralDirectoryModel findByFileName(String fileName) throws SQLException;

    TileCentralDirectoryModel findByXyz(String x, String y, String z) throws SQLException;

    TileCentralDirectoryModel findById(Long id) throws SQLException;

    void findBySql(String sql, Consumer<TileCentralDirectoryModel> consumer) throws SQLException;

    void findAll(Consumer<TileCentralDirectoryModel> consumer) throws SQLException;

    boolean cacheEnableIs(GirLayerConfigContext layerConfigContext) throws SQLException;

    void doPreCacheEnd();

    void doPreCacheStart();

    /** 构建失败时保留可重试状态，旧驱动可继续沿用默认实现。 */
    default void doPreCacheFailed() { }

    void delCache();

    CacheProvider getCacheProvider();
}
