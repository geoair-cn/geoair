package cn.geoair.tools.image;

import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** 在ImageIO缓存写入时限制最大位置，避免编码结束后才发现输出已经超限。 */
final class GirImageOutputStream extends MemoryCacheImageOutputStream {
    private final int maximum;

    GirImageOutputStream(OutputStream stream, int maximum) {
        super(stream);
        this.maximum = maximum;
    }

    @Override
    public void write(int value) throws IOException {
        checkLimit(1);
        super.write(value);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        if (bytes == null) throw new NullPointerException("图片输出字节不能为空");
        if (offset < 0 || length < 0 || offset > bytes.length - length) throw new IndexOutOfBoundsException();
        checkLimit(length);
        super.write(bytes, offset, length);
    }

    private void checkLimit(int length) throws IOException {
        if (streamPos > maximum - (long) length) throw new IOException("图片输出超过字节上限");
    }
}
