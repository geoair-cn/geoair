package cn.geoair.tools.image;

import java.util.List;

/** 格式选择：显式参数、路径、调用方默认；仍为空时由编解码工具保持真实源格式。 */
public final class GirImageFormatResolver {
    private GirImageFormatResolver() { }

    public static GirImageFormat resolveRequested(List<String> values, String rawPath) {
        return resolve(values, rawPath, null);
    }

    public static GirImageFormat resolve(List<String> values, String rawPath, GirImageFormat defaultFormat) {
        return choose(values, GirImageFormats.fromRawPath(rawPath), defaultFormat);
    }

    public static GirImageFormat resolveDecodedPath(List<String> values, String decodedPath, GirImageFormat defaultFormat) {
        return choose(values, GirImageFormats.fromDecodedPath(decodedPath), defaultFormat);
    }

    private static GirImageFormat choose(List<String> values, GirImageFormat suffix, GirImageFormat defaultFormat) {
        if (values != null && values.size() > 1) throw new IllegalArgumentException("format参数不能重复");
        String value = values == null || values.isEmpty() ? null : values.get(0);
        GirImageFormat requested = value == null || value.trim().isEmpty() ? null : GirImageFormats.parseOutput(value);
        if (requested != null && suffix != null && requested != suffix)
            throw new IllegalArgumentException("format参数与图片路径后缀不一致");
        return requested != null ? requested : suffix != null ? suffix : defaultFormat;
    }
}
