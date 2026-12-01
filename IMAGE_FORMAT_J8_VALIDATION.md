# J8 图片格式处理验证记录

日期：2026-11-30
结果：本轮 J8 开发及定向自动检查完成；用户已授权仅作本地提交，不推送、发布或部署

本文为 J8 首轮验证的历史记录。2026-12-01 已完成 J17 后续合并与独立回归，结果见 [J17 图片格式合并验证](IMAGE_FORMAT_J17_VALIDATION.md)，不要把本页的 JDK 8、major 52 或“J17 未修改”用于描述当前 J17 分支。

## 实施范围

唯一修改检出为 `H:/gitee/geoair-root/geoair-framework`，分支 `feature/J8-dev`。实施基线提交为 `529d550a9909b162d46f2343ea4766398e0aa8e7`，本次提交仅包含图片格式处理源码、测试和说明文档。

生产源码和 POM 变更仅位于 `geoair-tools`、`geoair-web`、`geoair-geo-tools`、`geoair-map-tile-fuser`。新增核心7个生产类型、3个模块适配测试及核心测试，另外交付使用说明和本记录。

开始实施时记录 J8/J17 的 HEAD、工作树状态及已有脏文件哈希；最后核对通过。J17 检出 `H:/gitee/geoair-j17/geoair-framework` 未修改或构建，HEAD 保持 `46ebae96e76cfca1d2fc4d64dc92590494a2e5b4`，工作树状态与开始时一致。未修改 MVT、坐标转换、云图业务代码或其他模块源文件。

## JDK 与构建

- 最终构建和测试：真实 Oracle JDK `1.8.0_472`，Maven `3.8.6`，离线使用本机既有依赖。
- 相关15个聚合及依赖模块成功执行 Maven `test`，耗时约52秒，未执行 install/deploy。
- 显式设置 `-DskipTests=false`，根 POM 默认跳过测试的约定未更改。
- 新核心7个 class 文件版本全部为 major 52；真实 JDK 8 编译运行验证其 API 可用性。
- `git diff --check` 通过。

复现时在 J8 工程根目录、真实 JDK 8 环境执行，settings 和本地仓库由本机环境提供：

```text
mvn -o -pl geoair-standard/geoair-tools,geoair-standard/geoair-web,geoair-modules/geoair-geo/geoair-geo-tools,geoair-modules/geoair-geo/geoair-map-tile-fuser -am test -DskipTests=false -Dtest=GirImage*Test,TileImage*Test,CachedTileImageProcessorTest,TileComposerTest,TileFusionResultTest,MbtilesInPlaceTranscoderTest -Dsurefire.failIfNoSpecifiedTests=false
```

## 定向测试结果

| 模块 | 测试数 | 失败 / 错误 / 跳过 |
|---|---:|---|
| geoair-tools | 23 | 0 / 0 / 0 |
| geoair-web | 18 | 0 / 0 / 0 |
| geoair-geo-tools | 2 | 0 / 0 / 0 |
| geoair-map-tile-fuser | 37 | 0 / 0 / 0 |
| 合计 | 80 | 0 / 0 / 0 |

核心覆盖名称/MIME归一、真实字节、同格式原数组透传、双向转换、灰度/索引色/透明图片、底色、JPEG质量、输入输出字节与宽高像素限制、损坏或未知内容、参数空值/重复/非法/冲突/默认回退、原始路径与已解码路径差异。

Web 测试使用真实 `javax.servlet` API 和 JDK 动态代理请求，覆盖大小写参数、重复项、一次解码、原始URI、加号和现有 MIME 单例。没有新增 Mock 框架或生产依赖，也没有声称启动了真实 Servlet 容器。

地图接入测试覆盖旧默认、GIF 分支、PNG 副本、透明 JPEG 默认拒绝、显式底色、瓦片资源限制，以及已有图片写入、缓存图片处理、瓦片合成和临时 MBTiles 转换回归。测试使用本地样本/临时文件，不访问线上服务。

## 并发与无第三方运行检查

- 核心并发用例以8个工作线程执行64个双向转换任务，检查每项结果、尺寸及调用方数据隔离，测试通过。
- 使用仅包含 JDK 8 和 `geoair-tools/target/classes` 的类路径，独立 javac/java 运行普通 main，完成透明 PNG→JPEG→PNG、实际 MIME、尺寸、同格式原数组透传和空 format 默认处理，运行通过。类路径不含 JUnit、Spring、Servlet、Redis 或其他第三方 JAR。
- `geoair-tools` POM 无生产依赖，仅增加既有 JUnit 4.13.2 的 test 依赖；其余 POM 只新增内部 `geoair-tools` 依赖。
- 对7个核心 class 执行 JDK 8 jdeps，依赖仅为本次核心类和 JDK 类型，未发现第三方类型或缺失依赖。
- 以上并发检查验证正确性和线程间隔离，不代表生产吞吐量、P95/P99或容量基准；本轮不作未经测量的性能提升承诺。

## 验收边界与后续合并

- `detect` 只识别签名；`inspect` 检查容器基本结构和头部，不保证全部像素或 CRC 有效。完整像素读取使用受限 decode。
- 保留旧接口已有其他图片格式能力；新公共核心只开放 PNG/JPEG，不新增编码插件。
- 不包含 Redis、数据库保护、水印、鉴权、成品缓存、前端或自动响应过滤器。
- J17 合并、构件发布、云图依赖替换及真实 HTTP/浏览器联调由后续任务处理，本轮不宣称完成这些验收。
- 提交与合并参考见 `IMAGE_FORMAT_J8.md`。根据用户随后指令仅作本地提交，不推送。
