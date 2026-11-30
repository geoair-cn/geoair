package cn.geoair.map.dynamic.mvt.tools.geometry;

import java.math.BigDecimal;
import java.math.BigInteger;

/** 业务标识的无损属性与标准 MVT 数值标识处理。 */
public final class MvtFeatureIdentity {
    public static final long MAX_SAFE_INTEGER = 9007199254740991L;

    private MvtFeatureIdentity() {
    }

    /** 仅精确、非负且不超过客户端安全整数范围的数值可写入 feature.id。字符串不转数值。 */
    public static Long numericId(Object value) {
        if (!(value instanceof Number)) {
            return null;
        }
        try {
            BigInteger integer = new BigDecimal(value.toString()).toBigIntegerExact();
            return integer.signum() >= 0 && integer.compareTo(BigInteger.valueOf(MAX_SAFE_INTEGER)) <= 0
                    ? integer.longValue() : null;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /** 大整数标识通过字符串属性传给客户端，避免 JavaScript 丢精度。 */
    public static Object attributeId(Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long || value instanceof BigInteger || value instanceof BigDecimal) {
            BigInteger integer;
            try {
                integer = new BigDecimal(value.toString()).toBigIntegerExact();
            } catch (ArithmeticException e) {
                return value;
            }
            if (integer.abs().compareTo(BigInteger.valueOf(MAX_SAFE_INTEGER)) > 0) {
                return integer.toString();
            }
        }
        return value;
    }
}
