# GeoAir J8 与 J17 模块精简和发布计划

每条发布线的 Maven Central 上传包控制在 **500 个文件以下**。按当前构件清单和本方案估算，完成后 J8 为 **464 个**，J17 为 **448 个**，两条线同月各全量发布一次合计约 **912 个**。发布验收以实际 ZIP 和 Sonatype Usage Center 为准。各构件继续使用所属发布线的统一版本号。

## 发布文件数估算

| 调整 | 每条线节省 | J8 累计 | J17 累计 |
| --- | ---: | ---: | ---: |
| 仅生成 MD5 和 SHA-1 校验和后的基线 | — | 552 | 536 |
| 数据库服务收敛为 Starter 与 Webview，撤掉 Core 和聚合 POM | 20 | 532 | 516 |
| 收掉 `geoair-orm-base` | 16 | 516 | 500 |
| 将 `geoair-jdbc-url` 并入 `geoair-tools` | 16 | 500 | 484 |
| 收掉 `geoair-orm` 聚合 POM | 4 | 496 | 480 |
| 将 `geoair-orm-spi` 并入 `geoair-orm-springjpa` | 16 | 480 | 464 |
| 将 `geoair-sdk` 拆入 `geoair-tools` 和 `geoair-core` | 16 | **464** | **448** |
| CSV、GeoJSON、Shapefile 合并，减少两个 Maven 子模块 | 0 | **464** | **448** |

J8 基线来自 J8.1.8 留存上传包的 828 个文件，减去 276 个可选校验和后为 552 个。J17 基线 536 个用于排期估算。留存的 J17.1.7 上传包有 798 个文件，按相同方式折算为 532 个。实际发布以当次构件清单复核。按已核对的包结构，常规 JAR 构件占 16 个文件，纯 POM 构件占 4 个文件。

## 第一批 精简发布配置

