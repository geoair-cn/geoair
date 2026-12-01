# 实时与静态 V3 几何输出交接

J8 首轮核对日期：2026-11-30。本文保留该轮实现、构件及验收的原始记录。2026-12-01 已将这次 MVT 改动合入 `geoair-j17/geoair-framework`，J17 的实际版本、适配与验证结果见 [J17 合并记录](J17-MERGE.md)。下文“尚未合并或验证 J17”的说明仅对应 J8 首轮交付时点。

本文说明库的传参、几何计算和验证边界。JWYT 的服务登记、名称、地址、权限、多服务发布批次、重试和默认样式仍由 JWYT 完成。

## 构件与源码

本次修改的源码构件为 `cn.geoair.devkit:geoair-mvt-tools:J8-dev-SNAPSHOT`、`cn.geoair.devkit:geoair-real-mvt:J8-dev-SNAPSHOT`、`cn.geoair.devkit:geoair-static-mvt-spark:J8-dev-SNAPSHOT`，以及 `cn.geoair.devkit:geoair-geo-tools:J8-dev-SNAPSHOT`。后者仅移除未使用的 JavaFX `BoundingBox` import，解除基线在 JDK 21 下的编译阻塞，没有重构 GIS 算法。`geoair-mvt-tools` 另修正 `AdvMvtTileUtils` 的投影 Envelope 构造参数顺序，已通过 4490→3857 实际执行链验证。

`cn.geoair.devkit:geoair-static-mvt-v4:J8-dev-SNAPSHOT` 仅回归现有的 10 项统计/身份用例，未修改 V4 主代码，也未以迁移到 V4 替代 V3 接入。

J8 改名工具 `geoair-root/geoair-plugin/.../CodeRenameTool.java` 当前将包名改为 `com.gtc2`、构件改为 `gtc2-*`、版本改为 `J8.5.0-SNAPSHOT`。本次未运行改名工具。JWYT 当前的 `com.gtc2.devkit:*:J17.5.0-SNAPSHOT` 需要在用户合并 J17、生成公司版并发布之后才能获得本功能；已有同版本快照不代表包含本次修改。

源码基线为 `3d65bc50`。实现与测试的本地提交为 `0dec80522c9e02daefd642c0f0727cb07daf1187`（`0dec8052`）。构建、安装和发布结果见本文末尾的实际验证记录。

## 参数与旧调用

实时 `TileRequestParams.geometryMode` 使用轻量共享枚举 `MvtGeometryMode`。静态 V3 继续使用每图层的 `MvtLayerSliceParameter.geometryMode` 与旧枚举 `MvtLayerGeometryMode`。新枚举值仅追加，协议使用名称，不使用 ordinal。

两端均支持 `ORIGINAL`、`BOUNDARY`、`LABEL_POINT`。静态旧 `CENTROID` 保留，实时共享枚举也可表达 `CENTROID`。缺省、null 或空值按各参数解析入口归一到 `ORIGINAL`；未知非空值明确失败。旧 Base32 缺少新字段仍能读取。复制与任务传递必须保留模式；调用方自己的执行器或瓦片缓存也必须将模式纳入键。

`ORIGINAL` 保留原有默认几何、内部图层名与属性选择语义。旧 Helper 无需新增抽象方法。新派生模式与原有 `setCustomTransformConsumer` 共存；自定义扩展若重新裁剪、替换几何或改变 ID，应由扩展方额外验证。

兼容范围是公开接口、参数默认值、模式与输出身份规则。旧 `ORIGINAL` 的失败标记和失败/空瓦片区分保留，但异常文本做了脱敏，不能保证错误文案逐字相同。同时修正了投影查询范围中 Envelope 的参数顺序错误；涉及投影的旧请求会使用正确范围，不能要求继续输出旧错误范围的结果或保证该路径逐字节一致。

实时增加可选 `idFieldName` 指定业务标识。固定注记点的几何计算不依赖数值 ID，`idFieldName` 也不是开启 `LABEL_POINT` 的必填项。调用方需要跨请求识别业务要素时，应将稳定标识字段纳入允许输出字段；名称字段不用于身份去重。配置 ID 时，同 ID 同固定点的重复记录可去重，同 ID 出现不同固定点明确失败；没有 ID 时逐记录保留。不同业务 ID 即使名称相同，也保留为不同要素。

