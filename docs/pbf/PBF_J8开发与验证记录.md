# PBF能力沉淀：J8开发与验证记录

日期：2026-12-01

代码分支：`feature/J8-dev`，初版开发基线 `b897270c`，移除索引源标识的修订基线 `d72d4279`，本次接口清理基线 `da20062d`。由三个智能体分工完成解析、存储和索引相关开发及回归，主智能体负责交叉评审、集成测试和原包验收。初版代码已按功能点提交到本地，未推送，未发布Maven构件。

代码提交如下，相关测试与实现一起提交：

- `9b2e163a`：MVT元数据解析与受限解码。
- `b0043b09`：当前ZIP索引重建、关联缓存清理与有界读取。
- `eed2a86b`：原始PBF包接入、存储适配与真实样包对照。

初版使用说明、开发清单和验证结果已提交为 `d72d4279`，源标识移除已提交为 `da20062d`。本次直接删除评审阶段新增的相关接口及调用，并完成接口删除后的完整回归。

## 一、已完成内容

### geoair-mvt-tools

新增 `MvtMetadataReader`、`MvtReadLimits`、protobuf游标和几何命令检查，以及 `MvtTileMetadata`、`MvtLayerMetadata` 两个通用结果模型。

支持普通MVT、gzip、空瓦片及多个内部图层，读取原图层名、版本、extent、字段及已观察类型、几何类型和样本要素数。解析大小和数量有上限，配置在构造时复制；不依赖ZIP、forge或云图实体，现有 `PbfInfo` 用途保持不变。

### geoair-map-tile-forge

新增 `PBF_TILES` 类型、本地/S3 ZIP适配和 `PbfTileReader` 入口，复用已有 `GirLayerConfigContext`。根目录识别不要求 `style.json`，保留原路径、扩展名大小写和前导零，不推断网格、不交换坐标、不翻转Y轴。

同一数据通过 `rebuildIndex` 或 `rebuildCentralDir` 直接重建当前索引，清理相关根目录、条目、缺片判断、索引可用判断及提取正文缓存。SQLite和PG只依据现有 `CACHED` 状态使用当前索引，保留CRC兼容、失败清理和重新执行；不创建、补列、读取或写入 `source_version`、`archive_source`，不维护索引版本或历史。历史缓存已有的列、表和值保持原样，不执行删除迁移。

普通预缓存遇到已完成索引直接跳过。替换ZIP、修改根目录或其他读取配置后，调用方主动重建当前索引。请求只读查询已完成索引，无源标识的旧索引仍可命中；不会为了恢复整份索引而在请求线程调用预缓存状态检查。本次直接删除评审阶段新增的 `getArchiveVersion`、`setArchiveVersion` 与双参数 `findReadyByFileName` 接口及其调用，不保留弃用接口、空实现或兼容桥接；就绪查询仅保留单参数 `findReadyByFileName(fileName)`。源文件元信息只用于提取缓存键及单次操作期间变化检查，不参与持久化索引可用性判断。

新reader使用独立适配器，不替换应用已经注册的全局适配器。PBF限额在ZIP声明检查、缓存正文读取和MVT解析阶段均生效；共享解压器按已知长度停止展开，S3响应最多累计本次请求区间，多出的正文快速报错。

本轮未增加Maven模块，未给 `GirLayerConfigContext` 增加字段，未修改云图或J17源码。

## 二、最终验证结果

以下结果来自直接删除源标识接口及调用后的当前实现。删除了1项仅验证弃用兼容入口的PG测试，其余行为回归保留。

最终执行17个模块的Maven reactor，构建成功，耗时约2分17秒。按实际执行的48份测试报告统计：**288项，287项通过，0失败，0错误，1项跳过**。

| 范围 | 测试数 | 结果 |
|---|---:|---|
| geoair-mvt-tools | 33 | 全部通过 |
| geoair-map-tile-forge | 117 | 116通过，1跳过 |
| geoair-adv-query | 67 | 全部通过 |
| geoair-geo-tools | 24 | 全部通过 |
| geoair-tools | 23 | 全部通过 |
| geoair-web | 24 | 全部通过 |

