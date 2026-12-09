package cn.geoair.map.dynamic.mvt.exec;

import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import cn.geoair.map.dynamic.adv.query.IAdvExecutor;
import cn.geoair.map.dynamic.adv.query.apo.OrderApo;
import cn.geoair.map.dynamic.adv.query.enums.AdvEnumsOrder;
import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.dynamic.mvt.consumer.VectorTileBuilderConsumer;
import cn.geoair.map.dynamic.mvt.dto.TileExecutorConfig;
import cn.geoair.map.dynamic.mvt.dto.TileGlobalConfig;
import cn.geoair.map.dynamic.mvt.dto.TileRequestParams;
import cn.geoair.map.dynamic.mvt.tools.AdvMvtDensityUtils;
import cn.geoair.map.dynamic.mvt.tools.param.TileExecParams;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryTransform;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtLabelPointOwnership;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryException;

import cn.geoair.map.dynamic.tools.GirGeoTools;
import cn.geoair.map.dynamic.tools.page.PageActuator;
import cn.geoair.map.dynamic.tools.page.PageConditionDef;
import cn.geoair.map.dynamic.tools.page.PageConfig;
import cn.hutool.core.codec.Base64;
import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.collection.ListUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.apache.commons.lang3.ObjectUtils;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.io.WKBReader;

/**
 * 矢量瓦片查询抽象基类
 * <p>
 * 封装了瓦片查询的公共逻辑（SQL执行、分页、密度合并、几何变换），
 * 子类只需实现各数据库方言的 SQL 生成方法。
 */
public abstract class AbstractVectorTileExecutor extends AbstractITileExecutor {
    public static GiLogger log = GirLoggerFactory.getLogger();

    List<String> keepFieldList = new ArrayList<>();

    static final String geomBox = "geo_box";

    /** 空间字段的别名 */
    static final String GEOM_FIELD_ALIAS_IN_SQL = "geo_root";

    static final String GEOM_FIELD_ALIAS_IN_TRAN = "geom";

    public AbstractVectorTileExecutor(TileRequestParams requestParams, String layerName) {
        super(requestParams, layerName);
        initKeepFieldList();
    }

    public AbstractVectorTileExecutor(
            TileRequestParams requestParams, String layerName, IAdvExecutor iAdvExecutor) {
        super(requestParams, layerName, iAdvExecutor);
        initKeepFieldList();
    }

    private void initKeepFieldList() {
        List<String> keepFieldListTemp = new ArrayList<>();
        String keepField = requestParams.getKeepFields();
        if (ObjectUtil.isNotEmpty(keepField)) {
            keepFieldListTemp = StrUtil.split(keepField, ",");
        } else {
            keepFieldListTemp =
                    requestParams.getKeepFieldList() == null
                            ? new ArrayList<>()
                            : requestParams.getKeepFieldList();
        }
        for (String field : keepFieldListTemp) {
            if (StrUtil.isEmpty(field)) {
                continue;
            }
            String trimmed = field.replace("\"", "").trim();
            int dotIndex = trimmed.lastIndexOf(".");
            if (dotIndex != -1 && dotIndex < trimmed.length() - 1) {
                trimmed = trimmed.substring(dotIndex + 1);
            }
            if (StrUtil.isNotEmpty(trimmed)) {
                keepFieldList.add(trimmed);
            }
        }
        if (StrUtil.isNotBlank(requestParams.getIdFieldName()) && !requestParams.isKeepFieldAll()
                && !keepFieldList.contains(requestParams.getIdFieldName())) {
            throw new IllegalArgumentException("业务标识字段必须加入允许输出字段列表");
        }
    }

    @Override
    public TileGlobalConfig getTileGlobalConfig() {
        TileGlobalConfig tileGlobalConfig = new TileGlobalConfig();
        tileGlobalConfig
                .setTileRequestParams(requestParams.copy())
                .setTileExecConfig(this.tileExecutorConfig.copy())
                .setTileExecParams(this.tileExecParams.copy())
                .setLayerName(layerName)
                .setVersion(2)
                .setCustomVariable(TileRequestParams.copyVariables(customVariable));
        return tileGlobalConfig;
    }

    /**
     * 获取缓冲区边界框 SQL 表达式（数据库方言相关）
     */
    protected abstract String getBufferBboxSqlFunction(TileExecParams tileExecParams);