- 在常规 Central 发布配置中设置 `<checksums>required</checksums>`。保留 POM、主 JAR、源码 JAR、Javadoc JAR，以及这些文件所需的签名和校验和。核对 ZIP 中生成的校验和扩展名和文件总数。 [Sonatype 发布要求](https://central.sonatype.org/publish/requirements/)
- J17.1.8 作为单独的补发事项处理。沿用定版提交 `0aaaad09`，需要精简校验和时使用现有插件支持的 `-Dchecksums=required`。补发前结合本月已发布用量核对文件数、大小和发布次数。J8.1.8 和 J17.1.8 的定版记录见 [GeoAir 发布流程](geoair-release-process.md)。 [Sonatype Usage Center](https://central.sonatype.org/publish/publish-portal-usage-center/)

## 第二批 收敛数据库服务

保留 `geoair-db-service` 作为普通目录，目录内保留 Starter 和独立 Vue 工程。

- 将 `geoair-db-service-core` 的源码、资源和测试并入 `geoair-db-service-spring-boot-starter`。沿用 Starter 坐标、Java 包名和自动装配入口，Starter 直接继承 `geoair-modules`。迁移原聚合 POM 中实际使用的依赖版本配置，清理被撤下的坐标引用。
- `geoair-db-service-webview` 退出默认 Maven 构建，使用现有 Vue 构建命令。将管理页静态资源打入 Starter，延续 `/dsView/index.html` 访问入口。
- 用 reactor 外、空 Maven 缓存的 Starter 消费工程验收依赖解析、应用启动、自动装配、数据源配置、SQL API 和管理页访问。重点复核 GeoTools 的 OSGeo 仓库入口和达梦依赖，避免迁移时引入旧坐标。 [J8.1.8 空环境验收记录](dependency-repositories/J8.1.8空环境验收记录.md)

## 第三批 收敛 ORM 与公共工具

按 ORM Base 与父 POM、JDBC URL、ORM SPI、SDK 分别提交和回归。

### ORM Base 和父 POM

- `geoair-orm-base` 的正式源码只有一个示例类。梳理它给 `geoair-orm-mybatis` 提供的有效依赖，按两条线分别迁移所需依赖和 scope，再撤掉 Base 坐标。关注 J8 的 `javax.persistence` 与 J17 的 `jakarta.persistence`。
- 将 `geoair-orm` 保留为目录，由 `geoair-standard` 直接聚合各 ORM 模块，子模块直接继承 `geoair-standard`。保留现有 MyBatis、TK、Plus 和 Spring JPA 的发布坐标。用迁移前后的有效 POM 和依赖树核对父级继承、依赖解析及版本。

### JDBC URL 工具

- 将 `geoair-jdbc-url` 的源码和测试并入 `geoair-tools`，沿用 `cn.geoair.comp.jdbc.url` 包名和公开 API。Hutool 作为 Tools 的可选依赖，由实际使用 JDBC URL 能力的调用方显式声明。
- 切换动态数据源、静态 MVT Spark、静态 MVT V4 和文件转换 JDBC 四处依赖。验证已有 URL 的解析、重写和构建，并确认普通 Tools 消费工程的传递依赖。

### ORM SPI

- 将 `geoair-orm-spi` 中需交付的代码并入 `geoair-orm-springjpa`，沿用公开类名、包名和方法签名。J8 验证实体解析、`EntityManagerProvider` 和相关 JPA 调用，J17 按自己的 Jakarta 依赖编译并验证自动装配。
- 更新 Maven 依赖与版本管理。查明直接依赖旧 SPI 坐标的下游，并提供切换到 Spring JPA 的迁移说明。

### SDK

- 将 HTTP 传输、请求体、multipart 上传和校验和计算并入 `geoair-tools`。上传边界使用 JDK UUID，继续复用 Tools 中的日志和异常类。
- 将 `GirSdkUtil` 以及依赖 `Gir` JSON 转换、Servlet 请求对象和缓存的代码放入 `geoair-core`。沿用 `cn.geoair.sdk` 包名和公开 API。保持 `geoair-core → geoair-base → geoair-tools` 的依赖方向，由 Core 调用 Tools 中的通用能力。迁移时核对跨构件调用的可见性，并检查两个 JAR 的类清单。
- 用独立消费者验证旧入口迁移、JSON 请求和响应、multipart 上传、请求验签和重复请求处理。确认旧 SDK 坐标的下游完成切换或有明确的迁移安排，再撤下独立构件。

## 第四批 合并文件转换模块

- 将 `geoair-file-csv`、`geoair-file-geojson`、`geoair-file-shp` 合为 `geoair-file-formats`。保留 `geoair-file-core` 和 `geoair-file-jdbc` 的分层，MySQL、Oracle 和 PostGIS 适配器继续独立选用。
- 更新原三个格式坐标的调用方。将 `geoair-file-test` 的手工转换例程放到按需启用的 Maven profile。
- 每种格式分别验收读写、字段映射、编码和坐标系。核对只依赖 `geoair-file-formats` 的工程的依赖树，确认合并后 GeoTools 格式组件的变化，以及数据库驱动仍按需引入。该组当前上传文件数为 0，收益计入 Maven 模块数。

## 跨发布线验收与放行

1. 先在 J8 实施并逐项回归，再同步到 J17 的后续版本。按各自的 JDK、Spring 和持久化 API 验证。每项合并单独提交，记录受影响的构件、迁移方式和验证结果。
2. 对拟撤下的 Maven 坐标，检查仓库内依赖、已知下游的直接和传递依赖，以及配置文件中的类全名。用 reactor 外的消费工程和隔离的本地仓库验证新 POM 可解析。按对应模块显式运行回归测试，记录实际执行情况。
3. 按现有发布流程打包并核对实际上传 ZIP，统计 ZIP 内文件条目，排除目录条目。每线最多 499 个文件，检查签名、校验和与所需构件齐全。核对组织当月用量后，再完成 Central 正式发布。 [GeoAir 发布流程](geoair-release-process.md) · [Sonatype Usage Center](https://central.sonatype.org/publish/publish-portal-usage-center/)

代码生成模块属于默认构建整理的备选项。`geoair-code-gen-module` 当前参与构建，Demo 已退出默认构建，该组跳过 Central 上传。调整这组模块的构建入口可另行评估，上传收益为 0。

