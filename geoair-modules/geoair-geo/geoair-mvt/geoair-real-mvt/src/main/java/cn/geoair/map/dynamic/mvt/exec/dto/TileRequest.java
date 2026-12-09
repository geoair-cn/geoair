package cn.geoair.map.dynamic.mvt.exec.dto;

import cn.geoair.map.dynamic.mvt.tools.model.PbfInfo;
import lombok.Data;
import java.util.Map;

/**
 * @author ：张逢吉
 * @date ：Created in 2025/12/19 14:04 @description： 返回结果集
 */
@Data
public class TileRequest {

    /** 瓦片数据 */
    PbfInfo pbfInfo;

    /** 是否成功标识 */
    boolean successIs;

    /** http请求地址 */
    String httpUrl;

    /** 源几何处理及最终 PBF 实际输出类型计数；缓冲副本按传输要素计数。 */
    Map<String, Long> geometryStatistics;
}
