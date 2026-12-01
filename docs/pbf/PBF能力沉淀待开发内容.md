# PBF能力沉淀待开发内容

日期：2026-12-01

状态：GeoAir J8已完成开发，索引源标识和评审阶段的相关接口已移除，并通过完整回归、真实原包及PG验证；云图gtc2 J17接入保留为后续事项。实际结果见 [J8开发与验证记录](PBF_J8开发与验证记录.md)。

## 一、开发目标与已确认范围

将云图本次开发的PBF读取、MVT解析能力沉淀到GeoAir现有模块，让其他项目可以复用，云图随后改为调用库中的实现。

确定使用两个现有模块：

- `geoair-mvt-tools`：解析MVT/PBF字节，返回图层、字段和几何类型等信息。
- `geoair-map-tile-forge`：读取ZIP、建立和查询索引、按路径取得PBF字节，并调用MVT解析能力。

统一复用 `GirLayerConfigContext`。保留其现有的数据标识、文件位置、存储类型、瓦片类型、目录前缀、格式及层级字段，不为本次解析能力增加索引版本、坐标系、Y轴方向或路径顺序字段。

同一个ZIP维护一份当前索引，重建直接覆盖这份索引，并清理相关缓存。库中不新增索引历史、版本切换、版本回退或发布快照机制。

当前索引只按完成状态判断，不创建或依赖 `source_version` 列、`archive_source` 表；历史存量保留但忽略。替换ZIP或调整根目录后由调用方主动重建。

不新增 `geoair-archive-core`、`geoair-vector-tile-core` 或其他Maven模块。

## 二、模块职责与调用流程

```text
调用方提供 GirLayerConfigContext 和资源路径/瓦片坐标
    ↓
geoair-map-tile-forge
    识别数据根目录 → 建立/查询ZIP索引 → 按偏移读取并解压条目
    ↓
PBF字节
    ↓
geoair-mvt-tools
    识别gzip → 解析MVT → 返回图层、字段、几何类型等元数据
```

依赖方向为 `geoair-map-tile-forge → geoair-mvt-tools`。MVT解析器接收字节和解析限制，不依赖forge中的上下文、ZIP模型、存储客户端或云图实体。

### 现有路径顺序的处理位置

当前已核对的GeoAir源码及云图所用gtc2 J17.5.0源码包中，`zxyType` 由服务URL参数传入，`XYZServlet` 负责处理顺序；`objectKey` 用于定位ZIP或目录。暂未发现路径顺序从 `objectKey` 读取的实现。

本次复用现有请求入口的顺序处理方式。解析器按调用方传入的路径读取条目，不维护坐标系、不翻转Y轴，也不另外保存路径顺序。直接调用底层读取接口的调用方负责提供对应的实际条目路径或坐标顺序。

## 三、待开发内容

### 3.1 geoair-mvt-tools：补充已有MVT的解析能力

- [x] 迁入本次 `PbfMvtReader` 的解析实现，整理为符合库命名习惯的入口，建议名称为 `MvtMetadataReader`。
- [x] 支持未压缩MVT和gzip正文，提供受大小限制的gzip解码；返回原始正文是否gzip及解码后字节数。
- [x] 解析内部图层原名、MVT版本、extent、字段及已观察类型、几何类型、样本要素数量和空瓦片状态。
- [x] 明确元数据来自已读取的样片，不将样片字段列表当作整个瓦片集的完整字段列表。
- [x] 迁入protobuf消息边界、varint、属性字典索引及几何命令检查。
- [x] 将解析结果整理为通用模型，建议使用 `MvtTileMetadata`、`MvtLayerMetadata`；保留现有 `PbfInfo` 的生成结果用途。
- [x] 从当前混合的 `PbfLimits` 中提取MVT解析限制，包括正文大小、图层数、字段数、属性值数及要素数上限。ZIP限制留在forge侧，优先复用已有配置。
- [x] 解除解析代码对 `PbfZipBinary` 的引用：UTF-8解码和无符号整数上限由MVT解析内部处理，避免tools依赖forge。
- [x] 按现有目录组织解析实现、结果模型和测试，不再在forge中保存一份重复的MVT解析器。

本次提供元数据解析与格式检查，不扩展为完整GeoJSON/JTS要素解码、属性查询、重新切片或坐标转换能力。

### 3.2 geoair-map-tile-forge：接入原始PBF瓦片包