跳过项为旧 `ZipExternalArchiveTest`：其要求额外提供含超过4GB文件偏移的3D Tiles现场大包，本轮未配置该独立样包。ZIP64和大偏移的构造夹具测试已执行，PBF真实原包测试也已执行，均通过。

机器可读的逐测试类统计见 [J8验证结果.json](J8验证结果.json)。

### J8兼容验证

- 用指定JDK 21启动Maven，编译参数为 `maven.compiler.release=8`。
- 测试通过 `G:/Program Files/Java/jdk1.8.0_472/bin/java.exe` 启动；已通过Windows实际进程路径及Surefire调用栈核对，不依据启动Maven的JDK推断测试运行时。
- 检查新增 `MvtMetadataReader` 和 `PbfTileReader` 的class文件，major version均为52。
- Surefire旧版本的XML会携带Maven启动进程的部分系统属性，测试JVM版本以实际子进程为依据。

### 重点覆盖场景

- 普通MVT、gzip、空瓦片、多图层、protobuf编码互通、UTF-8、长度与varint边界、属性索引、几何命令、资源限制、配置快照及并发解析。
- 本地/S3适配、目录选择、大小写和前导零、非法路径段、备份/附带ZIP过滤、原gzip正文保留、缺片、空瓦片及提取前的大小限制。
- 同源普通预缓存与强制重建的区别、当前索引覆盖、跨reader正负缓存清理、失败重试及在途提取协调。
- 真实隔离PostgreSQL DAO读写、NULL字段绑定、CRC、完成/失败状态、无源标识旧缓存及历史列保留，共4项。
- SQLite无源标识旧索引只读命中，普通预缓存不重建，显式重建覆盖当前行；使用触发器验证已有源标识列、表和值不被读写流程更新。普通缺片不禁用其他已完成索引条目的查询。
- 真实AWS SDK连接回环HTTP端点，执行HEAD及Range读取；正常206与合法短206续读，共2项。它是实际SDK/HTTP验证，不代表连接过真实MinIO或外部S3环境。
- 忽略Range的超长响应有界拒绝、短读续传和IO重试；ZIP声明长度与解压大小限制，包括空正文和极大配置值。
- 旧格式17种本地/S3组合，以及ZIP64、CRC、ArcGIS、MVT样式包和已有按需读取回归。

## 三、真实原包对照

原包：`E:\谷歌下载\mapboxTiles_4292.zip`，3,643,255,390字节，始终只读使用。

接口删除后的完整验收结果：

| 项目 | 实际结果 |
|---|---|
| 选定根 | `mapboxTiles/` |
| 当前SQLite索引条目数 | 3,647,210 |
| 层级 | 0～17，各级数量与留存证据一致 |
| 比较样本 | 49片，覆盖所有层级 |
| 正文比较 | 长度、CRC32、SHA256全部一致，重复读取也一致 |
| 元数据比较 | 图层名、版本、extent、字段类型、几何类型、要素数全部一致 |
| 备份与附带归档 | `17-bak`、`17.zip`未合并或展开 |
| 临时SQLite文件大小 | 596,140,032字节 |
| 本次完整索引与样片对照耗时 | 81.190秒 |

以上耗时是单次本机验证结果，包含索引及对照步骤。原包扫描、抽样和完整数据库索引是不同步骤，不能用其中一个步骤的时间代替整个发布流程。

测试后重新计算原包SHA256，仍为：

```text
c27296e09c6f3e63e7458a057976990424dc67c4dcb21fcb0bb060405b7f81e8
```

原包大小和修改时间保持不变。正式测试资源只保存49片的摘要及元数据，未将原包或要素属性值复制到库仓库。

## 四、测试发现与修复

