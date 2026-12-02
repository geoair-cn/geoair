package cn.geoair.map.dynamic.mvt.tools.decode;

import cn.geoair.map.dynamic.mvt.tools.model.MvtLayerMetadata;
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * 解析单片MVT的原始内部图层、字段类型和几何类型，不依赖ZIP或发布服务。
 * 读取器配置在构造时复制，可并发复用；解析结果仅代表当前瓦片，不代表整个数据集。
 */
public final class MvtMetadataReader {
    private static final String UNKNOWN = "Unknown";
    private static final String STRING = "String";
    private static final String NUMBER = "Number";
    private static final String BOOLEAN = "Boolean";
    private static final String MIXED = "Mixed";
    private final MvtReadLimits limits;

    public MvtMetadataReader() { this(new MvtReadLimits()); }

    public MvtMetadataReader(MvtReadLimits limits) {
        if (limits == null) throw new IllegalArgumentException("MVT解析限制不能为空");
        this.limits = limits.copy();
    }

    /** 自动识别gzip；零字节是合法空MVT，格式损坏和资源超限均抛出IOException。 */
    public MvtTileMetadata read(byte[] original) throws IOException {
        if (original == null || original.length > limits.getMaxMvtBytes())
            throw new IOException("MVT正文为空或超过解析上限");
        boolean gzip = isGzip(original);
        byte[] bytes = gzip ? decodeGzip(original, limits.getMaxMvtBytes()) : original;
        MvtTileMetadata result = new MvtTileMetadata();
        result.setGzip(gzip);
        result.setDecodedBytes(bytes.length);
        if (bytes.length == 0) { result.setEmpty(true); return result; }
        MvtProtoCursor input = new MvtProtoCursor(bytes);
        Set<String> names = new HashSet<>();
        while (input.hasRemaining()) {
            int tag = input.tag();
            if ((tag >>> 3) == 3) {
                input.requireWire(tag, 2);
                if (result.getLayers().size() >= limits.getMaxLayers()) throw new IOException("MVT内部图层数超过上限");
                MvtLayerMetadata layer = layer(input.message());
                if (!names.add(layer.getName())) throw new IOException("单瓦片包含重复的内部图层名");
                result.getLayers().add(layer);
            } else input.skip(tag & 7);
        }
        if (result.getLayers().isEmpty()) throw new IOException("MVT内容不包含有效MVT图层");
        boolean empty = true;
        for (MvtLayerMetadata layer : result.getLayers()) if (layer.getFeatureCount() > 0) empty = false;
        result.setEmpty(empty);
        return result;
    }

    public static boolean isGzip(byte[] bytes) {
        return bytes != null && bytes.length >= 2 && (bytes[0] & 255) == 31 && (bytes[1] & 255) == 139;
    }

