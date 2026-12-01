package cn.geoair.tools.image;

import java.awt.Color;

/** 每次处理的限制和编码选项；调用方应在并发调用前完成配置。 */
public class GirImageEncodeOptions {
    public static final int DEFAULT_MAX_BYTES = 16 * 1024 * 1024;
    public static final long DEFAULT_MAX_PIXELS = 8L * 1024 * 1024;
    public static final float DEFAULT_JPEG_QUALITY = 0.9f;

    private float jpegQuality = DEFAULT_JPEG_QUALITY;
    private Color jpegBackground = Color.WHITE;
    private int maxInputBytes = DEFAULT_MAX_BYTES;
    private int maxOutputBytes = DEFAULT_MAX_BYTES;
    private long maxPixels = DEFAULT_MAX_PIXELS;
    private int maxWidth = Integer.MAX_VALUE;
    private int maxHeight = Integer.MAX_VALUE;
    private boolean optimizeHuffmanTables;

    public float getJpegQuality() { return jpegQuality; }
    public void setJpegQuality(float jpegQuality) {
        if (Float.isNaN(jpegQuality) || Float.isInfinite(jpegQuality) || jpegQuality < 0 || jpegQuality > 1)
            throw new IllegalArgumentException("JPEG 质量应为0至1");
        this.jpegQuality = jpegQuality;
    }
    public Color getJpegBackground() { return jpegBackground; }
    public void setJpegBackground(Color jpegBackground) {
        if (jpegBackground == null || jpegBackground.getAlpha() != 255)
            throw new IllegalArgumentException("JPEG 底色不能为空且必须不透明");
        this.jpegBackground = jpegBackground;
    }
    public int getMaxInputBytes() { return maxInputBytes; }
    public void setMaxInputBytes(int maxInputBytes) {
        if (maxInputBytes < 1) throw new IllegalArgumentException("输入图片字节上限必须大于0");
        this.maxInputBytes = maxInputBytes;
    }
    public int getMaxOutputBytes() { return maxOutputBytes; }
    public void setMaxOutputBytes(int maxOutputBytes) {
        if (maxOutputBytes < 1) throw new IllegalArgumentException("输出图片字节上限必须大于0");
        this.maxOutputBytes = maxOutputBytes;
    }
    public long getMaxPixels() { return maxPixels; }
    public void setMaxPixels(long maxPixels) {
        if (maxPixels < 1) throw new IllegalArgumentException("图片像素上限必须大于0");
        this.maxPixels = maxPixels;
    }
    public int getMaxWidth() { return maxWidth; }
    public void setMaxWidth(int maxWidth) {
        if (maxWidth < 1) throw new IllegalArgumentException("图片宽度上限必须大于0");
        this.maxWidth = maxWidth;
    }
    public int getMaxHeight() { return maxHeight; }
    public void setMaxHeight(int maxHeight) {
        if (maxHeight < 1) throw new IllegalArgumentException("图片高度上限必须大于0");
        this.maxHeight = maxHeight;
    }
    public boolean isOptimizeHuffmanTables() { return optimizeHuffmanTables; }
    public void setOptimizeHuffmanTables(boolean optimizeHuffmanTables) { this.optimizeHuffmanTables = optimizeHuffmanTables; }

    /** 操作开始时复制，避免编码器依赖调用方后续修改的选项。 */
    GirImageEncodeOptions copy() {
        GirImageEncodeOptions copy = new GirImageEncodeOptions();
        copy.setJpegQuality(jpegQuality);
        copy.setJpegBackground(jpegBackground);
        copy.setMaxInputBytes(maxInputBytes);
        copy.setMaxOutputBytes(maxOutputBytes);
        copy.setMaxPixels(maxPixels);
        copy.setMaxWidth(maxWidth);
        copy.setMaxHeight(maxHeight);
        copy.setOptimizeHuffmanTables(optimizeHuffmanTables);
        return copy;
    }
}
