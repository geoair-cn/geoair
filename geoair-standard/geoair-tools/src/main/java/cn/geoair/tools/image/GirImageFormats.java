package cn.geoair.tools.image;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Locale;

/** 图片名称、MIME、签名与路径解析，不读取业务元数据。 */
public final class GirImageFormats {
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    private GirImageFormats() { }

    /** 空值或未知值返回空，调用方可以明确区分未指定与严格参数错误。 */
    public static GirImageFormat fromName(String name) {
        if (name == null) return null;
        String value = name.trim().toLowerCase(Locale.ROOT);
        if ("png".equals(value) || "image/png".equals(value)) return GirImageFormat.PNG;
        if ("jpg".equals(value) || "jpeg".equals(value) || "image/jpg".equals(value) || "image/jpeg".equals(value))
            return GirImageFormat.JPEG;
        return null;
    }

    public static GirImageFormat parseOutput(String name) {
        GirImageFormat format = fromName(name);
        if (format == null) throw new IllegalArgumentException("图片输出格式仅支持png、jpg或jpeg");
        return format;
    }

    /** 只识别签名，不等同完整图片校验；需要受限读取请使用 GirImageCodec。 */
    public static GirImageFormat detect(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) throw new IOException("图片内容为空");
        if (bytes.length >= PNG_SIGNATURE.length) {
            boolean png = true;
            for (int i = 0; i < PNG_SIGNATURE.length; i++) if (bytes[i] != PNG_SIGNATURE[i]) png = false;
            if (png) return GirImageFormat.PNG;
        }
        if (bytes.length >= 3 && bytes[0] == (byte) 255 && bytes[1] == (byte) 216 && bytes[2] == (byte) 255)
            return GirImageFormat.JPEG;
        throw new IOException("无法识别PNG或JPEG图片格式");
    }

    /** 原始URI路径只解码一次；加号属于文件名，不按表单规则变为空格。 */
    public static GirImageFormat fromRawPath(String path) {
        if (path == null) return null;
        String clean = withoutQuery(path);
        try {
            return fromDecodedPath(URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8"));
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException("UTF-8字符集不可用", impossible);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("图片路径编码无效", invalid);
        }
    }

    /** 参数为已解码的纯路径，百分号、问号和井号可以是文件名的一部分，不重复解码。 */
    public static GirImageFormat fromDecodedPath(String path) {
        if (path == null) return null;
        int dot = path.lastIndexOf('.');
        if (dot <= path.lastIndexOf('/')) return null;
        return fromName(path.substring(dot + 1));
    }

    private static String withoutQuery(String value) {
        int query = value.indexOf('?');
        int fragment = value.indexOf('#');
        int end = query < 0 ? value.length() : query;
        if (fragment >= 0 && fragment < end) end = fragment;
        return value.substring(0, end);
    }
}
