package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import java.io.Serializable;

/**
 * V3 多图层切片任务的写出统计。
 * <p>
 * 统计在切片过程中由 Spark 累加器汇总，任务结束后可直接读取，
 * 使用方无需再遍历输出目录或查询输出表。
 *
 * @author 张逢吉
 */
public class V3TileWriteStats implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 实际写出的瓦片数量 */
    private final long tilesWritten;
    /** 写出的瓦片数据总字节数（gzip 时为压缩后的字节数） */
    private final long bytesWritten;
    /** 批量写入的批次数量 */
    private final long batchesWritten;
    /** 读取到的要素数量 */
    private final long featuresRead;
    /** 归档文件最终大小（MBTiles / PMTiles），非归档输出为 0 */
    private final long archiveBytes;
    /** 空源几何或空派生边界的跳过数。 */
    private final long emptyGeometryFeatures;
    /** ORIGINAL/CENTROID 沿用旧修复流程时被拒绝的非空无效几何数。 */
    private final long rejectedGeometryFeatures;
    /** 已观察的几何失败尝试下界；确认几何失败的任务至少为 1，不代表唯一要素数或完整重试数。 */
    private final long geometryFailures;
    /** 实际 PBF 中的点、线、面要素数；跨瓦片副本分别计数，不按文字去重。 */
    private final long pointFeaturesWritten;
    private final long lineFeaturesWritten;
    private final long polygonFeaturesWritten;

    public V3TileWriteStats(long tilesWritten, long bytesWritten, long batchesWritten,
                            long featuresRead, long archiveBytes) {
        this(tilesWritten, bytesWritten, batchesWritten, featuresRead, archiveBytes, 0L, 0L, 0L, 0L);
    }

    public V3TileWriteStats(long tilesWritten, long bytesWritten, long batchesWritten,
            long featuresRead, long archiveBytes, long emptyGeometryFeatures,
            long pointFeaturesWritten, long lineFeaturesWritten, long polygonFeaturesWritten) {
        this(tilesWritten, bytesWritten, batchesWritten, featuresRead, archiveBytes,
                emptyGeometryFeatures, pointFeaturesWritten, lineFeaturesWritten,
                polygonFeaturesWritten, 0L, 0L);
    }

    public V3TileWriteStats(long tilesWritten, long bytesWritten, long batchesWritten,
            long featuresRead, long archiveBytes, long emptyGeometryFeatures,
            long pointFeaturesWritten, long lineFeaturesWritten, long polygonFeaturesWritten,
            long rejectedGeometryFeatures, long geometryFailures) {
        this.tilesWritten = tilesWritten;
        this.bytesWritten = bytesWritten;
        this.batchesWritten = batchesWritten;
        this.featuresRead = featuresRead;
        this.archiveBytes = archiveBytes;
        this.emptyGeometryFeatures = emptyGeometryFeatures;
        this.pointFeaturesWritten = pointFeaturesWritten;
        this.lineFeaturesWritten = lineFeaturesWritten;
        this.polygonFeaturesWritten = polygonFeaturesWritten;
        this.rejectedGeometryFeatures = rejectedGeometryFeatures;
        this.geometryFailures = geometryFailures;
    }

    public long getTilesWritten() {
        return tilesWritten;
    }

    public long getBytesWritten() {
        return bytesWritten;
    }

    public long getBatchesWritten() {
        return batchesWritten;
    }

    public long getFeaturesRead() {
        return featuresRead;
    }

    public long getArchiveBytes() {
        return archiveBytes;
    }

    public long getEmptyGeometryFeatures() {
        return emptyGeometryFeatures;
    }

    public long getRejectedGeometryFeatures() {
        return rejectedGeometryFeatures;
    }

    /** Spark 事件异步上报，此值为已观察失败尝试的下界，不用于推算无效要素总量。 */
    public long getGeometryFailures() {
        return geometryFailures;
    }

    public long getPointFeaturesWritten() {
        return pointFeaturesWritten;
    }

    public long getLineFeaturesWritten() {
        return lineFeaturesWritten;
    }

    public long getPolygonFeaturesWritten() {
        return polygonFeaturesWritten;
    }

    /**
     * 最终占用大小：归档输出取归档文件大小，其余取瓦片数据总字节数。
     */
    public long getOutputBytes() {
        return archiveBytes > 0L ? archiveBytes : bytesWritten;
    }

    @Override
    public String toString() {
        return "V3TileWriteStats{tiles=" + tilesWritten + ", bytes=" + bytesWritten
                + ", archiveBytes=" + archiveBytes + ", features=" + featuresRead
                + ", emptyGeometry=" + emptyGeometryFeatures + ", points=" + pointFeaturesWritten
                + ", lines=" + lineFeaturesWritten + ", polygons=" + polygonFeaturesWritten
                + ", rejected=" + rejectedGeometryFeatures + ", geometryFailures=" + geometryFailures + "}";
    }
}