1. PG单条插入经过的动态SQL路径将NULL识别为缺参。改为复用JDBC批绑定路径，保留 `dataOffset`、CRC等字段的NULL语义，真实PG回归通过。
2. PBF正文的大小限制原本在完整提取后才执行。增加逐次读取限制，提取前检查压缩/展开声明及缓存文件大小，并按声明长度限制实际展开。
3. S3端点可能忽略Range返回整包。改为只收集请求长度，最多额外读取一个探测字节；超长作为协议错误快速退出，合法短响应仍可续读。
4. 候选根正则曾允许从 `L17` 中截取 `17`。补充完整目录段边界及反例，实际数字路径仍原样处理。
5. 创建PBF reader曾会覆盖全局存储适配器。新增独立构造方式，保留旧构造行为，并验证原适配器和helper不被替换。
6. 极大解压限制的加一运算存在溢出可能。将剩余长度与越界探测分开计算，新增限时回归通过。
7. 回环HTTP夹具逐次结束交换却未明确声明关闭连接，造成SDK复用失败。修正测试端点的连接声明后，真实SDK两项通过。
8. 按用户要求移除源标识持久化和匹配判断后，首次完整回归中一项测试把预缓存原有的CRC补列误判为请求改写结构。保留请求阶段结构严格不变的断言，预缓存阶段改为验证不重建且不新增源标识，再执行完整回归。

初版修复后完成过9项定向集成复测和17模块回归；移除源标识及本次直接删除相关接口后分别执行完整17模块回归。上文统计采用本次接口删除后的报告。

## 五、复现方式

在GeoAir仓库根目录执行。JDK、Maven、settings及本地仓库使用本机既有配置；构建串行执行，避免多个任务同时改写共享输出。根POM默认跳过测试，因此下面显式开启。

```powershell
& 'G:/Program Files/Java/jdk-21/bin/java.exe' `
  '-Xmx1536m' '-XX:MaxMetaspaceSize=512m' `
  '-Dmaven.multiModuleProjectDirectory=H:/gitee/geoair-root/geoair-framework' `
  '-Dmaven.home=G:/softdir/apache-maven-3.8.6' `
  '-Dclassworlds.conf=G:/softdir/apache-maven-3.8.6/bin/m2.conf' `
  -classpath 'G:/softdir/apache-maven-3.8.6/boot/plexus-classworlds-2.6.0.jar' `
  org.codehaus.classworlds.Launcher -T 1 `
  -s 'G:/softdir/apache-maven-3.5.4/conf/settings.xml' `
  '-Dmaven.repo.local=G:/mavenRepository' `
  -pl ':geoair-map-tile-forge' -am test `
  '-DskipTests=false' '-Dmaven.test.skip=false' `
  '-Dmaven.compiler.release=8' `
  '-Djvm=G:/Program Files/Java/jdk1.8.0_472/bin/java.exe' `
  '-DforkMode=once' '-DargLine=-Xmx1024m -Dfile.encoding=UTF-8' `
  '-DfailIfNoTests=false'
```

默认跳过需要外部样包和PG连接的可选测试。单独启用时：

- 真实PBF原包：增加 `-Dpbf.real.archive=<本地原始ZIP绝对路径>`。
- 真实PG：通过 `geoair.zip.pg.url/user/password` 系统属性，或 `GEOAIR_ZIP_PG_URL/USER/PASSWORD` 环境变量提供本轮隔离连接。每次测试使用独立schema并在结束后删除，不使用业务库。

本轮测试使用本机PostgreSQL 12的独立临时集群、回环端口10840、专用空库；当前已经停止并删除，不能将上述端口当作长期环境继续使用。

## 六、清理与交付边界

- 本次接口清理使用的PostgreSQL临时集群及10840监听已关闭，临时目录 `.codex/pbf-j8-remove-compat` 已删除。此前的 `.codex/pbf-j8-remove-source` 和 `.codex/pbf-j8-20261201` 已在各自任务结束时清理。
- 从本轮日志识别并检查69个JUnit临时目录，全部已删除；包括完整364万片SQLite索引和提取正文。
- 回环HTTP端点、SDK客户端及线程池均在测试退出时关闭，构建和测试进程已退出。
- 一次性日志及PG初始化文件已清理；保留正式源码、测试、摘要夹具、使用说明和机器可读验证结果。正常Maven `target` 构建输出保留。
- 本轮未改写原始ZIP、未卸载用户软件、未操作其他运行环境或修改云图源码。

GeoAir J8库功能、索引源标识移除及本次接口清理均已完成并通过回归。待开发清单中34项已完成，6项云图gtc2 J17接入及应用验证仍待执行；当前没有发布对应J17构件，也没有改动云图导入、发布、分享或业务回退流程。
