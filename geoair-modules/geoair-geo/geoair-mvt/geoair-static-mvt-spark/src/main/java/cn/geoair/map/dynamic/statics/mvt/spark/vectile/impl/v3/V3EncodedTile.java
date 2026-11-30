package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import cn.geoair.map.dynamic.mvt.tools.model.PbfInfo;
import vector_tile.VectorTile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.GZIPInputStream;

/** V3 最终 PBF 的实际输出类型计数；保持公开编码器的 PbfInfo 返回签名。 */
public final class V3EncodedTile extends PbfInfo {
    private static final long serialVersionUID = 1L;
    private long pointFeatures;
    private long lineFeatures;
    private long polygonFeatures;

    private V3EncodedTile() {
    }

    /** 只解码最终选中的产物，不把优化过程中被裁掉的几何计入统计。 */
    static V3EncodedTile of(byte[] bytes) throws IOException {
        V3EncodedTile result = new V3EncodedTile();
        result.setData(bytes);
        if (bytes == null || bytes.length == 0) {
            return result;
        }
        byte[] raw = bytes;
        if (bytes.length > 1 && bytes[0] == (byte) 0x1f && bytes[1] == (byte) 0x8b) {
            try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(bytes));
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    output.write(buffer, 0, length);
                }
                raw = output.toByteArray();
            }
        }
        VectorTile.Tile tile = VectorTile.Tile.parseFrom(raw);
        for (VectorTile.Tile.Layer layer : tile.getLayersList()) {
            for (VectorTile.Tile.Feature feature : layer.getFeaturesList()) {
                if (feature.getType() == VectorTile.Tile.GeomType.POINT) {
                    result.pointFeatures++;
                } else if (feature.getType() == VectorTile.Tile.GeomType.LINESTRING) {
                    result.lineFeatures++;
                } else if (feature.getType() == VectorTile.Tile.GeomType.POLYGON) {
                    result.polygonFeatures++;
                }
            }
        }
        return result;
    }

    public long getPointFeatures() {
        return pointFeatures;
    }

    public long getLineFeatures() {
        return lineFeatures;
    }

    public long getPolygonFeatures() {
        return polygonFeatures;
    }
}
