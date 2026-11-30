package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import cn.geoair.base.percent.GiProgressReporter;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryException;
import cn.hutool.core.io.unit.DataSizeUtil;
import java.io.Serializable;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.spark.scheduler.SparkListener;
import org.apache.spark.scheduler.SparkListenerStageCompleted;
import org.apache.spark.scheduler.SparkListenerStageSubmitted;
import org.apache.spark.scheduler.SparkListenerTaskEnd;
import org.apache.spark.ExceptionFailure;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.util.LongAccumulator;

/** V3 多图层切片专用的 Spark 执行进度跟踪器。 */
final class V3ProgressTracker implements Serializable {

    private static final long serialVersionUID = 1L;
    private static final String TASK_PROPERTY = "gtc.v3.task.id";
    private final transient SparkSession sparkSession;
    private final String previousTaskId;
    private final LongAccumulator tilesWritten;
    private final LongAccumulator batchesWritten;
    private final LongAccumulator bytesWritten;
    private final LongAccumulator featuresRead;
    private final LongAccumulator emptyGeometryFeatures;
    private final LongAccumulator rejectedGeometryFeatures;
    private final LongAccumulator geometryFailures;
    private final LongAccumulator pointFeaturesWritten;
    private final LongAccumulator lineFeaturesWritten;
    private final LongAccumulator polygonFeaturesWritten;
    private final long startTime = System.currentTimeMillis();
    private final int totalStages;
    private final AtomicInteger currentStageIndex = new AtomicInteger();
    private final Map<Integer, String> stageNames = new ConcurrentHashMap<>();
    private final V3ProgressSparkListener listener;

    private V3ProgressTracker(SparkSession sparkSession, int totalStages, GiProgressReporter reporter) {
        this.sparkSession = sparkSession;
        this.previousTaskId = sparkSession.sparkContext().getLocalProperty(TASK_PROPERTY);
        this.totalStages = totalStages;
        this.tilesWritten = sparkSession.sparkContext().longAccumulator("v3TilesWritten");
        this.batchesWritten = sparkSession.sparkContext().longAccumulator("v3BatchesWritten");
        this.bytesWritten = sparkSession.sparkContext().longAccumulator("v3BytesWritten");
        this.featuresRead = sparkSession.sparkContext().longAccumulator("v3FeaturesRead");
        this.emptyGeometryFeatures = sparkSession.sparkContext().longAccumulator("v3EmptyGeometryFeatures");
        this.rejectedGeometryFeatures = sparkSession.sparkContext().longAccumulator("v3RejectedGeometryFeatures");
        this.geometryFailures = sparkSession.sparkContext().longAccumulator("v3GeometryFailures");
        this.pointFeaturesWritten = sparkSession.sparkContext().longAccumulator("v3PointFeaturesWritten");
        this.lineFeaturesWritten = sparkSession.sparkContext().longAccumulator("v3LineFeaturesWritten");
        this.polygonFeaturesWritten = sparkSession.sparkContext().longAccumulator("v3PolygonFeaturesWritten");
        String taskId = Long.toHexString(System.nanoTime()) + "-" + Thread.currentThread().getId();
        this.listener = new V3ProgressSparkListener(reporter, geometryFailures, taskId);
        // Spark localProperty 只影响当前调用线程，分布式 Stage 会携带该值供失败统计隔离。
        sparkSession.sparkContext().setLocalProperty(TASK_PROPERTY, taskId);
        sparkSession.sparkContext().addSparkListener(listener);
    }

    static V3ProgressTracker init(SparkSession sparkSession, int totalStages, GiProgressReporter reporter) {
        return new V3ProgressTracker(sparkSession, totalStages, reporter);
    }

    void setStageName(String name) {
        int index = currentStageIndex.get();
        stageNames.put(index, name);
        listener.setCurrentStageName(name);
        System.out.println("[阶段 " + (index + 1) + "/" + totalStages + "] " + name + " 开始...");
    }

    void completeStage(String... extraInfo) {
        int index = currentStageIndex.getAndIncrement();
        StringBuilder message = new StringBuilder(String.format("[阶段 %d/%d] ▓▓▓▓▓▓▓▓▓▓ 100%% | %-10s | 耗时: %s",
                index + 1, totalStages, stageNames.getOrDefault(index, "阶段" + (index + 1)), duration(System.currentTimeMillis() - startTime)));
        for (String info : extraInfo) {
            message.append(" | ").append(info);
        }
        if (tilesWritten.value() > 0) message.append(" | 瓦片: ").append(String.format("%,d", tilesWritten.value()));
        if (batchesWritten.value() > 0) message.append(" | 批次: ").append(String.format("%,d", batchesWritten.value()));
        if (bytesWritten.value() > 0) message.append(" | 数据量: ").append(DataSizeUtil.format(bytesWritten.value()));
        System.out.println(message);
    }