    /**
     * 获取几何字段的导出表达式（统一返回 Base64(WKB) 或 WKT）
     */
    protected abstract String getGeomExportExpr(String tableAlias, String geomFieldName);

    /**
     * 获取空间相交判断的 WHERE 条件表达式
     */
    protected abstract String getIntersectsWhereExpr(String geomFieldExpr, String withQueryAlias);



    /**
     * 对 SRID 为 0 时的特殊处理表达式（PostGIS 需 SetSRID，Oracle 不需）
     */
    protected String getGeomFieldWithSrid(String tableAlias, String geomFieldName, String srid) {
        if (ObjectUtil.equals(srid, "0")) {
            return tableAlias + "." + geomFieldName;
        }
        return tableAlias + "." + geomFieldName;
    }

    public String getExecSql(TileExecParams tileExecParams) {
        String excuteSQL = "";
        String tableAlias = "root_tt";
        String withQueryAlias = "with_as";
        // 构建表名
        String tbNameOrSql = requestParams.getTbNameOrSql();
        String schema = requestParams.getSchemaName();
        boolean isSqlView = iAdvExecutor.tbTableIsSqlView(tbNameOrSql);
        String finalTbName = null;
        if (isSqlView) {
            String tbRemoveSqlSpaces = iAdvExecutor.tbRemoveSqlSpaces(tbNameOrSql);
            // Oracle 子查询后面不能用 AS，oracleDialectTableNameUtil 里面处理了
            finalTbName = iAdvExecutor.tbBuildAsTable(
                    StrUtil.format("({})", tbRemoveSqlSpaces), tableAlias);
        } else {
            String tbGetTableNameWithSchema =
                    iAdvExecutor.tbGetTableNameWithSchema(tbNameOrSql, schema);
            finalTbName = iAdvExecutor.tbBuildAsTable(
                    StrUtil.format("( select * from  {})", tbGetTableNameWithSchema), tableAlias);
        }
        // 校验必要参数
        Envelope dataExtent = tileExecParams.getDataExtent();
        if (ObjectUtils.anyNull(
                dataExtent,
                requestParams.getSrid(),
                requestParams.getGeomFieldName(),
                requestParams.getDsId())) {
            log.error("缺少必要参数，无法查询瓦片数据");
            return null;
        }
        String polygonFunction = getBufferBboxSqlFunction(tileExecParams);
        String geomFieldName = requestParams.getGeomFieldName();
        String srid = requestParams.getSrid();
        // 构建geom字段表达式（添加表别名前缀，处理 SRID=0 的情况）
        String geomField = getGeomFieldWithSrid(tableAlias, geomFieldName, srid);

        StringBuilder withSQL = new StringBuilder();
        withSQL.append("\n")
                .append("WITH   ")
                .append(withQueryAlias)
                .append(" AS ( select  ")
                .append(polygonFunction)
                .append("   AS  ")
                .append(geomBox)
                .append(") ");
        StringBuilder rootSql = new StringBuilder();
        rootSql.append("SELECT ");
        if (ObjectUtil.isEmpty(keepFieldList) && !requestParams.isKeepFieldAll()) {
            rootSql.append(getGeomExportExpr(tableAlias, geomFieldName))
                    .append(" as  ")
                    .append(GEOM_FIELD_ALIAS_IN_SQL);
        } else if (requestParams.isKeepFieldAll()) {
            rootSql.append(tableAlias)
                    .append(".*")
                    .append(", ")
                    .append(getGeomExportExpr(tableAlias, geomFieldName))
                    .append(" as  ")
                    .append(GEOM_FIELD_ALIAS_IN_SQL);
        } else {
            List<String> aliasFields = new ArrayList<>();
            for (String field : keepFieldList) {
                if (StrUtil.isNotBlank(field)) {
//                    aliasFields.add(tableAlias + "." + StrUtil.wrap(field, "\""));
                    aliasFields.add(tableAlias + "." + iAdvExecutor.tbQuoteFieldName(field));
                }
            }
            rootSql.append(String.join(", ", aliasFields))
                    .append(", ")
                    .append(getGeomExportExpr(tableAlias, geomFieldName))
                    .append(" as  ")
                    .append(GEOM_FIELD_ALIAS_IN_SQL);
        }

        rootSql.append(" FROM ")
                .append(finalTbName)
                .append(",  ")
                .append(withQueryAlias)
                .append(" ")
                .append(withQueryAlias)
                .append(" WHERE ")
                .append(getIntersectsWhereExpr(geomField, withQueryAlias))
                .append(" AND ")
                .append(geomField)
                .append(" IS NOT NULL  ");

            excuteSQL = withSQL.toString() + "\n" + rootSql;
        return excuteSQL;
    }