实时显式指定 `idFieldName` 时，该字段必须在实际生效的允许字段列表中，或显式启用 `keepFieldAll`。旧 `keepFields` 仍优先于 `keepFieldList`；若实际列表不允许该 ID，构造执行器会明确报配置错误，不会偷偷扩大输出字段范围。

参数复制会独立复制常见的 `JSONObject`、`JSONArray`、Map、List、Set、Date、数组及 Geometry。未知的 Helper 自定义 Object 保留原类型和旧引用语义，扩展方应只读使用；不能把复制方法理解成任意自定义对象的自动深拷贝。

## 算法与计算阶段

共享实现为 `MvtGeometryTransform`，不依赖 Spark。派生结果为新几何，源数据库和调用方传入的共享几何不被修改。

`LABEL_POINT` 使用完整源记录的二维平面坐标计算一次，再进行目标坐标转换、瓦片分配和编码。经纬度源数据直接以经度、纬度数值作平面计算；这不是测地线中点、等面积质心或投影后的重新计算。因此同一源数据在实时与静态中必须配置相同源 SRID，才能比较位置。点的固定位置可以有 MVT 整数量化误差。

- Polygon、MultiPolygon：JTS 面内代表点，要求严格落在有效面的内部；孔洞不作为有效面。一个 MultiPolygon 原始记录默认只产生一个点，不按部件拆成多条注记。
- LineString：沿二维线长的一半取点，折线按累计线长计算。
- MultiLineString：取最长非空子线的长度中点；等长时取输入顺序中最先出现的非空子线。
- Point：复制原坐标。
- MultiPoint：取 x、y 字典序最小的非空点；相同 x 时比较 y。
- GeometryCollection 等其他类型：`LABEL_POINT` 明确报错，不退回原几何。

`BOUNDARY` 在裁剪前对完整面求边界，保留外环和孔洞环。非面类型沿用 JTS 边界语义：开线输出端点，闭合线输出空，多线输出 mod-2 端点，Point/MultiPoint 输出空；GeometryCollection 等不支持类型明确报错。不能把无边界的点悄悄改成原点输出。

静态 `CENTROID` 继续在原有投影后编码阶段调用 `getCentroid()`，可能落在凹面外或孔洞内。它与源阶段 `LABEL_POINT` 是不同计算方式，不能互换。静态 `BOUNDARY` 对无效源几何保留旧修复策略，但仅修复副本；`LABEL_POINT` 对无效源几何严格失败，避免默默改变注记含义。

静态 V3 的 `V3GeometryPreparation.prepare` 在源读取后处理派生模式。内部模式标记用于防止边界被再次求边界，不能作为业务属性写入 PBF。直接使用编码器时，应传入完整几何，并按其入口约定处理源/目标坐标；推荐通过 V3 生成器完整执行。

## 简化、优化与异常

固定注记点不根据瓦片裁剪片段、随层级变化的简化结果、聚类结果或密度临时几何重新计算。`LABEL_POINT` 禁止移动锚点的聚类和密度合并；数量限制和超限处理允许减少保留要素，但保留下来的要素仍使用原固定点。数量减少不等于按名称去重。`BOUNDARY` 不应因超限降级成点。

空源几何或无边界结果不编码为伪造几何。派生计算失败时报告模式及原因，不输出完整 SQL、数据库连接参数或原要素内容。查询失败与无数据瓦片必须通过结果的成功标记区分；失败信息字节不能当作 PBF 解码。

## 瓦片边界与缓冲区

`LABEL_POINT` 使用核心瓦片归属：内部瓦片 x 左闭右开、y 上闭下开，即 `x >= minX && x < maxX && y > minY && y <= maxY`。固定点恰好落在竖边时归右侧，落在横边时归下侧，交点归右下侧。世界最外右边和下边由最后一列/行接收，不向另一侧环绕。此规则应用于投影后的固定点。

