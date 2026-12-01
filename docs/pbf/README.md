# 原始PBF瓦片包读取

J17 已合入本目录对应的 J8 实现。J17 适配、合并范围及本轮实际验证见 [J17 合并记录](J17-MERGE.md)；本目录的 J8 验证记录保留为历史结果，不代表 J17 已完成同等外部环境验收。

本能力在GeoAir现有J8模块中提供：`geoair-map-tile-forge`负责ZIP索引与读取，`geoair-mvt-tools`负责MVT元数据解析。原始瓦片包无需 `style.json`，平台不为原包补写样式。

## 直接解析MVT字节

```java
import cn.geoair.map.dynamic.mvt.tools.decode.MvtMetadataReader;
import cn.geoair.map.dynamic.mvt.tools.decode.MvtReadLimits;
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;

MvtReadLimits limits = new MvtReadLimits();
limits.setMaxMvtBytes(32 * 1024 * 1024);
MvtMetadataReader reader = new MvtMetadataReader(limits);
MvtTileMetadata metadata = reader.read(pbfBytes);
```

支持普通MVT和gzip，返回内部图层原名、版本、extent、字段及已观察类型、几何类型、样本要素数量和空瓦片状态。结果只代表已读取的瓦片，不代表整个瓦片集的完整字段列表。现有 `PbfInfo` 继续用于生成结果。

解析器只接收字节与解析限制，不接收ZIP位置、坐标系、Y轴方案或业务发布状态。构造时复制限制，调用方随后修改原配置不会改变该解析器。

## 从ZIP读取PBF

调用方提供现有 `GirLayerConfigContextHelper`，继续决定索引存放位置和批量写入大小。可沿用现有SQLite或PostgreSQL实现。

```java
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.pbf.PbfTileReader;

GirLayerConfigContext context = new GirLayerConfigContext()
        .setDataId("city_pbf")
        .setMapTileType(GirMapTileType.PBF_TILES)
        .setStorageType(GirStorageType.LOCAL_ZIP)
        .setObjectKey(zipPath)
        .setTilePathPrefix("mapboxTiles/")
        .setFormat("pbf");

// contextHelper由调用方按现有接口实现，reader不会替换应用已注册的全局适配器。
PbfTileReader reader = new PbfTileReader(contextHelper);
reader.rebuildIndex(context);
TileRequest tile = reader.readTile(context, "8/187/90.pbf");
MvtTileMetadata metadata = reader.readMetadata(context, "8/187/90.pbf");
```

`readTile`保留原PBF字节及内层gzip；缺片返回 `exists=false`。`readMetadata`对缺片返回 `null`。零字节瓦片与gzip空瓦片返回空元数据，仍是存在的资源。

S3 ZIP使用 `GirStorageType.S3_ZIP`，`objectKey`传现有S3适配约定的对象键，客户端和桶沿用现有配置。MinIO可通过现有S3兼容适配访问。解析入口支持本地ZIP与S3 ZIP，其他存储类型会给出明确错误。

## 路径、大小和索引

- 相对路径必须是三段数字目录及 `.pbf` 或 `.mvt` 扩展名，数字、大小写和前导零按原路径保留。
- 文件路径顺序由调用方处理。现有XYZ服务入口通过URL的 `zxyType` 参数处理顺序；底层解析器不交换坐标、不翻转Y轴，也不判断坐标系。
- `tilePathPrefix`用于选择根目录。未指定时可识别候选根，多根冲突需要指定前缀。附带ZIP及备份路径不自动合并。
- `PBF_TILES`表示已有原始PBF包；`MVT_TILES`继续表示原有样式包，保留 `style.json` 的处理方式。
- `PbfTileReader`默认单片上限为32MiB，也可通过带 `MvtReadLimits` 的构造方法调整。压缩声明、展开声明及已提取缓存正文均在实际读取前检查；ZIP实际展开同时受声明长度限制。
- `rebuildIndex(context)`覆盖同一数据的当前索引，清理相关根目录、条目及正文缓存，不维护索引历史或对外索引版本。
- 当前索引仅依据现有完成状态使用，不创建或依赖 `source_version` 列、`archive_source` 表。替换ZIP、调整根目录等配置后，调用方主动执行重建；普通预缓存遇到已完成索引会跳过。
- 历史缓存中已有的源标识列、表和值保留但不读写。评审阶段新增的源标识读写接口和双参数查询已直接删除，就绪查询使用 `findReadyByFileName(fileName)`。
- 自定义DAO可实现新的单参数就绪查询；未实现时沿用默认空结果，由读取器从ZIP读取，现有实现无需增加抽象方法。
- 原有存储适配也可通过 `TileStorageSupportAdapter` 获取PBF支持，或者调用 `ZipDirectoryGetter.rebuildCentralDir(context)`；已有非强制预缓存行为保持兼容。

ZIP层继续检查路径、长度、CRC和压缩格式；S3读取对请求区间进行有界收集，合法短响应按现有逻辑续读，超长响应快速失败。

## 测试与迁移范围

正式测试覆盖MVT解析、本地/S3适配、索引重建、SQLite及可选PostgreSQL、真实AWS SDK回环HTTP、ZIP64和旧格式回归。真实大包测试通过 `pbf.real.archive` 显式传入本地原包，默认不下载、不附带大包；测试资源仅保留49片的摘要和元数据对照。

原包由调用方保管并只读使用，所有派生索引与提取文件写入测试临时目录。原包与测试服务均不作为库的运行依赖。

本轮交付范围为GeoAir J8。云图所用gtc2 J17构件接入、业务接口与页面的完整应用验收作为后续工作单独维护。开发状态见 [待开发清单](PBF能力沉淀待开发内容.md)，实际结果见 [J8开发与验证记录](PBF_J8开发与验证记录.md)。
