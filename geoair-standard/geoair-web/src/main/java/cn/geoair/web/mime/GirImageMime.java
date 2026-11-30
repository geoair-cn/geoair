package cn.geoair.web.mime;

import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import cn.geoair.tools.image.GirImageFormat;

public class GirImageMime extends BaseMimeType {

    /**
     * 将公共编解码结果映射到已有 MIME 单例，不改变其他图片格式的既有语义。
     *
     * @param imageFormat 已识别或选定的 PNG/JPEG 格式
     * @return 对应的标准 MIME
     */
    public static GirImageMime fromImageFormat(GirImageFormat imageFormat) {
        if (imageFormat == null) {
            throw new IllegalArgumentException("图片实际格式尚未确定");
        }
        switch (imageFormat) {
            case PNG:
                return png;
            case JPEG:
                return jpeg;
            default:
                throw new IllegalArgumentException("图片输出仅支持 PNG 或 JPEG");
        }
    }


    private static GiLogger log = GirLoggerFactory.getLogger(GirImageMime.class);


    public static final GirImageMime png =
            new GirImageMime("image/png", "png", "png", "image/png") {
                public boolean isCompatible(String otherMimeType) {
                    return super.isCompatible(otherMimeType)
                           || otherMimeType.startsWith("image/png");
                }
            };

    public static final GirImageMime jpeg =
            new GirImageMime("image/jpeg", "jpeg", "jpeg", "image/jpeg") {


            };
    public static final GirImageMime webp =
            new GirImageMime("image/webp", "webp", "webp", "image/webp") {


            };

    public static final GirImageMime gif =
            new GirImageMime("image/gif", "gif", "gif", "image/gif");

    public static final GirImageMime tiff =
            new GirImageMime("image/tiff", "tiff", "tiff", "image/tiff");

    public static final GirImageMime png8 =
            new GirImageMime("image/png", "png8", "png", "image/png8") {


            };

    public static final GirImageMime png24 =
            new GirImageMime("image/png", "png24", "png", "image/png24");

    public static final GirImageMime png_24 =
            new GirImageMime(
                    "image/png; mode=24bit",
                    "png_24",
                    "png",
                    "image/png;%20mode=24bit");

    public static final GirImageMime dds =
            new GirImageMime("image/dds", "dds", "dds", "image/dds");

    public static final GirImageMime jpegPng =
            new GirImageMime(
                    "image/vnd.jpeg-png", "jpeg-png", "jpeg-png", "image/vnd.jpeg-png");

    public static final GirImageMime jpegPng8 =
            new GirImageMime(
                    "image/vnd.jpeg-png8",
                    "jpeg-png8",
                    "jpeg-png8",
                    "image/vnd.jpeg-png8"
            );

    private GirImageMime(
            String mimeType,
            String fileExtension,
            String internalName,
            String format) {
        super(mimeType, fileExtension, internalName, format);
    }


}