- [x] 在 `GirMapTileType` 中增加 `PBF_TILES("pbf_tiles")`，与现有要求 `style.json` 的 `MVT_TILES` 分开处理。
- [x] 复用 `GirLayerConfigContext`，由 `mapTileType` 标识PBF，`tilePathPrefix` 指定根目录，`format` 使用 `pbf` 或实际支持的 `mvt` 扩展名。
- [x] 为PBF补充根目录检查：识别数字层级目录及PBF/MVT条目，不要求、不生成 `style.json`；多根目录沿用指定目录前缀的处理方式。
- [x] 补充本地ZIP和S3 ZIP的PBF存储适配，并接入 `TileStorageSupportAdapter`。
- [x] 扫描时识别选定根下的有效瓦片路径，保留条目原路径；备份目录及附带ZIP不自动展开或合并。
- [x] 取得PBF字节后复用tools中的解析器，提供样片元数据识别能力。
- [x] 保持现有MVT样式包、XYZ、Compact及其他格式的接口和读取行为兼容。

首批接入范围为本地ZIP和S3 ZIP。已解压目录等其他存储形式沿用现有能力，本次不单独扩展新功能。

### 3.3 复用ZIP读取与索引，收敛重复代码

- [x] 对照现有 `ICompressionHandler`、`AbstractZipCompressionHandler` 和本次PBF ZIP实现，逐项核对ZIP64、大偏移、条目读取及校验能力。
- [x] 统一使用现有ZIP条目模型和扫描接口；确实缺少的通用能力补到现有实现中，不整套复制另一份ZIP解析器。
- [x] 索引保留读取所需的原路径、偏移、压缩/展开长度、压缩方式、CRC，以及现有条目模型所需信息。
- [x] 复用 `GirLayerConfigContextHelper`、`ZipDirectoryGetter`、`LayerPerFileDao` 和现有批量写入、进度回调能力；适配时检查实际字段和方法，不强制新增中间层。
- [x] 为同一个ZIP提供直接重建当前索引的调用方式；重建应实际覆盖原索引，不能因为已有索引而直接跳过。
- [x] 重建后清理该数据的相关目录、条目和正文缓存，后续读取使用重建后的索引。
- [x] 沿用现有索引完成/失败标记，失败可重新执行；不引入索引版本和历史管理。
- [x] 移除索引源标识的持久化和有效性判断，直接删除相关读写接口及双参数查询。无源标识的已完成旧索引仍可直接命中；历史缓存已有列、表和值原样保留但忽略。
- [x] 保留路径、长度、CRC和解压大小等基础读取检查，以及既有格式的解压能力。

来源读取沿用已有存储适配，不因本次迁移增加业务文件快照、ETag/对象版本固定机制或存储连接管理体系。既有机制是否需要调整，以相关代码兼容要求为准。

### 3.4 云图调用库实现

- [ ] 将GeoAir新增能力接入云图实际使用的gtc2构件系列，先核对包名、坐标和版本生成方式，保持云图现有J17依赖体系一致。
- [ ] 在云图中使用对应的 `GtcLayerConfigContext` 构造运行时配置，替换本地重复的ZIP读取和MVT解析调用。
- [ ] 根据库接口适配现有索引访问；已有可用索引通过适配复用，避免为同一数据额外维护第二套索引。
- [ ] 清点 `jwyt-pbf-core` 及业务模块中已经迁出的类，完成接入和验证后删除重复实现与不再需要的依赖。
- [ ] 保持现有导入、发布和预览接口能够继续调用；本次库迁移不顺带重构云图已提交的业务记录、授权及数据库结构。

云图的文件权限、业务任务、发布与分享仍由云图维护。库提供解析、索引及读取能力，不接收用户权限、服务发布状态或业务历史记录。

## 四、代码迁移对照

以下是职责归属，最终类名按库现有习惯确定。

| 本次云图实现 | 迁入位置与处理方式 |
|---|---|
| `PbfMvtReader` | tools中的MVT元数据解析器 |
| `PbfProtoCursor`、`PbfGeometryValidator` | tools中的解析内部实现，解除ZIP引用 |
| `PbfMvtMetadata`、`PbfMvtLayer` | tools中的通用解析结果模型 |
| `PbfLimits` | 拆出MVT解析限制；ZIP限制与forge现有配置对齐 |
| `PbfZipScanner`、`PbfZipReader`、`PbfZipBinary` 等 | 与forge现有ZIP实现逐项合并，删除重复部分 |
| `PbfRangeSource`、本地/远程适配及块缓存 | 与forge现有读取接口和存储适配对齐，按实际缺项补充 |
| `PbfTilePaths` | 仅迁入forge需要的路径识别；网格校验、Y轴转换不作为本次解析器的职责 |
| 云图识别、导入、发布及权限实现 | 留在云图，通过适配调用库能力 |

