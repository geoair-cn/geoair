package cn.geoair.tools.image;

/** 图片处理结果；透传时保留原字节引用，调用方不得修改共享输入或结果数组。 */
public final class GirImageResult {
    private final byte[] bytes;
    private final GirImageFormat format;
    private final int width;
    private final int height;
    private final boolean converted;

    GirImageResult(byte[] bytes, GirImageFormat format, int width, int height, boolean converted) {
        this.bytes = bytes;
        this.format = format;
        this.width = width;
        this.height = height;
        this.converted = converted;
    }

    public byte[] getBytes() { return bytes; }
    public GirImageFormat getFormat() { return format; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public boolean isConverted() { return converted; }
}