    /** 受限解码gzip正文，原始字节是否保留由调用方决定。 */
    public static byte[] decodeGzip(byte[] bytes, int maxBytes) throws IOException {
        if (bytes == null || maxBytes <= 0) throw new IOException("MVT压缩正文或解压上限不合法");
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(bytes));
                ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maxBytes, 8192))) {
            byte[] buffer = new byte[8192];
            int size;
            int written = 0;
            while ((size = input.read(buffer)) >= 0) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("MVT gzip解码已中断");
                if (size > maxBytes - written) throw new IOException("MVT gzip展开大小超过上限");
                output.write(buffer, 0, size);
                written += size;
            }
            return output.toByteArray();
        }
    }

    private MvtLayerMetadata layer(MvtProtoCursor message) throws IOException {
        MvtProtoCursor fieldsPass = message.duplicate();
        MvtLayerMetadata layer = new MvtLayerMetadata();
        List<String> keys = new ArrayList<>();
        List<String> values = new ArrayList<>();
        boolean versionSeen = false;
        while (fieldsPass.hasRemaining()) {
            int tag = fieldsPass.tag(), field = tag >>> 3;
            if (field == 1) { fieldsPass.requireWire(tag, 2); layer.setName(fieldsPass.string()); }
            else if (field == 3) {
                fieldsPass.requireWire(tag, 2);
                if (keys.size() >= limits.getMaxFieldsPerLayer()) throw new IOException("MVT图层字段数超过上限");
                keys.add(fieldsPass.string());
            } else if (field == 4) {
                fieldsPass.requireWire(tag, 2);
                if (values.size() >= limits.getMaxValuesPerLayer()) throw new IOException("MVT图层属性值数超过上限");
                values.add(valueType(fieldsPass.message()));
            } else if (field == 5 || field == 15) {
                fieldsPass.requireWire(tag, 0);
                long value = fieldsPass.varint();
                if (value <= 0 || value > Integer.MAX_VALUE) throw new IOException("MVT图层范围或版本不合法");
                if (field == 5) layer.setExtent((int) value);
                else { layer.setVersion((int) value); versionSeen = true; }
            } else fieldsPass.skip(tag & 7);
        }
        if (layer.getName() == null || layer.getName().isEmpty() || !versionSeen
                || (layer.getVersion() != 1 && layer.getVersion() != 2))
            throw new IOException("MVT图层缺少有效名称或格式版本");
        for (String key : keys) layer.getFields().put(key, UNKNOWN);
        // protobuf字段顺序无保证，第二次遍历在键值字典完整后解析要素，避免保存全部tags。
        while (message.hasRemaining()) {
            int tag = message.tag();
            if ((tag >>> 3) == 2) {
                message.requireWire(tag, 2);
                if (layer.getFeatureCount() >= limits.getMaxFeaturesPerLayer()) throw new IOException("MVT图层要素数超过上限");
                feature(message.message(), layer, keys, values);
                layer.setFeatureCount(layer.getFeatureCount() + 1);
            } else message.skip(tag & 7);
        }
        return layer;
    }

    private String valueType(MvtProtoCursor value) throws IOException {
        String result = UNKNOWN;
        while (value.hasRemaining()) {
            int tag = value.tag(), field = tag >>> 3;
            String type = UNKNOWN;
            if (field == 1) { value.requireWire(tag, 2); value.string(); type = STRING; }
            else if (field == 2) { value.requireWire(tag, 5); value.skip(5); type = NUMBER; }
            else if (field == 3) { value.requireWire(tag, 1); value.skip(1); type = NUMBER; }
            else if (field >= 4 && field <= 7) {
                value.requireWire(tag, 0); value.varint(); type = field == 7 ? BOOLEAN : NUMBER;
            } else value.skip(tag & 7);
            if (!UNKNOWN.equals(type)) result = UNKNOWN.equals(result) || result.equals(type) ? type : MIXED;
        }
        return result;
    }

    private void feature(MvtProtoCursor feature, MvtLayerMetadata layer, List<String> keys,
            List<String> values) throws IOException {
        Long pendingKey = null;
        MvtGeometryValidator geometry = new MvtGeometryValidator();
        while (feature.hasRemaining()) {
            int tag = feature.tag(), field = tag >>> 3;
            if (field == 2) {
                int wire = tag & 7;
                if (wire == 2) {
                    MvtProtoCursor packed = feature.message();
                    while (packed.hasRemaining()) {
                        long item = packed.varint();
                        if (pendingKey == null) pendingKey = item;
                        else { attribute(layer, keys, values, pendingKey, item); pendingKey = null; }
                    }
                } else if (wire == 0) {
                    long item = feature.varint();
                    if (pendingKey == null) pendingKey = item;
                    else { attribute(layer, keys, values, pendingKey, item); pendingKey = null; }
                } else throw new IOException("MVT属性索引编码类型不合法");
            } else if (field == 3) {
                feature.requireWire(tag, 0);
                long type = feature.varint();
                if (type < 0 || type > 3) throw new IOException("MVT几何类型不合法");
                if (type != 0) layer.getGeometryTypes().add(type == 1 ? "Point" : type == 2 ? "LineString" : "Polygon");
            } else if (field == 4) {
                if ((tag & 7) == 2) {
                    MvtProtoCursor packed = feature.message();
                    while (packed.hasRemaining()) geometry.accept(packed.varint());
                } else if ((tag & 7) == 0) geometry.accept(feature.varint());
                else throw new IOException("MVT几何字段编码类型不合法");
            } else feature.skip(tag & 7);
        }
        if (pendingKey != null) throw new IOException("MVT属性索引不是成对的键和值");
        geometry.finish();
        List<Long> bounds = geometry.bounds();
        if (bounds != null) {
            List<Long> previous = layer.getGeometryBounds();
            layer.setGeometryBounds(previous == null ? bounds : Arrays.asList(
                    Math.min(previous.get(0), bounds.get(0)), Math.min(previous.get(1), bounds.get(1)),
                    Math.max(previous.get(2), bounds.get(2)), Math.max(previous.get(3), bounds.get(3))));
        }
    }

    private void attribute(MvtLayerMetadata layer, List<String> keys, List<String> values,
            long key, long value) throws IOException {
        if (key < 0 || key >= keys.size() || value < 0 || value >= values.size())
            throw new IOException("MVT属性索引超出键值字典");
        String name = keys.get((int) key), type = values.get((int) value), old = layer.getFields().get(name);
        layer.getFields().put(name, UNKNOWN.equals(old) || old.equals(type) ? type : MIXED);
    }

}
