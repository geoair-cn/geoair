package cn.geoair.map.tile.forge.core.zip;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

/** 手工构造规范MVT样片，独立于被测解析器。 */
final class PbfFixtureBytes {
    private PbfFixtureBytes() { }

    static byte[] point(String layerName) throws IOException {
        ByteArrayOutputStream feature = new ByteArrayOutputStream();
        number(feature, 1, 1);
        bytes(feature, 2, new byte[]{0, 0});
        number(feature, 3, 1);
        bytes(feature, 4, new byte[]{9, 2, 4});
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        bytes(value, 1, "样片".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream layer = new ByteArrayOutputStream();
        bytes(layer, 1, layerName.getBytes(StandardCharsets.UTF_8));
        bytes(layer, 2, feature.toByteArray());
        bytes(layer, 3, "name".getBytes(StandardCharsets.UTF_8));
        bytes(layer, 4, value.toByteArray());
        number(layer, 5, 4096);
        number(layer, 15, 2);
        ByteArrayOutputStream tile = new ByteArrayOutputStream();
        bytes(tile, 3, layer.toByteArray());
        return tile.toByteArray();
    }

    static byte[] gzip(byte[] input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(output)) { gzip.write(input); }
        return output.toByteArray();
    }

    private static void number(ByteArrayOutputStream out, int field, long value) {
        varint(out, field << 3); varint(out, value);
    }

    private static void bytes(ByteArrayOutputStream out, int field, byte[] value) throws IOException {
        varint(out, (field << 3) | 2); varint(out, value.length); out.write(value);
    }

    private static void varint(ByteArrayOutputStream out, long value) {
        while ((value & ~127L) != 0) { out.write((int) ((value & 127) | 128)); value >>>= 7; }
        out.write((int) value);
    }
}