## 五、验证与完成判断

以下勾选项已在当前GeoAir J8实现上执行并通过，包含源标识及相关接口删除后的回归；云图J17接入项仍待执行。

- [x] tools独立解析普通MVT、gzip、空瓦片及多内部图层，结果符合预期。
- [x] 非法protobuf、字典越界、几何参数截断和超过大小限制时，返回具体错误。
- [x] forge支持普通ZIP、ZIP64大偏移、STORED/DEFLATE、CRC校验及现有短读取处理。
- [x] 本地ZIP与S3 ZIP能经新增PBF适配读取正确正文；PBF包缺少 `style.json` 不影响读取。
- [x] 同一ZIP实际重建索引后，条目可查且相关缓存已刷新，无需提供或管理索引版本。
- [x] 通过调用方路径分别读取z/x/y与z/y/x形式，确认解析器没有自行交换坐标或翻转Y轴。
- [x] 受影响的旧ZIP格式及MVT样式包、XYZ等回归通过。
- [ ] 云图接入对应gtc2构件后，编译及相关导入、索引、读取测试通过，重复实现已经清理。
- [x] 使用原始 `mapboxTiles_4292.zip` 做只读对照；复用已保存的49片CRC/SHA256样本，检查库读取正文与原包一致。
- [x] 样包选定根为 `mapboxTiles/`，有效瓦片数量对照3,647,210片、0～17级；按既定范围忽略 `17.zip` 和 `17-bak`。

迁移过程中需要的临时样本、脚本和服务在验证结束后清理，保留正式代码、正式测试与验证记录。原始ZIP只读保留，不加入库仓库或作为默认测试必须下载的数据。

## 六、建议开发顺序与交付物

1. 迁移tools中的MVT解析和正式测试，解除ZIP依赖。
2. 在forge中统一ZIP读取与当前索引重建，新增PBF类型和存储适配。
3. 接入云图所用gtc2构件，替换调用并删除重复实现。
4. 执行对应构建、回归和原包对照，记录实际结果并清理临时资源。

交付物包括两个现有模块的代码与测试、云图接入改动、库使用示例、索引重建说明及迁移验证记录。示例说明如何提供上下文、如何建立/重建索引、如何读取PBF及获取MVT元数据。

GeoAir本次核对主线为 `feature/J8-dev`，迁移代码保持Java 8兼容。云图当前使用 `gtc2 J17.5.0-SNAPSHOT`；对应构件生成和接入路线需在实际开发时核实，本地已有J8派生目录不能作为J17接入完成的证明。

## 七、源码参考

- 云图本次开发基线：提交 `2c59a09c`，核心目录 `jwyt-ext/jwyt-pbf-core`。
- [现有图层配置模型](../../geoair-modules/geoair-geo/geoair-map-tile-forge/src/main/java/cn/geoair/map/tile/forge/core/model/GirLayerConfigContext.java)
- [现有ZIP读取接口](../../geoair-modules/geoair-geo/geoair-map-tile-forge/src/main/java/cn/geoair/map/tile/forge/core/zip/ICompressionHandler.java)
- [现有索引构建流程](../../geoair-modules/geoair-geo/geoair-map-tile-forge/src/main/java/cn/geoair/map/tile/forge/core/zip/cache/ZipArchiveIndexBuilder.java)
- [路径顺序参数的URL构建](../../geoair-modules/geoair-geo/geoair-map-tile-forge/src/main/java/cn/geoair/map/tile/forge/core/utils/TileUrlBuilder.java)
- [现有XYZ请求处理](../../geoair-modules/geoair-geo/geoair-map-tile-forge/src/main/java/cn/geoair/map/tile/forge/core/servlet/XYZServlet.java)
- [MVT工具模块POM](../../geoair-modules/geoair-geo/geoair-mvt/geoair-mvt-tools/pom.xml)

本清单仅对应当前确认的解析与读取范围，取代讨论过程中增加独立模块、索引版本及额外网格配置的方案；不改变既有云图开发和联调记录中的实际结果。
