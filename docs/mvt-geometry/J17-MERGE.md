# J17 几何输出合并记录

核对日期：2026-12-01。目标仓库为 `geoair-j17/geoair-framework`，分支为 `feature/J17-dev`，合并前提交为 `46ebae96`。

本轮合入 J8 的 `0dec8052`（统一几何输出实现及测试）和 `529d550a`（交接说明及验收材料），以 `529d550a` 为合并边界。后续独立图片编解码提交 `b897270c` 不属于本轮 MVT 合并范围。采用 Git 合并保留原提交历史。

同日补充：已按完整 dev8 范围继续补合 `b897270c` 图片能力，补合后又联合执行图片 80 项与本页 MVT 71 项，共 151 项通过。后续记录见 [J17 图片格式合并验证](../../IMAGE_FORMAT_J17_VALIDATION.md)；前述边界仅描述首次 MVT 合并。

## J17 适配

保留 `cn.geoair.devkit:*:J17-dev-SNAPSHOT` 坐标及 Java 17 编译目标。GeoTools 34.4、JTS 1.20.0、Spark 4.0.0 和 Scala 2.13 沿用 J17 现有配置，未替换成 J8 运行栈。

两处 POM 冲突按依赖语义解决：实时模块补充 JUnit 测试依赖；静态模块补充 `netty-all` 和实时模块的测试依赖。保留原 J17 的 `_2.13` Spark 依赖、对应 Scala 排除项、`javax.servlet-api` 排除项及 `jakarta.servlet-api` 依赖。新增 Java 代码不回退现有的 `jakarta.servlet` 和 `org.geotools.api` 迁移。

首轮运行发现 J17 原有 `commons-lang3:3.12.0` 与 Spark 4 不兼容：Spark 启动访问 `JavaVersion.JAVA_21` 时出现 `NoSuchFieldError`。已将 J17 根 POM 的 `commons.lang3.version` 调整到 Spark 4.0.0 自身父 POM 声明的配套版本 3.17.0，随后重新运行全部验证。该修正作用于 J17 的统一依赖管理，J8 未修改。

几何算法、旧 `CENTROID`、默认 `ORIGINAL`、旧 `BOUNDARY` 的身份规则和 Helper 扩展方式均保留此次 J8 实现；无需为接入本功能迁移到 V4。

## 实际验证

使用显式 JDK 21.0.5 启动 Maven 3.8.6，目标字节码为 Java 17。共享转换类经 `javap` 核对，major version 为 61。

两份调用示例也已使用 J17 当前编译产物和实际 Maven 测试依赖，由 `javac --release 17` 编译通过。Windows 命令行长度不足时使用 `javac @参数文件` 传递依赖路径。

J17 当前源码下共 71 项测试通过，失败、错误、跳过均为零：实时模块 16 项，静态模块 45 项，V4 既有统计及身份回归 10 项。包括真实 PBF 编解码、旧模式及大整数身份兼容、JSON/Base32/copy、并发隔离、模式缓存身份、复杂面和孔洞、跨瓦片固定锚点、真实边界、3857/4490 实际坐标、实时与静态一致性，以及本机 Spark 4 读取、派生、瓦片分配、聚合和写出的完整流程。

本机 Spark 验证还包含无效 `LABEL_POINT` 源几何：任务明确失败，失败统计下界至少为 1，且不写出伪 PBF。其预期异常日志不代表测试失败。

测试 JVM 使用 Spark 4.0.0 `JavaModuleOptions` 自带的 19 项启动参数，包含模块开放、向量模块及 Netty 反射选项。复用 [原交接说明](README.md) 中的测试类列表及显式 Maven 启动方式，将工作目录与 `maven.multiModuleProjectDirectory` 改为 J17 仓库，并用以下方式取得本机已解析版本的测试参数：

```powershell
$sparkLauncher = 'G:/mavenRepository/org/apache/spark/spark-launcher_2.13/4.0.0/spark-launcher_2.13-4.0.0.jar'
$sparkFlags = @(& 'G:/Program Files/Java/jdk-21/bin/javap.exe' `
    -classpath $sparkLauncher -c -p org.apache.spark.launcher.JavaModuleOptions |
    ForEach-Object {
        if ($_ -match '// String ([-].+)$') { $Matches[1] }
    })
$testJvm = $sparkFlags -join ' '
# 传给 Maven 的参数为 "-DargLine=$testJvm"。
```

本轮未重新进行真实数据库、浏览器或 JWYT 现场验收；原 Excel、数据库只读结果和地图截图仍是 2026-11-30 的 J8 首轮证据，不能当作新的 J17 外部集成验收。本轮未执行公司版改名、`install`、`deploy`、推送或线上部署。
