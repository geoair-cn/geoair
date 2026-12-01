package cn.geoair.map.tile.forge.core.pbf;

import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import cn.geoair.map.dynamic.mvt.tools.decode.MvtMetadataReader;
import cn.geoair.map.dynamic.mvt.tools.decode.MvtReadLimits;
import cn.geoair.map.tile.forge.core.GirLayerConfigContextHelper;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.support.IPbfTileStorageSupport;
import cn.geoair.map.tile.forge.core.support.ITileStorageSupport;
import cn.geoair.map.tile.forge.core.support.TileStorageSupportAdapter;
import cn.geoair.map.tile.forge.core.zip.cache.ZipDirectoryGetter;
import cn.geoair.map.tile.forge.core.zip.model.RootPathInfo;

import java.io.IOException;

/** 原始PBF ZIP的通用编排入口，调用方提供既有上下文与根目录相对路径即可。 */
public final class PbfTileReader {
    private final TileStorageSupportAdapter adapter;
    private final MvtMetadataReader metadataReader;
    private final long maxEntryBytes;

    public PbfTileReader(GirLayerConfigContextHelper helper) { this(helper, new MvtReadLimits()); }

    public PbfTileReader(GirLayerConfigContextHelper helper, MvtReadLimits limits) {
        if (limits == null) throw new IllegalArgumentException("MVT解析限制不能为空");
        MvtReadLimits snapshot = limits.copy();
        this.adapter = TileStorageSupportAdapter.createIndependent(helper);
        this.metadataReader = new MvtMetadataReader(snapshot);
        this.maxEntryBytes = snapshot.getMaxMvtBytes();
    }

    private IPbfTileStorageSupport support(GirLayerConfigContext context) {
        if (context == null || context.getMapTileType() != GirMapTileType.PBF_TILES)
            throw new IllegalArgumentException("请选择原始PBF瓦片类型");
        ITileStorageSupport selected = adapter.getSupport(context);
        if (!(selected instanceof IPbfTileStorageSupport))
            throw new IllegalArgumentException("原始PBF首批支持本地ZIP及S3 ZIP存储");
        return (IPbfTileStorageSupport) selected;
    }

    public RootPathInfo resolveRoot(GirLayerConfigContext context) { return support(context).resolveRoot(context); }

    /** 读取原始正文；保留内层gzip，不在此交换数字段或转换坐标。 */
    public TileRequest readTile(GirLayerConfigContext context, String relativePath) {
        return support(context).readTile(context, relativePath, maxEntryBytes);
    }

    /** 元数据仅来自指定样片，不表示整套数据字段完整；缺少样片时返回null。 */
    public MvtTileMetadata readMetadata(GirLayerConfigContext context, String relativePath) throws IOException {
        TileRequest tile = readTile(context, relativePath);
        return tile.isExists() ? metadataReader.read(tile.getBytes()) : null;
    }

    /** 直接覆盖同一ZIP的当前索引并失效相关缓存，不建立业务索引版本。 */
    public void rebuildIndex(GirLayerConfigContext context) {
        ((ZipDirectoryGetter) support(context)).rebuildCentralDir(context);
    }
}
