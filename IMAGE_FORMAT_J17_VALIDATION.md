# J17 图片格式合并验证

日期：2026-12-01。目标为 `geoair-j17/geoair-framework` 的 `feature/J17-dev`。

## 合并范围

在 MVT 合并提交 `ff5ac1b4` 之后，继续合入远端 `feature/J8-dev` 的剩余提交 `b897270cc4f689b35d38f162e682d0bb402ef7a2`，即普通图片格式识别、编解码及 Web 参数解析能力。合并前重新 fetch 确认，dev8 相对 J17 仅剩这一提交。本次采用 Git 合并，保留源提交历史。

图片能力涉及 `geoair-tools`、`geoair-web`、`geoair-geo-tools`、`geoair-map-tile-fuser`。三个调用方对公共 `geoair-tools` 的内部依赖已一并合入，未引入反向依赖或循环。

## J17 适配

保留上述模块的 `J17-dev-SNAPSHOT` 坐标和 Java 17 编译目标。`geoair-tools` 的 POM 冲突按 J17 原配置解决，只补入新的 JUnit 测试依赖；其它模块保留 J17 的既有依赖与版本。

将新增 `GirImageOutputParameters` 及对应请求代理测试的 `HttpServletRequest` 改为 `jakarta.servlet`。核心的 `javax.imageio` 属于 JDK `java.desktop`，保持原样，未进行无差别包名替换。

公共核心仍使用 JDK 的图片、AWT 和 IO 接口，没有增加第三方生产依赖。保留源提交的 PNG/JPEG 转换、同格式数组透传、资源上限、透明 JPEG 保护、显式底色和质量参数规则。瓦片 JPEG 的 Huffman 优化、PNG 副本、GIF 原分支与缓存接口继续保留。

兼容边界沿用源提交：新核心检查 PNG/JPEG 容器基本结构，因此会拒绝部分旧逻辑仅凭头部可接受的损坏、截断或异常尾部数据；不能将有效图片回归通过理解为所有异常输入的旧行为均不变。`inspect` 仍不保证全部像素或 CRC 有效。

## 实际验证

使用显式 JDK 21.0.5 启动 Maven 3.8.6，目标字节码为 Java 17。新增图片核心的 7 个 class 均经 `javap` 核对为 major 61。

图片相关 80 项通过：`geoair-tools` 23 项、`geoair-web` 18 项、`geoair-geo-tools` 2 项、`geoair-map-tile-fuser` 37 项。覆盖 PNG/JPEG 真实编解码、透明度与底色、质量、字节和像素限制、损坏内容、请求格式选择、Jakarta 请求代理、并发隔离，以及图片写入、缓存处理、瓦片合成和临时 MBTiles 转换。

同时重新执行完整 MVT 回归：实时 16 项、静态 V3 45 项、V4 10 项。联合执行合计 151 项，失败、错误、跳过均为零，Maven 正常结束。MVT 的 Java 17、GeoTools 34.4、JTS 1.20.0、Spark 4.0.0 和已修正的 `commons-lang3:3.17.0` 配置均保留。

复用 [MVT J17 合并记录](docs/mvt-geometry/J17-MERGE.md) 的显式 Maven 启动方式与 Spark 4 JVM 参数，另外增加 `-Djava.awt.headless=true`。本次选择的模块为：

```text
-pl :geoair-tools,:geoair-web,:geoair-geo-tools,:geoair-map-tile-fuser,:geoair-real-mvt,:geoair-static-mvt-spark,:geoair-static-mvt-v4 -am
```

图片测试选择器为：

```text
GirImage*Test,TileImage*Test,CachedTileImageProcessorTest,TileComposerTest,TileFusionResultTest,MbtilesInPlaceTranscoderTest
```

与原 MVT 测试选择器合并后，以 `test -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false` 执行。根 POM 默认跳过测试的约定未更改。

本轮仅验证本机源码、JUnit、真实图片/PBF 和本机 Spark，不代表真实 HTTP 容器、云图业务替换或线上验收。未执行构件安装、公司版改名、发布、推送或部署。
