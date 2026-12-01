package cn.geoair.map.dynamic.mvt.tools.decode;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** 受限protobuf游标，长度和varint均在当前消息边界内检查。 */
final class MvtProtoCursor {
    private final byte[] bytes;
    private final int end;
    private int position;

    MvtProtoCursor(byte[] bytes) { this(bytes, 0, bytes.length); }

    MvtProtoCursor(byte[] bytes, int start, int length) {
        if (bytes == null || start < 0 || length < 0 || start > bytes.length - length)
            throw new IllegalArgumentException("MVT游标范围不合法");
        this.bytes = bytes;
        this.position = start;
        this.end = start + length;
    }

    int position() { return position; }

    boolean hasRemaining() { return position < end; }

    long varint() throws IOException {
        long value = 0;
        for (int i = 0; i < 10; i++) {
            if (position >= end) throw new IOException("MVT的varint字段被截断");
            int next = bytes[position++] & 255;
            if (i == 9 && next > 1) throw new IOException("MVT的varint超过64位");
            value |= (long) (next & 127) << (i * 7);
            if ((next & 128) == 0) return value;
        }
        throw new IOException("MVT的varint字段不合法");
    }

    int tag() throws IOException {
        long tag = varint();
        if (tag <= 0 || tag > 0xffffffffL || (tag >>> 3) == 0)
            throw new IOException("MVT字段标记不合法");
        return (int) tag;
    }

    int size() throws IOException {
        long length = varint();
        if (length < 0 || length > end - position) throw new IOException("MVT子消息长度越界");
        return (int) length;
    }

    MvtProtoCursor message() throws IOException {
        int length = size();
        MvtProtoCursor result = new MvtProtoCursor(bytes, position, length);
        position += length;
        return result;
    }

    String string() throws IOException {
        int size = size();
        String result;
        try {
            result = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, position, size)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("MVT字符串不是有效UTF-8", invalid);
        }
        position += size;
        return result;
    }

    MvtProtoCursor duplicate() { return new MvtProtoCursor(bytes, position, end - position); }

    void skip(int wire) throws IOException {
        if (wire == 0) { varint(); return; }
        if (wire == 1) { advance(8); return; }
        if (wire == 2) { advance(size()); return; }
        if (wire == 5) { advance(4); return; }
        throw new IOException("MVT包含不支持的protobuf编码类型");
    }

    private void advance(int size) throws IOException {
        if (size < 0 || size > end - position) throw new IOException("MVT字段被截断");
        position += size;
    }

    void requireWire(int tag, int expected) throws IOException {
        if ((tag & 7) != expected) throw new IOException("MVT字段编码类型不匹配");
    }
}