    void printSummary() {
        long elapsed = System.currentTimeMillis() - startTime;
        System.out.println("═══════════════════════════════════════════════════════════════");
        System.out.println("  V3 多图层切片任务完成汇总");
        if (featuresRead.value() > 0) System.out.printf("  要素总数:   %,d%n", featuresRead.value());
        System.out.printf("  空几何跳过: %,d%n", emptyGeometryFeatures.value());
        System.out.printf("  旧修复拒绝/失败尝试: %,d / %,d%n",
                rejectedGeometryFeatures.value(), geometryFailures.value());
        System.out.printf("  输出点/线/面: %,d / %,d / %,d%n",
                pointFeaturesWritten.value(), lineFeaturesWritten.value(), polygonFeaturesWritten.value());
        if (tilesWritten.value() > 0) System.out.printf("  写入瓦片:   %,d%n", tilesWritten.value());
        if (batchesWritten.value() > 0) System.out.printf("  批次总数:   %,d%n", batchesWritten.value());
        if (bytesWritten.value() > 0) System.out.printf("  数据总量:   %s%n", DataSizeUtil.format(bytesWritten.value()));
        System.out.printf("  总耗时:     %s%n", duration(elapsed));
        System.out.println("═══════════════════════════════════════════════════════════════");
    }

    LongAccumulator getTilesWritten() { return tilesWritten; }
    LongAccumulator getBatchesWritten() { return batchesWritten; }
    LongAccumulator getBytesWritten() { return bytesWritten; }
    LongAccumulator getFeaturesRead() { return featuresRead; }
    LongAccumulator getEmptyGeometryFeatures() { return emptyGeometryFeatures; }
    LongAccumulator getRejectedGeometryFeatures() { return rejectedGeometryFeatures; }
    LongAccumulator getGeometryFailures() { return geometryFailures; }
    LongAccumulator getPointFeaturesWritten() { return pointFeaturesWritten; }
    LongAccumulator getLineFeaturesWritten() { return lineFeaturesWritten; }
    LongAccumulator getPolygonFeaturesWritten() { return polygonFeaturesWritten; }

    /** Driver 收尾时移除本次监听器，并恢复调用线程原有的 Spark 属性。 */
    void close() {
        try {
            sparkSession.sparkContext().removeSparkListener(listener);
        } finally {
            sparkSession.sparkContext().setLocalProperty(TASK_PROPERTY, previousTaskId);
        }
    }

    private static String duration(long millis) {
        long seconds = millis / 1000;
        return seconds / 60 > 0 ? String.format("%dm %ds", seconds / 60, seconds % 60) : String.format("%ds", seconds);
    }

    /** 仅在 Driver 端监听 V3 Spark Stage，向调用方传递阶段进度。 */
    private static final class V3ProgressSparkListener extends SparkListener implements Serializable {
        private static final long serialVersionUID = 1L;
        private final GiProgressReporter reporter;
        private final LongAccumulator geometryFailures;
        private final String taskId;
        private final Set<Integer> geometryStageIds = ConcurrentHashMap.newKeySet();
        private final Map<Integer, AtomicInteger> completed = new ConcurrentHashMap<>();
        private final Map<Integer, Integer> totals = new ConcurrentHashMap<>();
        private volatile String currentStageName = "";

        private V3ProgressSparkListener(GiProgressReporter reporter, LongAccumulator geometryFailures,
                String taskId) {
            this.reporter = reporter;
            this.geometryFailures = geometryFailures;
            this.taskId = taskId;
        }
        private void setCurrentStageName(String currentStageName) { this.currentStageName = currentStageName; }

        @Override
        public void onStageSubmitted(SparkListenerStageSubmitted event) {
            int stageId = event.stageInfo().stageId();
            if (event.properties() != null && taskId.equals(event.properties().getProperty(TASK_PROPERTY))) {
                geometryStageIds.add(stageId);
            }
            totals.put(stageId, event.stageInfo().numTasks());
            completed.put(stageId, new AtomicInteger());
        }

        @Override
        public void onTaskEnd(SparkListenerTaskEnd event) {
            // Spark 不汇总失败 task 的普通累加器更新，在 Driver 统计明确的几何失败尝试。
            if (geometryStageIds.contains(event.stageId()) && event.reason() instanceof ExceptionFailure) {
                ExceptionFailure failure = (ExceptionFailure) event.reason();
                if (MvtGeometryException.class.getName().equals(failure.className())) {
                    geometryFailures.add(1L);
                }
            }
            AtomicInteger done = completed.get(event.stageId());
            Integer total = totals.get(event.stageId());
            if (done != null && total != null && reporter != null) reporter.report((long) total, (long) done.incrementAndGet());
        }

        @Override
        public void onStageCompleted(SparkListenerStageCompleted event) {
            int stageId = event.stageInfo().stageId();
            Integer total = totals.get(stageId);
            AtomicInteger done = completed.get(stageId);
            if (total != null && done != null) System.out.printf("[Stage %d] 完成 | %s | 任务: %d/%d%n", stageId, currentStageName, done.get(), total);
        }
    }
}
