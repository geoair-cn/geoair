package cn.geoair.map.tile.forge.core.support.local;

import cn.geoair.map.tile.forge.core.GirLayerConfigContextHelper;
import cn.geoair.map.dynamic.mvt.tools.decode.MvtReadLimits;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.cache.TileCache;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.pbf.PbfTilePaths;
import cn.geoair.map.tile.forge.core.support.AbstractZipDirectoryGetter;
import cn.geoair.map.tile.forge.core.support.IPbfTileStorageSupport;
import cn.geoair.map.tile.forge.core.zip.ICompressionHandler;
import cn.geoair.map.tile.forge.core.zip.LocalCompressionHandler;
import cn.geoair.map.tile.forge.core.zip.ProgressConsumer;
import cn.geoair.map.tile.forge.core.zip.ZipPaths;
import cn.geoair.map.tile.forge.core.zip.ZipRootResolver;
import cn.geoair.map.tile.forge.core.zip.cache.LayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.TileCentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.CentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.RootPathInfo;
import cn.geoair.web.mime.GirApplicationMime;
import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.IdUtil;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Locale;

/** 本地ZIP原始PBF适配，复用共享索引、偏移读取、CRC校验和缓存。 */
public class LocalZipPbfTilesStorageSupport extends AbstractZipDirectoryGetter implements IPbfTileStorageSupport {
    private static final long DEFAULT_MAX_ENTRY_BYTES = new MvtReadLimits().getMaxMvtBytes();
    protected ICompressionHandler compressionHandler;

    public LocalZipPbfTilesStorageSupport(GirLayerConfigContextHelper contextHelper) {
        super(contextHelper);
    }

    @Override
    public ICompressionHandler getICompressionHandler() {
        if (compressionHandler == null) compressionHandler = new LocalCompressionHandler();
        return compressionHandler;
    }

    protected GirStorageType storageType() { return GirStorageType.LOCAL_ZIP; }

    protected void requireContext(GirLayerConfigContext context) {
        if (context == null || context.getMapTileType() != GirMapTileType.PBF_TILES
                || context.getStorageType() != storageType())
            throw new IllegalArgumentException("PBF读取需要匹配的原始PBF类型及ZIP存储配置");
    }

    @Override
    public TileRequest getTileData(GirLayerConfigContext context, String first, String second, String third) {
        requireContext(context);
        String relative = ZipPaths.number(first) + "/" + ZipPaths.number(second) + "/"
                + ZipPaths.number(third) + "." + PbfTilePaths.format(context.getFormat());
        return readTile(context, relative);
    }

    @Override
    public TileRequest readTile(GirLayerConfigContext context, String relativePath) {
        return readTile(context, relativePath, DEFAULT_MAX_ENTRY_BYTES);
    }

    @Override
    public TileRequest readTile(GirLayerConfigContext context, String relativePath, long maxEntryBytes) {
        requireContext(context);
        TileRequest response = zipResources.readTile(context, PbfTilePaths.requireRelativeTile(relativePath), maxEntryBytes);
        response.setMimeType(GirApplicationMime.mapboxVector);
        return response;
    }

    @Override
    public RootPathInfo resolveRoot(GirLayerConfigContext context) {
        requireContext(context);
        return zipResources.root(context);
    }

    @Override
    public RootPathInfo preCheckZipAndGetRoot(GirLayerConfigContext context, ICompressionHandler reader) throws IOException {
        requireContext(context);
        return ZipRootResolver.resolve(context, reader);
    }

    @Override
    public TileCentralDirectoryModel tranToTileModel(CentralDirectoryModel entry) {
        // 索引构建器已剥离选定根，只接收其直属数字三级路径，忽略备份与附带归档。
        if (entry.isDirectoryIs() || !PbfTilePaths.isRelativeTile(entry.getName())) return null;
        String[] parts = entry.getName().split("/");
        TileCentralDirectoryModel tile = new TileCentralDirectoryModel();
        BeanUtil.copyProperties(entry, tile);
        tile.setId(IdUtil.getSnowflakeNextId());
        tile.setZ(parts[0]); tile.setX(parts[1]);
        tile.setY(parts[2].substring(0, parts[2].lastIndexOf('.')));
        tile.setXyzPath(parts[0] + "/" + parts[1] + "/" + tile.getY());
        tile.setFileName(entry.getName());
        return tile;
    }

    @Override
    public void preCacheTiles(GirLayerConfigContext context, TileCache cache, ProgressConsumer progress) {
        requireContext(context);
        preCacheCentralDir(context, progress == null ? Collections.emptyList() : Collections.singletonList(progress));
        if (cache == null) return;
        String format = PbfTilePaths.format(context.getFormat());
        // 顺序读取并写入调用方缓存，避免百万条目一次提交到无界任务队列。
        try (LayerPerFileDao index = contextHelper.getLayerPerFileDao(context)) {
            index.findAll(entry -> {
                String relative = entry.getFileName();
                if (PbfTilePaths.isRelativeTile(relative) && relative.toLowerCase(Locale.ROOT).endsWith("." + format.toLowerCase(Locale.ROOT))) {
                    TileRequest tile = readTile(context, relative);
                    if (tile.isExists()) cache.putTile(cache.buildTileCacheKey(context.getDataId(),
                            entry.getZ(), entry.getY(), entry.getX()), tile, format);
                }
            });
        } catch (IOException | SQLException error) {
            throw new IllegalStateException("PBF瓦片预缓存失败", error);
        }
    }
}