固定注记点不会为编码缓冲区额外复制到相邻瓦片；线、面等旧模式沿用既有缓冲机制。世界最外边界及超出有效矩阵范围的坐标仍受现有网格约束，不能依靠缓冲区将越界数据变成合法瓦片。

固定锚点只解决位置稳定问题。浏览器渲染还依赖稳定业务 ID、正确的源图层、symbol 样式及正常碰撞设置。建议 `text-allow-overlap:false`、`text-ignore-placement:false`、`symbol-avoid-edges:false`，并按业务 ID 配置 `promoteId`。不得按文字内容删除其他同名要素。若后续修改为允许缓冲副本，必须重新验证副本位置和实际 symbol 显示。

EPSG:3857 使用现有 WebMercator XYZ 网格；实时 `geoIs=true` 继续沿用已有经纬度矩阵路径（内部网格 SRID 为 4326），不是仅把网格名称改成 4490。静态 4490 也沿用已有经纬度矩阵。两端的坐标、轴序和层级编号需要按实际矩阵验证；标准 Mapbox GL JS 的 WebMercator 地图预览仅能直接验证 3857 输出。

## 属性、业务 ID 与 MVT 类型

模式转换保留允许输出属性和业务 ID。新静态 `LABEL_POINT` 的 MVT 原生 `feature.id` 只接受精确、非负且不超过 JavaScript 安全整数 `9007199254740991` 的数值业务标识。字符串 ID 不转哈希或瓦片临时序号；大整数标识以字符串属性输出，客户端通过 `promoteId` 使用。缺少适合的业务数值 ID 时可不写原生 `feature.id`。实时仅在显式设置可选 `idFieldName` 后采用上述业务身份规则，未设置时保留旧输出。

静态旧 `ORIGINAL/CENTROID/BOUNDARY` 的身份行为全部保留：默认不新增业务 `feature.id`，`generateIds=true` 仍生成瓦片内临时递增 ID，业务 ID 属性类型也沿用旧行为。该临时 ID 只在瓦片内有意义，不能当业务 ID。新 `LABEL_POINT` 使用前述业务 ID 规则，不以临时序号冒充业务身份。

`LABEL_POINT` 输出 MVT Point，面的 `BOUNDARY` 输出 MVT LineString，`ORIGINAL` 保留原类型。统计应以真正编码的 PBF 类型为准；多瓦片传输副本可重复计入写出数量，不能理解为唯一业务要素数。空几何计数、源读取数与最终写出数分别查看。

## 可编译调用示例与 JWYT 最小接入

本目录 `RealMvtGeometryExample.java` 包含实时三种模式的实际调用，`StaticV3GeometryExample.java` 包含静态 V3 三种模式的独立任务调用。示例使用本仓库 `cn.geoair` 包名；公司版构建会将其改为 `com.gtc2`、`Gir` 改为 `Gtc`。示例中的字段名、数据源 ID、查询和目录由 JWYT 传入，不含连接口令。

实时最小改动是在现有 `TileRequestParams` 上设置 `geometryMode`；需要业务身份时设置 `idFieldName` 并保留该字段。表和 SQL 数据源继续使用原入口，SQL 必须返回完整原始几何，不得先裁剪、简化或聚类。检查 `TileRequest.successIs` 后再使用 PBF。外部瓦片缓存可使用 `params.cacheKey(layerName,z,x,y)`，该键以完整请求参数和图层/瓦片坐标的摘要区分模式、字段与数据源；切换模式须刷新旧缓存。

静态最小改动是在现有 V3 每图层配置上设置 `geometryMode`，继续调用 `SparkVectorTileGeneratorV3`。JWYT 多选几种服务时自行创建对应的独立任务/服务配置；库无需知道服务名称、权限和发布批次。不要为接入该能力迁移到 V4。

静态任务完成后，通过 `generator.getLastStats()` 的 `getPointFeaturesWritten()`、`getLineFeaturesWritten()`、`getPolygonFeaturesWritten()` 查看实际最终 PBF 几何数量；`getEmptyGeometryFeatures()` 为源阶段空结果数，`getRejectedGeometryFeatures()` 为旧模式修复后仍被拒绝的几何数。`getGeometryFailures()` 为本任务已观察到的几何失败尝试数下界：Driver 异步接收失败事件，若任务已经明确几何失败但事件计数尚为零，至少记为 1；它不是唯一无效源要素数，也不保证覆盖所有重试。失败任务也保留已收集的统计。旧统计构造入口继续有效，新增统计不改变原 getter 的含义。

