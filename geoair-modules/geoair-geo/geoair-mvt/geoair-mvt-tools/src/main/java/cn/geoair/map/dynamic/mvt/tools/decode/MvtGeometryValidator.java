package cn.geoair.map.dynamic.mvt.tools.decode;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/** 连续验证重复几何字段；同一命令的参数可以跨protobuf打包片段。 */
final class MvtGeometryValidator {
    private static final long UINT32_MAX = 0xffffffffL;
    private long parameters;
    private boolean moved;
    private long x;
    private long y;
    private long pendingX;
    private Long minX;
    private long minY;
    private long maxX;
    private long maxY;

    void accept(long value) throws IOException {
        if (value < 0 || value > UINT32_MAX) throw new IOException("MVT几何整数超过32位");
        if (parameters > 0) {
            // 在既有命令校验中累计坐标，不构造几何对象，也不重复解析protobuf。
            long delta = (value >>> 1) ^ -(value & 1);
            if ((parameters & 1) == 0) pendingX = delta;
            else {
                try { x = Math.addExact(x, pendingX); y = Math.addExact(y, delta); }
                catch (ArithmeticException overflow) { throw new IOException("MVT几何累计坐标溢出", overflow); }
                if (minX == null) { minX = x; minY = y; maxX = x; maxY = y; }
                else { minX = Math.min(minX, x); minY = Math.min(minY, y); maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); }
            }
            parameters--;
            return;
        }
        int id = (int) (value & 7);
        long count = value >>> 3;
        if (count == 0 || (id != 1 && id != 2 && id != 7) || (id != 1 && !moved))
            throw new IOException("MVT几何命令序列不合法");
        if (id == 7) {
            if (count != 1) throw new IOException("MVT闭合命令数量不合法");
        } else {
            moved = true;
            parameters = count * 2;
        }
    }

    void finish() throws IOException {
        if (parameters != 0) throw new IOException("MVT几何坐标参数被截断");
    }

    List<Long> bounds() { return minX == null ? null : Arrays.asList(minX, minY, maxX, maxY); }
}
