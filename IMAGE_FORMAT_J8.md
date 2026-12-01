# J8 普通图片格式处理

本文保留 2026-11-30 的 J8 首轮说明。2026-12-01 已将该提交补合到 J17；Jakarta 适配与 J17 实测结果见 [J17 图片格式合并验证](IMAGE_FORMAT_J17_VALIDATION.md)。下文未合并 J17 的说明属于首轮历史记录。

本次仅修改 GeoAir J8。公开核心使用 JDK 8 的 ImageIO、AWT、IO 和集合，不需要 Spring、Servlet、Redis、数据库或其他第三方运行组件。JUnit 仅用于测试。

## 模块与入口

| 模块 | 职责 |
|---|---|
| geoair-tools | `cn.geoair.tools.image`：PNG/JPEG 识别、受限编解码、格式选择 |
| geoair-web | `GirImageOutputParameters` 提取普通图片请求参数，`GirImageMime.fromImageFormat` 映射已有 MIME 单例 |
| geoair-geo-tools | `GirImageUtil` 新增严格的 convertImage/decodeImage/encodeImage 入口；旧方法保持原有行为 |
| geoair-map-tile-fuser | PNG/JPEG 路径复用公共核心，保留瓦片接口、限制与其他格式处理 |

`geoair-web`、`geoair-geo-tools`、`geoair-map-tile-fuser` 均直接依赖本库 `geoair-tools`。核心不反向依赖这些模块，不新增生产第三方依赖。

## 普通 Java 调用

```java
import cn.geoair.tools.image.GirImageCodec;
import cn.geoair.tools.image.GirImageEncodeOptions;
import cn.geoair.tools.image.GirImageFormat;
import cn.geoair.tools.image.GirImageResult;
import java.awt.Color;

GirImageEncodeOptions options = new GirImageEncodeOptions();
options.setJpegQuality(0.9f);
options.setJpegBackground(Color.WHITE);
GirImageResult result = GirImageCodec.convert(sourceBytes, GirImageFormat.JPEG, options);
byte[] responseBytes = result.getBytes();
String mime = result.getFormat().getMimeType();
```

PNG 与 JPEG 互转只改变编码，不缩放、不裁切、不叠加水印。JPEG 透明区域按明确的不透明底色合成，质量范围为 0～1（包括两端）。质量和底色非法时抛出参数异常。

目标传 null 时保持真实源格式；目标与源格式相同时保留原数组，`isConverted()` 为 false，不完整解码像素，也不重新进行 JPEG 有损压缩。因此不能用质量选项强制重新压缩同格式图片；需要重编码时明确调用 decode/encode。输入与结果可能共享数组，调用方不要修改共享数据。

## 格式识别与资源上限

- `GirImageFormats.fromName`：名称或 MIME 转换，空值和未知值返回 null；JPG/JPEG 归一为 JPEG。
- `GirImageFormats.parseOutput`：严格解析输出目标，非法值抛出 `IllegalArgumentException`。
- `GirImageFormats.detect`：仅识别 PNG/JPEG 文件签名，不能代替内容校验。
- `GirImageCodec.inspect`：检查容器基本结构、读取宽高，不保证全部像素或 CRC 有效。
- `decode`：先检查字节、宽高和像素上限，再读取完整像素。缺少编码器、无法读取或超限时报告异常。
- 核心默认输入、输出上限各16 MiB，像素上限8 Mi像素；单边宽高默认为整数最大值，仍受总像素限制。调用方可通过 options 调整所有限制。
- 输出流在编码写入过程中限制最大位置。每次操作创建独立 Reader/Writer 并释放，不修改 ImageIO 全局缓存目录、插件或磁盘缓存开关。
- options 在操作开始时复制；调用方应先完成配置，再并发使用，不在请求执行中修改共享配置。

这里没有成品缓存，也不会修改原有成果缓存。

## 格式选择与 Web 适配

```java
import cn.geoair.tools.image.GirImageFormat;
import cn.geoair.web.image.GirImageOutputParameters;
import cn.geoair.web.mime.GirImageMime;

// request 为 javax.servlet.http.HttpServletRequest；业务默认值也可以传 null。
GirImageFormat target = GirImageOutputParameters.resolve(request, defaultFormat);
// 完成转换后按结果映射，不能用尚未确定的 target 伪造实际格式。
GirImageMime actualMime = GirImageMime.fromImageFormat(result.getFormat());
```

适配器仅供普通图片端点主动调用，不注册 Filter，不写 response，也不会接管 JSON、MVT 等接口的 format 语义。参数错误由业务调用方映射为现有 HTTP 400 响应。

选择顺序为：非空显式 format → 已识别的图片路径后缀 → 调用方默认值 → 保持真实源格式。

- 未传、空字符串和空白 format 均视为未指定；不会因此报400。
- PNG、JPG、JPEG 及其 MIME 忽略大小写和首尾空白。
- 所有大小写形式的 format 统一收集；重复参数即使值相同也拒绝。
- 非空不支持值或显式参数与已识别的路径后缀冲突时抛出参数异常。
- Web 入口把原始 `getRequestURI()` 交给核心只解码一次；已由 Servlet 解码的参数值不重复解码。
- 纯 Java 调用可使用 `GirImageFormatResolver.resolve`（原始路径）或 `resolveDecodedPath`（已解码路径）。路径中的加号保留为字面字符。
- 新公共转换目标仅为 PNG、JPEG，不引入 WebP 等编码插件；旧地图接口其他格式仍沿原分支处理。

HTTP Content-Type、长度、ETag 和条件请求仍由调用方根据最终结果处理；本次不新增自动图片响应包装器。

## 旧接口兼容

- `GirImageUtil` 原方法保留签名、异常和返回值，新增严格接口不把失败伪装成空数组。
- `TileImageCodec.canonical(null)` 的旧默认 PNG 行为保留，新核心不继承这一默认。
- `normalize` 继续拒绝未指定底色的透明图片转 JPEG；`encodeForResponse` 继续要求不透明底色和1～100的质量，在内部换算为0～1。
- 瓦片 JPEG 保留 Huffman 优化；普通核心默认不开启，可用 options 显式设置。
- `TileImageFormats.toPng` 对已有 PNG 继续返回副本，普通同格式转换仍可原数组透传。
- 瓦片宽高、像素及字节上限继续由 `TileResourceLimits` 决定，并在完整解码之前检查；原尺寸超限异常类型保留。
- GIF 等既有格式处理、非图片缓存透传、缓存键、存储编码策略和投影逻辑保持原路径。

## J17 合并参考

J17 由用户自行合并，本次未修改、构建或发布 J17。核心源代码使用 Java 8 语法和 API；Web 入口使用 `javax.servlet`，合并时需按 J17 检出的 Servlet 类型适配。另需合并三个内部模块对 `geoair-tools` 的直接依赖及相关测试。

云图当前使用 J17 系列，本次不替换云图依赖、不发布构件。后续接入时根据实际 J17/gtc2 版本替换 `MapImageFormats`、`MapImageCodec` 的重复逻辑；业务默认值、鉴权、水印及成果缓存仍由云图维护。

自动检查结果记录在 `IMAGE_FORMAT_J8_VALIDATION.md`。