    @Override
    public void getRecordByStream(VectorTileBuilderConsumer vectorTileBuilder) {
        String execSql = this.tileExecParams.getExecSql();
        if (StrUtil.isEmpty(execSql)) {
            execSql = getExecSql(this.tileExecParams);
        }
        if (execSql == null) {
            return;
        }

        doExecSQL(vectorTileBuilder, execSql);
    }

    protected void doExecSQL(VectorTileBuilderConsumer vectorTileBuilder, String excuteSQL) {
        TileExecutorConfig.LowLevelOptStrategy lowLevelOptStrategy =
                tileExecutorConfig.getLowLevelOptStrategy();
        int pagingStartLevel = tileExecutorConfig.getPagingStartLevel();
        int limitStartLevel = tileExecutorConfig.getLimitStartLevel();
        TileExecutorConfig.DensityOptStrategy densityOptStrategy =
                tileExecutorConfig.getDensityOptStrategy();
        final int DEFAULT_DENSITY_COUNT = 3000;
        List<GirAdvOneRow> girAdvOneRows = new ArrayList<>();
        boolean needTrans = true;
        try {
            if (lowLevelOptStrategy.equals(TileExecutorConfig.LowLevelOptStrategy.PAGING)
                    && zoom <= pagingStartLevel) {
                Long totalCount = iAdvExecutor.pCount(excuteSQL);
                if (totalCount == 0) {
                    return;
                }
                int pagingThreshold = tileExecutorConfig.getPagingThreshold();

                if (totalCount > pagingThreshold) {
                    girAdvOneRows =
                            parallelPageQueryReturnList(
                                    excuteSQL,
                                    totalCount,
                                    GEOM_FIELD_ALIAS_IN_SQL,
                                    this::featuresTransform);
                    needTrans = false;
                } else {
                    girAdvOneRows = iAdvExecutor.bSelectList(excuteSQL);
                }
            } else if (lowLevelOptStrategy.equals(TileExecutorConfig.LowLevelOptStrategy.LIMIT)
                    && zoom <= limitStartLevel) {
                excuteSQL = iAdvExecutor.tbRemoveSqlSpaces(excuteSQL);
                Long maxLimitCount = tileExecutorConfig.getMaxLimitCount();
                String sql = iAdvExecutor.tbBuildPageSql(excuteSQL, Math.toIntExact(maxLimitCount), 0L);
                girAdvOneRows = iAdvExecutor.bSelectList(sql);
            } else {
                girAdvOneRows = iAdvExecutor.bSelectList(excuteSQL);
            }
        } catch (Exception e) {
            log.error("获取瓦片数据列表失败，错误类型：{}", e.getClass().getSimpleName());
            if (e instanceof MvtGeometryException) {
                throw (MvtGeometryException) e;
            }
            throw new IllegalStateException("数据查询失败");
        }
        processGirAdvOneRowList(
                girAdvOneRows,
                needTrans,
                densityOptStrategy,
                vectorTileBuilder,
                DEFAULT_DENSITY_COUNT,
                gridSrid);
    }

