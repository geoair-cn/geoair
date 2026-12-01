package cn.geoair.map.dynamic.statics.mvt.spark.vectile.dto.v3;

import com.alibaba.fastjson2.JSONReader;
import com.alibaba.fastjson2.reader.ObjectReader;

import java.lang.reflect.Type;

/** 显式校验图层几何模式，防止嵌套任务反序列化把未知枚举静默变成 null。 */
public final class MvtLayerGeometryModeReader implements ObjectReader<MvtLayerGeometryMode> {
    @Override
    public MvtLayerGeometryMode readObject(JSONReader reader, Type fieldType,
            Object fieldName, long features) {
        if (reader.nextIfNull()) {
            return MvtLayerGeometryMode.ORIGINAL;
        }
        String value = reader.readString();
        if (value == null || value.trim().isEmpty()) {
            return MvtLayerGeometryMode.ORIGINAL;
        }
        try {
            return MvtLayerGeometryMode.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知静态 MVT 几何输出模式，可用值为 ORIGINAL、CENTROID、BOUNDARY、LABEL_POINT");
        }
    }
}
