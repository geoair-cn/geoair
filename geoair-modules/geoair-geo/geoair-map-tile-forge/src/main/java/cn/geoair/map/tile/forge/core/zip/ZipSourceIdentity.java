package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 读取源元信息生成提取缓存键，并检查单次读取/构建期间源是否变化；不持久化为索引版本。 */
public final class ZipSourceIdentity {
    private ZipSourceIdentity() { }

    public static String of(GirLayerConfigContext context, ICompressionHandler handler) {
        String identity = context.getLayerName() + "\0" + context.getDataId() + "\0" + context.getStorageType() + "\0"
                + context.getMapTileType() + "\0" + context.getObjectKey() + "\0"
                + context.getTilePathPrefix() + "\0" + context.getFormat() + "\0"
                + handler.getSourceVersion(context.getObjectKey());
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte b : bytes) result.append(String.format("%02x", b & 255));
            return result.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
