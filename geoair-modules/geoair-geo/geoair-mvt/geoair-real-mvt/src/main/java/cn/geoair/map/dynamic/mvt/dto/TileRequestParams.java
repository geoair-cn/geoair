package cn.geoair.map.dynamic.mvt.dto;

import cn.geoair.base.data.model.annotation.GaModelField;
import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import cn.geoair.base.util.GutilObject;
import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.codec.Base32;
import cn.hutool.core.util.URLUtil;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONReader;
import com.alibaba.fastjson2.annotation.JSONType;
import com.alibaba.fastjson2.annotation.JSONField;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import cn.hutool.crypto.digest.DigestUtil;
import java.util.ArrayList;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Date;
import java.lang.reflect.Array;
import org.locationtech.jts.geom.Geometry;

import java.util.List;

import lombok.Data;


@Data
@JSONType(deserializeFeatures = JSONReader.Feature.ErrorOnEnumNotMatch)
public class TileRequestParams {
    public static GiLogger log = GirLoggerFactory.getLogger();
    @GaModelField(text = "数据库资源ID")
    private String dsId;

    @GaModelField(text = "当前的切面名称")
    private String schemaName;

    @GaModelField(text = "表名或者sql")
    private String tbNameOrSql;

    @GaModelField(text = "当前表的srid")
    private String srid;

    @GaModelField(text = "空间字段名称")
    private String geomFieldName;

    @GaModelField(text = "字段列表")
    @Deprecated
    private String keepFields;

    @GaModelField(text = "响应所有字段")
    private boolean keepFieldAll;

    @GaModelField(text = "最小层级")
    private int minZoom;

    @GaModelField(text = "true就是4490网格，false就是3857网格")
    private boolean geoIs = false;

    @GaModelField(text = "坐标系转换，与isGeo相匹配，保证数据与网格的坐标系一致")
    private String transform;

    @GaModelField(text = "字段列表")
    private List<String> keepFieldList;

    @GaModelField(text = "几何输出模式，缺省为原始几何，按枚举名称序列化")
    @JSONField(deserializeUsing = MvtGeometryModeReader.class)
    private MvtGeometryMode geometryMode = MvtGeometryMode.ORIGINAL;

    @GaModelField(text = "可选业务标识字段，必须在允许输出字段内，字符串或大整数通过属性保留")
    private String idFieldName;

    private JSONObject tempVariables = new JSONObject();


    public static TileRequestParams fromBase32(String baseString) {
        try {
            // 缓存未命中，执行原逻辑
            String encode = URLUtil.decode(baseString);
            String s = Base32.decodeStr(encode);
            TileRequestParams params = fromJson(s);
//            TileRequestParams params = JSON.parseObject(s, TileRequestParams.class);
            return params;
        } catch (Exception e) {
            // 处理异常（如解码失败）
            throw new IllegalArgumentException("解析瓦片 Base32 参数失败：编码或几何输出模式无效", e);
        }
    }

    /** 统一解析入口，旧 JSON 缺省字段仍兼容，未知模式不回退。 */
    public static TileRequestParams fromJson(String json) {
        JSONObject object = JSON.parseObject(json);
        if (object == null) {
            throw new IllegalArgumentException("瓦片参数不能为空");
        }
        MvtGeometryMode mode = MvtGeometryMode.parse(object.getString("geometryMode"));
        object.put("geometryMode", mode.name());
        return object.toJavaObject(TileRequestParams.class, JSONReader.Feature.ErrorOnEnumNotMatch);
    }

    public MvtGeometryMode getGeometryMode() {
        return geometryMode == null ? MvtGeometryMode.ORIGINAL : geometryMode;
    }

    public void setGeometryMode(MvtGeometryMode geometryMode) {
        this.geometryMode = geometryMode == null ? MvtGeometryMode.ORIGINAL : geometryMode;
    }

    /** 外部执行器/瓦片缓存应使用完整参数身份，避免模式和字段白名单串用；不暴露参数原文。 */
    public String cacheKey(String layerName, int z, int x, int y) {
        return DigestUtil.sha256Hex(JSON.toJSONString(this) + "\n" + layerName + "\n" + z + "/" + x + "/" + y);
    }

    public String toBase32() {
        // 序列化为JSON时，忽略值为null的字段
        String jsonStr = JSON.toJSONString(this);
        // 移除空值，压缩体积
        JSONObject jsonObject = JSON.parseObject(jsonStr);
        jsonObject.entrySet().removeIf(entry -> GutilObject.isEmpty(entry.getValue()));
        // 对处理后的JSON字符串进行Base32编码
        String encode = Base32.encode(jsonObject.toString());
        return encode;
    }