实时结果新增 `TileRequest.getGeometryStatistics()`：`sourceFeatures`、`emptyGeometryFeatures`、`failedGeometryFeatures`、`outsideTileFeatures` 分别记录本次请求源阶段的输入、空、失败和不归属当前瓦片数量；`pointFeatures`、`lineFeatures`、`polygonFeatures` 来自真正生成的 PBF。自定义 Helper 产生不可解码产物时，`pbfStatisticsFailed` 标记统计失败，不能将其当作输出几何为零的正常瓦片。

## 实际验证记录

最终已执行的 Maven 本地回归为 71 项通过、零失败/错误/跳过，其中实时 16 项、静态 45 项、V4 10 项；新增 47 项与旧回归 24 项。包含本机 Spark 的旧 GeoJSON 集成用例 1 项和新几何集成用例 3 项；新增失败用例确认无效 `LABEL_POINT` 终止任务、失败统计下界至少为 1，且不会生成伪 PBF。A01–A12 的逐项证据和未验证范围统一维护在本目录 `验收记录.xlsx`，本文不重复维护完整验收表。

两个 Java 调用示例已经使用实际 Maven 测试依赖路径及当前编译产物，由显式 JDK 21 的 `javac -source 8 -target 8` 编译通过；共享几何转换类的字节码版本经 `javap` 检查为 52。这里的 JDK 21 是启动/验证 JVM，源码和字节码目标仍为 Java 8。

本次未执行 `install`、`deploy` 或推送，未生成/安装/发布含本功能的公司版或 J17 构件。实现与测试已在本地提交为 `0dec8052`；交接文档单独提交，不改变该实现提交号。

另对实时模块执行了 runtime 依赖树检查并筛选 `org.apache.spark:*`，Maven 成功结束且没有 Spark 运行依赖。共享几何算法没有为了复用而把 Spark 引入实时模块。

本机使用显式 JDK 21 启动 Maven 3.8.6，编译目标 Java 8。Spark 集成测试在 JDK 21 下需要以下 `--add-opens`；本模块已增加 test scope 的 Netty 及实时模块依赖，用于本地 Spark 和两端 PBF 对比，不改变实时模块的运行依赖。下面的路径来自本机构建环境，跨机器运行时按实际安装位置调整：

```powershell
$projectRoot = 'H:/gitee/geoair-root/geoair-framework'
$java = 'G:/Program Files/Java/jdk-21/bin/java.exe'
$maven = 'G:/softdir/apache-maven-3.8.6'
$settings = 'G:/softdir/apache-maven-3.5.4/conf/settings.xml'
$repo = 'G:/mavenRepository'
$tests = 'RealMvtGeometryAcceptanceTest,MvtGeometryTransformTest,V3GeometryOutputAcceptanceTest,V3GeometrySparkIntegrationTest,MultiLayerMvtEncoderV3Test,V3LayerInputConfigTest,V3GeoJsonFeatureReaderTest,V3LocalTileStoreTest,V3TileArchiveUtilsTest,V3GeoJsonInputIntegrationTest,V4IdentitySelectorTest,V4TileStatsTest'
$testJvm = '--add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED -Dio.netty.tryReflectionSetAccessible=true'
Push-Location -LiteralPath $projectRoot
try {
    & $java "-Dmaven.multiModuleProjectDirectory=$projectRoot" `
        "-Dmaven.home=$maven" "-Dclassworlds.conf=$maven/bin/m2.conf" `
        -classpath "$maven/boot/plexus-classworlds-2.6.0.jar" `
        org.codehaus.classworlds.Launcher -T 4 -s $settings `
        "-Dmaven.repo.local=$repo" `
        -pl ':geoair-real-mvt,:geoair-static-mvt-spark,:geoair-static-mvt-v4' -am test `
        '-DskipTests=false' "-Dtest=$tests" `
        '-Dsurefire.failIfNoSpecifiedTests=false' '-DfailIfNoTests=false' `
        "-DargLine=$testJvm"
} finally {
    Pop-Location
}
```