    private void processGirAdvOneRowList(
            List<GirAdvOneRow> girAdvOneRows,
            boolean needTransform,
            TileExecutorConfig.DensityOptStrategy densityOptStrategy,
            Consumer<GirAdvOneRow> vectorTileBuilder,
            int limit,
            int gridSrid) {
        if (CollectionUtil.isEmpty(girAdvOneRows)) {
            return;
        }
        List<GirAdvOneRow> transList = girAdvOneRows;
        if (needTransform) {
            transList =
                    girAdvOneRows
                            .stream()
                            .map(AbstractVectorTileExecutor::copyFeature)
                            .peek(this::featuresTransform)
                            .collect(Collectors.toList());
        }
        if (requestParams.getGeometryMode() == MvtGeometryMode.LABEL_POINT
                && StrUtil.isNotBlank(requestParams.getIdFieldName())) {
            // 仅按业务身份消除 SQL/分页产生的记录副本，同名的不同身份始终独立。
            Map<Object, GirAdvOneRow> byId = new LinkedHashMap<>();
            List<GirAdvOneRow> unique = new ArrayList<>();
            for (GirAdvOneRow row : transList) {
                Object id = row.get(requestParams.getIdFieldName());
                Geometry geometry = (Geometry) row.get(GEOM_FIELD_ALIAS_IN_TRAN);
                if (id == null || geometry == null) {
                    unique.add(row);
                    continue;
                }
                GirAdvOneRow previous = byId.get(id);
                if (previous == null) {
                    byId.put(id, row);
                    unique.add(row);
                } else if (!geometry.equalsExact((Geometry) previous.get(GEOM_FIELD_ALIAS_IN_TRAN))) {
                    failedGeometries.incrementAndGet();
                    throw new MvtGeometryException(MvtGeometryMode.LABEL_POINT, "同一业务标识对应不同代表点");
                }
            }
            transList = unique;
        }
        if (requestParams.getGeometryMode() == MvtGeometryMode.ORIGINAL
                && TileExecutorConfig.DensityOptStrategy.DENSITY_MERGING.equals(densityOptStrategy)) {
            List<GirAdvOneRow> girAdvOneRowsCoalesce =
                    AdvMvtDensityUtils.doCoalesceBySpatialDensity(
                            transList,
                            Math.toIntExact(limit),
                            GEOM_FIELD_ALIAS_IN_TRAN,
                            GEOM_FIELD_ALIAS_IN_TRAN,
                            gridSrid);
            girAdvOneRowsCoalesce.forEach(vectorTileBuilder);
        } else {
            transList.forEach(vectorTileBuilder);
        }
    }

    public void featuresTransform(GirAdvOneRow oneRow) {
        sourceGeometries.incrementAndGet();
        try {

            String geomEncodeStr = oneRow.getStr(GEOM_FIELD_ALIAS_IN_SQL);
            if (StrUtil.isEmpty(geomEncodeStr)) {
                emptyGeometries.incrementAndGet();
                oneRow.remove(GEOM_FIELD_ALIAS_IN_SQL);
                oneRow.remove(GEOM_FIELD_ALIAS_IN_TRAN);
                return;
            }
            Geometry geometry;
            // 默认 WKB Base64 路径 (PostGIS, MySQL)
            byte[] decode = Base64.decode(geomEncodeStr);
            WKBReader wkbReader = new WKBReader();
            geometry = wkbReader.read(decode);
            Geometry finalGeometry = prepareSourceGeometry(geometry);
            oneRow.remove(GEOM_FIELD_ALIAS_IN_TRAN);
            if (finalGeometry != null && !finalGeometry.isEmpty()) {
                oneRow.put(GEOM_FIELD_ALIAS_IN_TRAN, finalGeometry);
            }
            oneRow.remove(GEOM_FIELD_ALIAS_IN_SQL);
        } catch (Exception e) {
            failedGeometries.incrementAndGet();
            if (e instanceof MvtGeometryException) {
                throw (MvtGeometryException) e;
            }
            throw new MvtGeometryException(requestParams.getGeometryMode(), "源几何解析、投影或派生失败");
        }
    }

    /** 必须先从完整源几何派生，再投影、确定归属和裁剪；查询仅使用相交条件，不截断源几何。 */
    protected Geometry prepareSourceGeometry(Geometry source) {
        Geometry geometry = MvtGeometryTransform.transform(source, requestParams.getGeometryMode());
        if (geometry == null) {
            emptyGeometries.incrementAndGet();
            return null;
        }
        if (gridSrid != sourceDataSrid) {
            geometry = GirGeoTools.defaultInstance().getSridOpt().convert(geometry, sourceDataSrid, gridSrid);
        }
        if (requestParams.getGeometryMode() == MvtGeometryMode.LABEL_POINT) {
            if (!MvtLabelPointOwnership.owns(geometry, tileExecParams.getGridExtent(), gridSrid)) {
                outsideTileGeometries.incrementAndGet();
                return null;
            }
            return geometry;
        }
        try {
            Geometry clipped = tileExecParams.getGridExtentBufferBoxGeom().intersection(geometry);
            if (requestParams.getGeometryMode() == MvtGeometryMode.BOUNDARY && geometry.getDimension() == 1) {
                // 面边界仅与瓦片角点相切时可能得到孤立点，这不是线边界输出，必须排除。
                clipped = LinearComponentExtracter.getGeometry(clipped);
            }
            return clipped;
        } catch (RuntimeException e) {
            // 保留旧裁剪失败后的编码器兜底，但 BOUNDARY 已经是完整真实边界。
            return geometry;
        }
    }

