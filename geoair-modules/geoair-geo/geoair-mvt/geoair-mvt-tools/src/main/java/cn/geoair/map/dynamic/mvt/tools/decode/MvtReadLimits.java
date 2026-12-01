package cn.geoair.map.dynamic.mvt.tools.decode;

import cn.geoair.base.data.model.annotation.GaModel;
import cn.geoair.base.data.model.annotation.GaModelField;
import lombok.Data;

/** MVT元数据解析的资源上限，构造读取器时形成独立配置快照。 */
@Data
@GaModel(text = "MVT元数据读取限制")
public class MvtReadLimits {
    @GaModelField(text = "原始正文与gzip展开字节上限")
    private int maxMvtBytes = 33554432;
    @GaModelField(text = "单瓦片内部图层数量上限")
    private int maxLayers = 512;
    @GaModelField(text = "单图层键字典数量上限")
    private int maxFieldsPerLayer = 8192;
    @GaModelField(text = "单图层值字典数量上限")
    private int maxValuesPerLayer = 262144;
    @GaModelField(text = "单图层要素数量上限")
    private int maxFeaturesPerLayer = 1000000;

    public MvtReadLimits copy() {
        if (maxMvtBytes <= 0 || maxLayers <= 0 || maxFieldsPerLayer <= 0
                || maxValuesPerLayer <= 0 || maxFeaturesPerLayer <= 0)
            throw new IllegalArgumentException("MVT解析资源上限必须为正数");
        MvtReadLimits copy = new MvtReadLimits();
        copy.setMaxMvtBytes(maxMvtBytes);
        copy.setMaxLayers(maxLayers);
        copy.setMaxFieldsPerLayer(maxFieldsPerLayer);
        copy.setMaxValuesPerLayer(maxValuesPerLayer);
        copy.setMaxFeaturesPerLayer(maxFeaturesPerLayer);
        return copy;
    }
}
