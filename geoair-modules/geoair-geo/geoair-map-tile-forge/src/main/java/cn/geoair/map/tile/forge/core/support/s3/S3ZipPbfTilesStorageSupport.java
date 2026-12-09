package cn.geoair.map.tile.forge.core.support.s3;

import cn.geoair.map.tile.forge.core.GirLayerConfigContextHelper;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.support.local.LocalZipPbfTilesStorageSupport;
import cn.geoair.map.tile.forge.core.zip.ICompressionHandler;
import cn.geoair.map.tile.forge.core.zip.S3CompressionHandler;

/** S3 ZIP原始PBF适配，直接使用已有S3范围读取与凭据配置。 */
public class S3ZipPbfTilesStorageSupport extends LocalZipPbfTilesStorageSupport {
    public S3ZipPbfTilesStorageSupport(GirLayerConfigContextHelper contextHelper) { super(contextHelper); }

    @Override
    protected GirStorageType storageType() { return GirStorageType.S3_ZIP; }

    @Override
    public ICompressionHandler getICompressionHandler() {
        if (compressionHandler == null) compressionHandler = new S3CompressionHandler();
        return compressionHandler;
    }
}