2026-11-30 在 DBX 的 `onemap_pro_test` 测试连接执行了本目录 `postgis-readonly-check.sql` 的两个只读查询，PostGIS 版本为 3.0.2。未查询或修改 JWYT 数据，没有建表、写入或修复源数据。

凹面、带洞面和 MultiPolygon 样本均为有效几何，PostGIS 面内点均严格包含在有效面内，每条记录一个点且保留 SRID 4490。带洞面的边界为两条环；MultiPolygon 边界为两部分。长度中点样本 `LINESTRING(0 0,2 0,2 8)` 返回 `POINT(2 3)`。这些结果是数据库空间函数和 WKB 导出的验证，不能代替 Java 实时查询和 JTS 算法链路验收。

先求边界再裁剪的长度为 28，先裁剪面再求边界的长度为 34，差出的 6 为切割产生的假边。EPSG:4490 坐标 `(114,30)` 转换为 EPSG:3857 后为 `(12690421.950433187,3503549.843504374)`，证实查询实际进行了坐标转换；Java 网格与轴序仍由自动测试另验。

浏览器验收工具为本目录 `preview.html` 与 `preview-server.mjs`，使用标准 Mapbox GL JS symbol 图层，加载真实 PBF 和本地字体。工具不包含第三方库副本或公网底图。启动方式：

```text
node preview-server.mjs --mapbox-dir <含mapbox-gl.js和css的目录> --glyphs-dir <字体根目录> --tiles-root <真实PBF根目录> --port 18087 --layer features --id-field id --name-field 名称
```

PBF 目录为 `<模式>/<z>/<x>/<y>.pbf`，默认预览 z2–5。在静态模块运行 `V3GeometryOutputAcceptanceTest#browserFixturesWhenRequested` 时增加 JVM 属性 `-Dmvt.fixture.directory=<任务样本目录>`，即可导出本次相同的真实 PBF 样本；不传此属性时测试不额外写出样本。检查四瓦片交点、缩放和平移，核对同一业务 ID 的固定锚点、两个不同 ID 的同名注记及控制台错误。页面将已解码源要素和渲染查询结果保存在 `window.mvtAcceptance`；渲染查询命中数与实际可见文字数量不一定相同，最终结论必须结合实际画面。

本次已在独立的 HeadlessChrome 160.0.8171.0、SwiftShader WebGL 和本地 Mapbox GL JS 1.9.1 上运行 `browser-check.mjs`，没有使用用户登录配置或抢占其前台窗口。该脚本直接控制任务自有 Chromium，仅加载本机预览页；任务临时 profile 在结束时删除。此前默认后台浏览器的动画帧未启动，空画布没有计为通过。

真实静态 V3 PBF 在 z2、z3、z4、z5 每级均查询到两条源点和两条渲染注记。业务 ID `区域-A`、`区域-B` 的名称都是“同名区域”，每个 ID 只有一个锚点，六张地图截图均已实际查看；两条同名文字在正常碰撞设置下同时可见，未出现同一 ID 的分离重复注记。各层级坐标差异在对应 MVT 量化范围内。实际切换到 `ORIGINAL` 时解码为 Polygon，切换到 `BOUNDARY` 时解码为 LineString，未沿瓦片网格出现额外的真实边界线。Mapbox 错误列表为空。

浏览器验收覆盖本次 3857 样本及所用客户端版本，未覆盖 4490 网格的浏览器显示、其他 Mapbox/兼容客户端版本或 JWYT 现场服务。实时数据库取数在自动测试中使用查询代理，不能把本次浏览器结果说成真实 Java JDBC 端到端验收。示例重跑命令：

```text
node browser-check.mjs --chrome <Chromium可执行文件绝对路径> --output <任务证据目录> --url http://127.0.0.1:18087/
```

保留两张不含访问凭据的正式画面证据。红线为客户端瓦片调试网格，蓝线为 PBF 中的真实边界：

![同名不同业务ID各显示一条固定注记](evidence/label-point-z5.png)

![边界模式未沿瓦片网格产生假边](evidence/boundary-z5.png)
