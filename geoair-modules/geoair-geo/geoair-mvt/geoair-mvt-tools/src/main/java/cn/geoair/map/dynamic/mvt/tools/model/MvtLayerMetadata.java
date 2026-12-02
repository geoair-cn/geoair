package cn.geoair.map.dynamic.mvt.tools.model;

import cn.geoair.base.data.model.annotation.GaModel;
import cn.geoair.base.data.model.annotation.GaModelField;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;

/** 单个样本瓦片中的内部图层，不代表整个瓦片集的完整字段列表。 */
@Data
@GaModel(text = "MVT内部图层样本")
public class MvtLayerMetadata {
    @GaModelField(text = "MVT内部图层原名")
    private String name;
    @GaModelField(text = "MVT图层格式版本")
    private int version;
    @GaModelField(text = "瓦片局部坐标范围")
    private int extent = 4096;
    @GaModelField(text = "样本中的字段及已观察类型")
    private Map<String, String> fields = new LinkedHashMap<>();
    @GaModelField(text = "样本中的几何类型")
    private Set<String> geometryTypes = new LinkedHashSet<>();
    @GaModelField(text = "样本图层要素数")
    private long featureCount;
    @GaModelField(text = "实际几何局部坐标四至，依次为最小X、最小Y、最大X、最大Y；空图层无范围")
    private List<Long> geometryBounds;
}
