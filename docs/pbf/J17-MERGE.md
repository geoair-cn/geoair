# J17 PBF 与 ZIP 合并验证

日期：2026-12-01。目标为 `geoair-j17/geoair-framework` 的 `feature/J17-dev`，合并前提交为 `824af03c`。

2026-12-02 新增的 PostgreSQL 批量接口及 `geometryBounds` 合并记录见 [12 月 2 日补充记录](J17-MERGE-20261202.md)。本页保留 12 月 1 日验证结果。

## 合并范围

本次完整合入远端 `feature/J8-dev` 新增的六个提交，保留原 Git 提交历史：

| 提交 | 内容 |
| --- | --- |
| `9b2e163a` | 已有 MVT 的有界元数据解析 |
| `b0043b09` | 当前 ZIP 索引重建、有界读取修复 |
| `eed2a86b` | 原始 PBF 瓦片包读取、元数据识别 |
| `d72d4279` | J8 接入说明及验证记录 |
| `da20062d` | 移除索引源版本持久化设计 |
| `379982a7` | 删除评审阶段的源标识兼容接口 |

生产代码涉及 `cn.geoair.devkit:geoair-mvt-tools:J17-dev-SNAPSHOT` 与 `cn.geoair.devkit:geoair-map-tile-forge:J17-dev-SNAPSHOT`。后者新增对前者的依赖；不存在反向依赖或循环，也未引入 Spark 运行依赖。

## 冲突与兼容处理

唯一 Git 内容冲突位于 `geoair-mvt-tools/pom.xml`。保留源提交新增的 JUnit 测试依赖、模块描述和元数据，同时保留 J17 的父坐标、模块坐标、`geoair.version=J17-dev-SNAPSHOT`、`java.version=17`。`geoair-map-tile-forge` 的 POM 自动合并后也保持 J17 坐标。

新增 `GirMapTileType.PBF_TILES` 在 J17 追加到枚举末尾，序列化值仍为 `pbf_tiles`。已有枚举名称、字符串值及顺序不变，`TERRAIN_3D` 保持原来的 ordinal 7；库内部未发现以 ordinal 持久化的路径。

保留 J17 的 Jakarta、GeoTools 34.4、JTS 1.20.0、Spark 4.0.0／Scala 2.13 和 `commons-lang3:3.17.0`。本批新增实现不需要 Servlet 包名迁移；`javax.sql` 是 JDK API，保持原样。除枚举追加位置外，本轮变动的 Java 实现与源提交最终版本一致。

源提交最后的接口清理完整保留：当前索引不创建、补列、读写 `source_version` 或 `archive_source`，存量列、表和值不删除。未恢复 `getArchiveVersion`、`setArchiveVersion` 或双参数就绪查询。DAO 的新增就绪入口是默认方法 `findReadyByFileName(String)`，旧自定义实现无需补充抽象方法。

替换原 ZIP 或调整根目录后，调用方显式执行重建；已完成索引不会通过源版本自动失效。重建覆盖当前索引并清理相关缓存。这里不承诺整个 PostgreSQL 请求链零 DDL：其 DAO 构造仍会初始化，必要时补充旧目录表的 `crc32` 列。没有新增应用启动时自动连接生产数据库或重建索引的钩子。

## 实际验证

使用显式 JDK 21.0.5 启动 Maven 3.8.6，并通过 `maven.compiler.release=17` 编译。`MvtMetadataReader`、`PbfTileReader` 和 `GirMapTileType` 的实际 class 均核对为 major 61。测试 JVM 同样显式使用 JDK 21；本轮没有另外使用 JDK 17 JVM 运行测试。

21 个 reactor 模块构建成功。最终串行运行耗时约 1 分 13 秒，本次生成的 41 份 Surefire XML 报告合计 **295 项通过，0 失败、0 错误、0 跳过**：

| 模块 | 测试数 |
| --- | ---: |
| geoair-tools | 23 |
| geoair-web | 18 |
| geoair-geo-tools | 2 |
| geoair-map-tile-fuser | 37 |
| geoair-real-mvt | 16 |
| geoair-static-mvt-spark | 45 |
| geoair-static-mvt-v4 | 10 |
| geoair-mvt-tools | 33 |
| geoair-map-tile-forge | 111 |

