package cn.geoair.map.tile.forge.core.support;

import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.zip.model.RootPathInfo;

/** 原始PBF包的通用读取入口，不依赖Servlet参数处理。 */
public interface IPbfTileStorageSupport extends ITileStorageSupport {
    /** 按所选根下的原始相对路径读取，缺失时返回exists=false。 */
    TileRequest readTile(GirLayerConfigContext context, String relativePath);

    /** 本次读取同时限制ZIP压缩正文、ZIP展开正文及已有缓存正文。 */
    TileRequest readTile(GirLayerConfigContext context, String relativePath, long maxEntryBytes);

    RootPathInfo resolveRoot(GirLayerConfigContext context);
}
