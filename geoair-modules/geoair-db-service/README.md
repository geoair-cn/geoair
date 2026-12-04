

## Maven 和前端构建

- 后端使用 `cn.geoair.devkit:geoair-db-service-spring-boot-starter`，包含数据库服务、自动装配以及 `/dsView/index.html` 的静态资源。直接依赖原 `geoair-db-service-core` 的工程改为依赖 Starter。
- Webview 使用独立 Vue 工程。前端修改后在该目录执行 `npm run build`，将 `dist` 中对应的静态资源更新到 Starter 的 `src/main/resources/resources/dsView`，保留部署使用的 `serverPathConfig.js`。
