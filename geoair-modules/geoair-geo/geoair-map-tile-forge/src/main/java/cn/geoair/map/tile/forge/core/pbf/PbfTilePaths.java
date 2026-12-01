package cn.geoair.map.tile.forge.core.pbf;

import cn.geoair.map.tile.forge.core.zip.ZipPaths;
import cn.geoair.map.tile.forge.core.zip.ZipReadException;
import cn.geoair.map.tile.forge.core.zip.ZipReadFailure;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 仅识别原始数字路径，不解释网格、不交换行列、不翻转Y轴。 */
public final class PbfTilePaths {
    // 根只能为空或结束于目录分隔符，不能把L17等路径段的数字后缀识别为层级。
    private static final Pattern ENTRY = Pattern.compile("^((?:.*/)?)([0-9]+/[0-9]+/[0-9]+\\.(?:pbf|mvt))$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELATIVE = Pattern.compile("^[0-9]+/[0-9]+/[0-9]+\\.(?:pbf|mvt)$", Pattern.CASE_INSENSITIVE);

    private PbfTilePaths() { }

    /** 返回候选根目录，备份层级和附带ZIP等非数字路径返回null。 */
    public static String rootOf(String entryName) {
        if (!ZipPaths.safe(entryName)) return null;
        Matcher match = ENTRY.matcher(entryName);
        return match.matches() ? match.group(1) : null;
    }

    public static boolean isRelativeTile(String path) {
        return path != null && RELATIVE.matcher(path).matches();
    }

    /** 调用方必须提供所选根下的实际三段路径，路径大小写和前导零原样保留。 */
    public static String requireRelativeTile(String path) {
        ZipPaths.relative(path);
        if (!isRelativeTile(path))
            throw new ZipReadException(ZipReadFailure.INVALID_PATH, "PBF瓦片路径须为数字三级目录及pbf或mvt扩展名", null);
        return path;
    }

    public static String format(String format) {
        String actual = format == null || format.isEmpty() ? "pbf" : format;
        if (!"pbf".equalsIgnoreCase(actual) && !"mvt".equalsIgnoreCase(actual))
            throw new ZipReadException(ZipReadFailure.INVALID_PATH, "原始PBF瓦片格式仅支持pbf或mvt", null);
        return actual;
    }
}
