package cn.geoair.map.tile.forge.fuser.image;

import cn.geoair.map.tile.forge.fuser.utils.TileImageUtils;
import cn.geoair.map.tile.forge.fuser.utils.TileResourceLimits;
import cn.geoair.tools.image.GirImageCodec;
import cn.geoair.tools.image.GirImageEncodeOptions;
import cn.geoair.tools.image.GirImageFormat;
import cn.geoair.tools.image.GirImageFormats;
import cn.geoair.tools.image.GirImageResult;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;

/** 按真实图片内容识别格式；受限解码和编码复用库内统一资源限制。 */
public final class TileImageFormats {
    private TileImageFormats() { }

    public static String detect(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) throw new IOException("图片内容为空");
        if (bytes.length > TileResourceLimits.getMaxTileBytes()) throw new IOException("图片数据超过大小限制");
        if (commonFormat(bytes) != null) {
            GirImageEncodeOptions headerOptions = ordinaryOptions();
            // 这里只读取头部，随后由原限制抛出原来的参数异常；不会分配完整像素缓冲。
            headerOptions.setMaxPixels(Long.MAX_VALUE);
            headerOptions.setMaxWidth(Integer.MAX_VALUE);
            headerOptions.setMaxHeight(Integer.MAX_VALUE);
            GirImageResult result = GirImageCodec.inspect(bytes, headerOptions);
            // 公共像素上限之外，保留瓦片原有的宽、高单边限制，且在完整解码之前检查。
            TileResourceLimits.validateImageDimensions(result.getWidth(), result.getHeight());
            return result.getFormat().getCanonicalName();
        }
        // GIF等既有格式仍交给原有ImageIO识别，不因公共核心只开放PNG/JPEG而收窄。
        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("无法识别图片格式");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input,true,true);
                TileResourceLimits.validateImageDimensions(reader.getWidth(0),reader.getHeight(0));
                return canonical(reader.getFormatName());
            }
            finally { reader.dispose(); }
        }
    }
    /** JPEG别名归一化，服务响应格式与磁盘扩展名可独立维护。 */
    public static String canonical(String format) {
        String value=format==null ? "png" : format.toLowerCase(Locale.ROOT).replace("image/","");
        return "jpg".equals(value) ? "jpeg" : value;
    }

    public static byte[] toPng(byte[] bytes) throws IOException {
        String actual = detect(bytes);
        if (commonFormat(bytes) != null) {
            byte[] converted = GirImageCodec.convert(bytes, GirImageFormat.PNG, ordinaryOptions()).getBytes();
            // 旧toPng方法对PNG返回副本，其他普通转换入口仍可保持原字节透传。
            return "png".equals(actual) ? converted.clone() : converted;
        }
        BufferedImage image = TileImageUtils.readImage(bytes);
        if (image == null) throw new IOException("瓦片不是可读取的图片");
        try {
            return GirImageCodec.encode(image, GirImageFormat.PNG, ordinaryOptions());
        } finally { image.flush(); }
    }

    /** 仅签名分类，未知格式继续由既有分支处理；完整头部校验在inspect中执行。 */
    public static GirImageFormat commonFormat(byte[] bytes) {
        try { return GirImageFormats.detect(bytes); }
        catch (IOException unknownFormat) { return null; }
    }

    /** 将原瓦片限制传给公共核心，避免引入公共默认值后放宽现有限制。 */
    public static GirImageEncodeOptions ordinaryOptions() {
        GirImageEncodeOptions options = new GirImageEncodeOptions();
        options.setMaxInputBytes(TileResourceLimits.getMaxTileBytes());
        options.setMaxOutputBytes(TileResourceLimits.getMaxTileBytes());
        options.setMaxPixels(TileResourceLimits.getMaxImagePixels());
        options.setMaxWidth(TileResourceLimits.getMaxImageWidth());
        options.setMaxHeight(TileResourceLimits.getMaxImageHeight());
        options.setOptimizeHuffmanTables(true);
        return options;
    }
}