    /** 数据库适配层可能复用结果对象，处理前复制行与全部几何值。 */
    protected static GirAdvOneRow copyFeature(GirAdvOneRow source) {
        GirAdvOneRow result = GirAdvOneRow.ofByMap(source);
        for (Map.Entry<String, Object> entry : result.entrySet()) {
            if (entry.getValue() instanceof Geometry) {
                entry.setValue(((Geometry) entry.getValue()).copy());
            }
        }
        return result;
    }

    public List<GirAdvOneRow> parallelPageQueryReturnList(
            String excuteSQL,
            Long totalCount,
            String orderFileIdName,
            Consumer<GirAdvOneRow> featuresTransform) {

        Long maxPageNumber = tileExecutorConfig.getMaxPageNumber();
        Long maxPageSize = tileExecutorConfig.getMaxPageSize();
        AtomicReference<RuntimeException> pageFailure = new AtomicReference<>();

        PageActuator<GirAdvOneRow> pageActuatorOpt =
                GirGeoTools.defaultInstance().getPageActuatorOpt(
                        new PageConditionDef<GirAdvOneRow>() {

                            @Override
                            public Long getTotalRecordCount() {
                                return totalCount;
                            }

                            @Override
                            public void setPageConfig(PageConfig pageConfig) {
                                pageConfig.setMaxPageNo(maxPageNumber);
                                pageConfig.setPageSize(maxPageSize);
                                pageConfig.setPageNumStartByZero(false);
                                pageConfig.setParallelConsumeRecordIs(true);
                                pageConfig.setParallelExecPageIs(true);
                                pageConfig.setSaveResultListIs(true);
                            }

                            @Override
                            public boolean handlePageException(
                                    Integer pageNo, Integer pageSize, Exception e) {
                                log.warn("分页查询失败：页码[{}]，页大小[{}]，错误类型：{}",
                                        pageNo, pageSize, e.getClass().getSimpleName());
                                if (requestParams.getGeometryMode() != MvtGeometryMode.ORIGINAL) {
                                    Throwable cause = e;
                                    while (cause.getCause() != null && !(cause instanceof MvtGeometryException)) {
                                        cause = cause.getCause();
                                    }
                                    pageFailure.compareAndSet(null, cause instanceof MvtGeometryException
                                            ? (MvtGeometryException) cause : new IllegalStateException("数据分页查询失败"));
                                    return false;
                                }
                                // 旧 ORIGINAL 保留跳过失败页的既有策略；新派生服务不得假装完整成功。
                                return true;
                            }

                            @Override
                            public List<GirAdvOneRow> getPageRecords(
                                    Integer pageNo, Integer pageSize) {
                                String orderSql =
                                        iAdvExecutor.pBuildSqlWithOrder(
                                                excuteSQL,
                                                ListUtil.of(
                                                        OrderApo.create(
                                                                orderFileIdName,
                                                                AdvEnumsOrder.升序)));
                                String pageSQL =
                                        iAdvExecutor.pBuildPageSql(
                                                orderSql, pageSize, pageNo, false);
                                List<GirAdvOneRow> girAdvOneRows =
                                        iAdvExecutor.bSelectList(pageSQL);
                                return girAdvOneRows
                                        .stream()
                                        .parallel()
                                        .map(AbstractVectorTileExecutor::copyFeature)
                                        .peek(featuresTransform)
                                        .collect(Collectors.toList());
                            }
                        });
        pageActuatorOpt.execute();
        if (pageFailure.get() != null) {
            throw pageFailure.get();
        }

        return pageActuatorOpt.getFinalDataList();
    }
}
