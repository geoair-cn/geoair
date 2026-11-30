package cn.geoair.map.dynamic.mvt.dto;

import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import com.alibaba.fastjson2.JSONReader;
import com.alibaba.fastjson2.reader.ObjectReader;

import java.lang.reflect.Type;

/** 对直接 JSON Bean 解析同样严格校验，不能把数字当作枚举 ordinal。 */
public final class MvtGeometryModeReader implements ObjectReader<MvtGeometryMode> {
    @Override
    public MvtGeometryMode readObject(JSONReader reader, Type fieldType, Object fieldName, long features) {
        return reader.nextIfNull() ? MvtGeometryMode.ORIGINAL : MvtGeometryMode.parse(reader.readString());
    }
}
