package cn.geoair.tools.image;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.plugins.jpeg.JPEGImageWriteParam;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/** 仅使用JDK的PNG/JPEG受限处理；同格式透传不解码整张图片，不改ImageIO全局状态。 */
public final class GirImageCodec {
    private GirImageCodec() { }

    /** 使用默认限制转换；目标为空时保持真实源格式，同格式返回原字节引用。 */
    public static GirImageResult convert(byte[] bytes, GirImageFormat target) throws IOException {
        return convert(bytes, target, new GirImageEncodeOptions());
    }

    /** 转换时不修改输入；选项为空使用默认值，同格式不会按质量参数再次压缩。 */
    public static GirImageResult convert(byte[] bytes, GirImageFormat target, GirImageEncodeOptions options) throws IOException {
        GirImageEncodeOptions settings = settings(options);
        GirImageResult info = inspect(bytes, settings);
        GirImageFormat chosen = target == null ? info.getFormat() : target;
        if (chosen == info.getFormat()) {
            if (bytes.length > settings.getMaxOutputBytes()) throw new IOException("图片输出超过字节上限");
            return info;
        }
        BufferedImage image = decode(bytes, settings);
        try {
            return new GirImageResult(encode(image, chosen, settings), chosen, image.getWidth(), image.getHeight(), true);
        } finally { image.flush(); }
    }

    /** 使用默认限制读取图片容器和头部，不解码完整像素。 */
    public static GirImageResult inspect(byte[] bytes) throws IOException {
        return inspect(bytes, new GirImageEncodeOptions());
    }

    /** 校验容器结构并读取头部尺寸，不保证所有像素可解码；不会分配完整像素缓冲。 */
    public static GirImageResult inspect(byte[] bytes, GirImageEncodeOptions options) throws IOException {
        GirImageEncodeOptions settings = settings(options);
        GirImageFormat format = validateInput(bytes, settings);
        try (ImageInputStream input = input(bytes)) {
            ImageReader reader = reader(input);
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                validateSize(width, height, settings);
                return new GirImageResult(bytes, format, width, height, false);
            } finally { reader.dispose(); }
        }
    }

    /** 使用默认限制解码，返回图片由调用方使用完后释放。 */
    public static BufferedImage decode(byte[] bytes) throws IOException {
        return decode(bytes, new GirImageEncodeOptions());
    }

    /** 先检查输入与头部尺寸再解码；返回图片由调用方使用完后调用flush释放。 */
    public static BufferedImage decode(byte[] bytes, GirImageEncodeOptions options) throws IOException {
        GirImageEncodeOptions settings = settings(options);
        validateInput(bytes, settings);
        try (ImageInputStream input = input(bytes)) {
            ImageReader reader = reader(input);
            try {
                reader.setInput(input, true, true);
                validateSize(reader.getWidth(0), reader.getHeight(0), settings);
                BufferedImage image = reader.read(0);
                if (image == null) throw new IOException("图片内容无法解码");
                return image;
            } finally { reader.dispose(); }
        }
    }

    /** 使用默认质量和白底编码，不修改或释放调用方传入的图片。 */
    public static byte[] encode(BufferedImage image, GirImageFormat target) throws IOException {
        return encode(image, target, new GirImageEncodeOptions());
    }

    /** 按明确格式编码；即使源图片已是同一格式，此方法也会重新编码。 */
    public static byte[] encode(BufferedImage image, GirImageFormat target, GirImageEncodeOptions options) throws IOException {
        if (image == null) throw new IOException("图片内容为空");
        if (target == null) throw new IllegalArgumentException("请选择图片输出格式");
        GirImageEncodeOptions settings = settings(options);
        validateSize(image.getWidth(), image.getHeight(), settings);
        BufferedImage output = image;
        if (target == GirImageFormat.JPEG) {
            // JPEG没有透明通道，灰度、索引色和透明图片都先转换成明确的不透明RGB。
            output = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = output.createGraphics();
            try {
                graphics.setColor(settings.getJpegBackground());
                graphics.fillRect(0, 0, output.getWidth(), output.getHeight());
                graphics.drawImage(image, 0, 0, null);
            } finally { graphics.dispose(); }
        }
        try {
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(target.getCanonicalName());
            if (!writers.hasNext()) throw new IOException("图片编码器不可用：" + target.getCanonicalName());
            ImageWriter writer = writers.next();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream stream = new GirImageOutputStream(bytes, settings.getMaxOutputBytes())) {
                writer.setOutput(stream);
                ImageWriteParam parameters = writer.getDefaultWriteParam();
                if (target == GirImageFormat.JPEG) {
                    parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    parameters.setCompressionQuality(settings.getJpegQuality());
                    if (parameters instanceof JPEGImageWriteParam)
                        ((JPEGImageWriteParam) parameters).setOptimizeHuffmanTables(settings.isOptimizeHuffmanTables());
                }
                writer.write(null, new IIOImage(output, null, null), parameters);
                stream.flush();
                return bytes.toByteArray();
            } finally { writer.dispose(); }
        } finally { if (output != image) output.flush(); }
    }

    private static GirImageEncodeOptions settings(GirImageEncodeOptions options) {
        return options == null ? new GirImageEncodeOptions() : options.copy();
    }

    private static ImageInputStream input(byte[] bytes) {
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
    }

    private static ImageReader reader(ImageInputStream input) throws IOException {
        Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) throw new IOException("图片解码器不可用");
        return readers.next();
    }

    private static void validateSize(int width, int height, GirImageEncodeOptions settings) throws IOException {
        if (width < 1 || height < 1 || width > settings.getMaxWidth() || height > settings.getMaxHeight()
                || (long) width * height > settings.getMaxPixels())
            throw new IOException("图片尺寸超过像素上限");
    }

    private static GirImageFormat validateInput(byte[] bytes, GirImageEncodeOptions settings) throws IOException {
        if (bytes == null || bytes.length == 0) throw new IOException("图片内容为空");
        if (bytes.length > settings.getMaxInputBytes()) throw new IOException("图片输入超过字节上限");
        GirImageFormat format = GirImageFormats.detect(bytes);
        if (format == GirImageFormat.PNG) validatePng(bytes);
        else if (bytes.length < 4 || bytes[bytes.length - 2] != (byte) 255 || bytes[bytes.length - 1] != (byte) 217)
            throw new IOException("JPEG图片内容不完整");
        return format;
    }

    private static void validatePng(byte[] bytes) throws IOException {
        int position = 8;
        boolean first = true;
        while (position <= bytes.length - 12) {
            long length = ((bytes[position] & 255L) << 24) | ((bytes[position + 1] & 255L) << 16)
                    | ((bytes[position + 2] & 255L) << 8) | (bytes[position + 3] & 255L);
            long end = position + 12L + length;
            if (end > bytes.length) throw new IOException("PNG图片内容不完整");
            if (first && (length != 13 || bytes[position + 4] != 'I' || bytes[position + 5] != 'H'
                    || bytes[position + 6] != 'D' || bytes[position + 7] != 'R'))
                throw new IOException("PNG图片头部无效");
            first = false;
            if (bytes[position + 4] == 'I' && bytes[position + 5] == 'E' && bytes[position + 6] == 'N' && bytes[position + 7] == 'D') {
                if (length == 0) return;
                throw new IOException("PNG图片结束标记无效");
            }
            position = (int) end;
        }
        throw new IOException("PNG图片内容不完整");
    }
}