    public static void main(String[] args) {
        System.out.println(
                fromBase32(
                        "PMRGOZLPEI5GMYLMONSSYITUOJQW443GN5ZG2IR2EI2DGMRWEIWCEZDTJFSCEORTGIWCE3LJNZNG633NEI5DSLBCORRE4YLNMVHXEU3RNQRDUITTMVWGKY3UEAVCAZTSN5WSA53POJVWM3DPO4XFYITQMFZGGZLML4YDQMBRLQRCELBCM5SW63KGNFSWYZCOMFWWKIR2EJTWK33NEIWCE43DNBSW2YKOMFWWKIR2EJ3W64TLMZWG65ZCFQRGWZLFOBDGSZLMMRGGS43UEI5FWITJMQRCYIS2IRBE2IRMEJNEITKDEIWCERCXIJGSELBCIRLU2QZCFQRFQWSRJBBE2IRMEJMFUUKIJVBSELBCKNDFQWRCFQRFGRSCJARCYISCJBMVSIRMEJNFUTKKEIWCEU2OIRNFUTKKEIWCETSZIRGUUIRMEJDUITKKEIWCER2CLJHFITKKEIWCEWKKJJBE4VCNJIRCYISKKNMUITKKEIWCEV2MLFGUUIRMEJDFUWSUEIWCEWSTJVBSELBCKFGEYWBCFQRFCTCYLIRCYISEJJFEOIRMEJCEUUSREIWCEWSTIJECELBCKFNEQIRMEJIUYURCFQREOWKRJMRCYIS2JQRCYISCIRBUIWKIEIWCEWKUEIWCEUKTKFJVEUJCFQRFCU22LJJFCIRMEJDEUIRMEJHEWSSZJVFCELBCLJDUUVCNJIRCYIS2I5NE4TKKEIWCEV2MKJMU2SRCFQREQWSKLFGUUIRMEJLUYR2TJVFCELBCKFKFUVCNJIRCYISXJJMU2SRCFQRFAR2SLJGUUIRMEJIEOUS2JJCSELBCINJE2SRCFQREGUSKIURCYIS2JRGUUIRMEJNEYSSFEIWCEWSKINNE2SRCFQRFUSSDLJFEKIRMEJCFSRCCJVFCELBCIRMUIQSKIURCYISZKBNFSRC2IZMUUIRMEJJUUTSLLFFCELBCKRME2SRCFQRFSRCNJIRCYISMIRGUUIRMEJBUITKKEIWCEU2ZJVFCELBCKFKFIRCNJIRCYISRLJJU2SRCFQRFUWSBJFGUUIRMEJJU4RC2LJAUSTKKEIWCEUKRIZNEEQ2TJURCYISRKRNFIIRMEJLUUWKZLERCYISTKFFFSTKKEIWCEU2RJJMUURJCFQRFCVCGKMRCYISRKRDFGTKKEIWCEUKUIZJUURJCFQRFCU22LFGUUIRMEJIVGWSZJZMUITKKEIWCEUKTLJMUORCNJIRCYISRKNNFSSSTLFCE2SRCFQRFCU22LFLUYWKNJIRCYISRKNNFSWSNINGCELBCKFNE2SRCFQRFCWSOLFCE2SRCFQRFCWSHIRGUUIRMEJIVUSSTLFCE2SRCFQRFCWSXJRMU2SRCFQRFCWS2JVBUYIRMEJJUQTKKEIWCEU2IJZMUITKKEIWCEU2IJJJVSRCNJIRCYISTJBLUYWKNJIRCYISEIZNEMWKKEIWCERCGLJDEMV2SKERCYISCJBJVIRCGJIRCYITSMVWWC4TLEIWCE5LJMQRF2LBCONZGSZBCHIRDIMZSGYRH2"));
    }

    public TileRequestParams copy() {
        TileRequestParams params = new TileRequestParams();
        BeanUtil.copyProperties(this, params);
        params.keepFieldList = keepFieldList == null ? null : new ArrayList<>(keepFieldList);
        params.tempVariables = copyVariables(tempVariables);
        return params;
    }

    /** 复制已知可变值并保留自定义对象类型；未知扩展对象沿用旧引用语义，应由 Helper 只读使用。 */
    public static JSONObject copyVariables(JSONObject variables) {
        return variables == null ? null : (JSONObject) copyTemporaryValue(variables);
    }

    private static Object copyTemporaryValue(Object value) {
        if (value instanceof Geometry) {
            return ((Geometry) value).copy();
        }
        if (value instanceof Date) {
            return ((Date) value).clone();
        }
        if (value instanceof JSONObject) {
            JSONObject result = new JSONObject();
            for (Map.Entry<String, Object> entry : ((JSONObject) value).entrySet()) {
                result.put(entry.getKey(), copyTemporaryValue(entry.getValue()));
            }
            return result;
        }
        if (value instanceof Map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                result.put(entry.getKey(), copyTemporaryValue(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List) {
            List<Object> result = value instanceof JSONArray ? new JSONArray() : new ArrayList<>();
            for (Object element : (List<?>) value) {
                result.add(copyTemporaryValue(element));
            }
            return result;
        }
        if (value instanceof Set) {
            Set<Object> result = new LinkedHashSet<>();
            for (Object element : (Set<?>) value) {
                result.add(copyTemporaryValue(element));
            }
            return result;
        }
        if (value != null && value.getClass().isArray()) {
            int length = Array.getLength(value);
            Object result = Array.newInstance(value.getClass().getComponentType(), length);
            for (int i = 0; i < length; i++) {
                Array.set(result, i, copyTemporaryValue(Array.get(value, i)));
            }
            return result;
        }
        return value;
    }

    /**
     * 向临时变量中设置值
     *
     * @param key   键
     * @param value 值
     */
    public void putTempVariable(String key, Object value) {
        if (tempVariables == null) {
            tempVariables = new JSONObject();
        }
        tempVariables.put(key, value);
    }

    /**
     * 从临时变量中获取值
     *
     * @param key 键
     * @return 值
     */
    public Object getTempVariable(String key) {
        if (tempVariables == null) {
            return null;
        }
        return tempVariables.get(key);
    }

    /**
     * 从临时变量中获取指定类型的值
     *
     * @param key   键
     * @param clazz 类型
     * @return 指定类型的值
     */
    public <T> T getTempVariable(String key, Class<T> clazz) {
        if (tempVariables == null) {
            return null;
        }
        return tempVariables.getObject(key, clazz);
    }
}