包含原有 151 项 MVT／图片回归，以及本批 144 项解析／归档回归。覆盖真实 PBF 字节解析、字段和内部图层名、有界 gzip／ZIP 展开、索引重建与并发、SQLite 旧缓存、CRC、ZIP64、大偏移夹具、旧瓦片格式与样式包、实时 MVT 和本机 Spark。

`PbfS3HttpIntegrationTest` 两项使用真实 AWS SDK 请求本机 `127.0.0.1` 随机端口的 HTTP 夹具；其他 S3 用例使用内存代理。这不代表外部 S3／MinIO 已验证。

首轮使用四路 reactor 且未限制测试堆大小，forge 测试 JVM 因 Windows 内存提交不足在启动时退出。最终改为单路 reactor，并设置测试 JVM `-Xms64m -Xmx1024m` 后完整重跑通过；未通过更改业务逻辑或跳过失败用例绕过该问题。

以下三个可选测试类未纳入本轮选择器：`ZipArchivePostgreSqlTest`（4 项，会写入并删除隔离 schema）、`PbfRealArchiveAcceptanceTest`（1 项，需显式提供真实原包）、`ZipExternalArchiveTest`（1 项，需额外 3D Tiles 大包）。它们属于未执行内容，不计为本轮零跳过中的通过项。J8 历史记录中的真实原包、真实 PostgreSQL 结果没有当作本轮 J17 验收。

## 复现方式

沿用 [MVT J17 合并记录](../mvt-geometry/J17-MERGE.md) 的显式 Maven 启动方式、Spark 4 的 19 个 JVM 参数，并作如下配置：

```text
-T 1
-pl :geoair-tools,:geoair-web,:geoair-geo-tools,:geoair-map-tile-fuser,:geoair-real-mvt,:geoair-static-mvt-spark,:geoair-static-mvt-v4,:geoair-map-tile-forge -am test
-DskipTests=false -Dmaven.test.skip=false -Dmaven.compiler.release=17
-Djvm=G:/Program Files/Java/jdk-21/bin/java.exe
-DforkMode=once -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false
```

`argLine` 除 Spark 参数外增加 `-Xms64m -Xmx1024m -Djava.awt.headless=true -Dfile.encoding=UTF-8`。`test` 选择器为：

```text
GirImage*Test,TileImage*Test,CachedTileImageProcessorTest,TileComposerTest,TileFusionResultTest,MbtilesInPlaceTranscoderTest,RealMvtGeometryAcceptanceTest,MvtGeometryTransformTest,V3GeometryOutputAcceptanceTest,V3GeometrySparkIntegrationTest,MultiLayerMvtEncoderV3Test,V3GeoJsonInputIntegrationTest,V3LayerInputConfigTest,V3GeoJsonFeatureReaderTest,V3TileArchiveUtilsTest,V3LocalTileStoreTest,V4TileStatsTest,V4IdentitySelectorTest,MvtMetadataReaderTest,MvtMetadataBoundaryTest,MvtReadLimitsTest,MvtTilesServletTest,ArchiveFileProviderTest,ArchiveIndexTest,DeclaredDecompressionLimitTest,PbfS3HttpIntegrationTest,PbfTileReaderTest,S3FileCacheProviderTest,S3RangeBoundsTest,ZipArchiveRebuildTest,ZipDirectoryPipelineTest,ZipDirectoryScanTest,ZipIntegrityTest,ZipLargeOffsetTest,ZipOnDemandFormatsTest,ZipOnDemandTest
```

## 交付边界

本轮完成 GeoAir J17 源码合并、冲突处理和上述本机回归。未执行真实数据库／外部对象存储、真实大包、浏览器地图或云图业务验收；没有改动 JWYT 的导入、服务发布与权限管理。

未执行 Maven install／deploy、gtc2 构件改名、Git 推送或部署。构件安装发布及 JWYT 升级接入仍需后续执行。
