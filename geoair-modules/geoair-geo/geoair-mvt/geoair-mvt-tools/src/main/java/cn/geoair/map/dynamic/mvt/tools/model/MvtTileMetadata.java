package cn.geoair.map.dynamic.mvt.tools.model;

import cn.geoair.base.data.model.annotation.GaModel;
import cn.geoair.base.data.model.annotation.GaModelField;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 样本瓦片的解析结果，元数据覆盖仅限当前已读取瓦片。 */
@Data
@GaModel(text = "MVT瓦片元数据样本")
public class MvtTileMetadata {
    @GaModelField(text = "内部图层样本")
    private List<MvtLayerMetadata> layers = new ArrayList<>();
    @GaModelField(text = "是否空瓦片")
    private boolean empty;
    @GaModelField(text = "原始正文是否gzip编码")
    private boolean gzip;
    @GaModelField(text = "解码后正文大小")
    private int decodedBytes;
}
