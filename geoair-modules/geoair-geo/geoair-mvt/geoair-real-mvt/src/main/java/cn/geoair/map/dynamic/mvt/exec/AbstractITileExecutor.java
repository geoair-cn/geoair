package cn.geoair.map.dynamic.mvt.exec;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicLong;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryException;
import vector_tile.VectorTile;


import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import com.alibaba.fastjson2.JSONObject;

import cn.geoair.map.dynamic.adv.GirAdvQuery;
import cn.geoair.map.dynamic.adv.query.IAdvExecutor;
import cn.geoair.map.dynamic.adv.query.result.GirAdvOneRow;
import cn.geoair.map.dynamic.mvt.GirRealMvtHelper;
import cn.geoair.map.dynamic.mvt.consumer.VectorTileBuilderConsumer;
import cn.geoair.map.dynamic.mvt.dto.TileExecutorConfig;
import cn.geoair.map.dynamic.mvt.dto.TileRequestParams;
import cn.geoair.map.dynamic.mvt.exec.dto.TileRequest;
import cn.geoair.map.dynamic.mvt.tools.AdvMvtTileUtils;
import cn.geoair.map.dynamic.mvt.tools.model.PbfInfo;
import cn.geoair.map.dynamic.mvt.tools.param.TileExecParams;

import cn.hutool.core.util.StrUtil;
import lombok.Getter;


/**
 * @author ：张逢吉
 * @date ：Created in 2025/12/19 11:29 @description： TODO
 */

public abstract class AbstractITileExecutor implements ITileExecutor {
	public static GiLogger log = GirLoggerFactory.getLogger();
	abstract void getRecordByStream(VectorTileBuilderConsumer vectorTileBuilder);

	abstract void featuresTransform(GirAdvOneRow oneRow);

	@Override
	public TileExecutorConfig getTileExecutorConfig() {
		return tileExecutorConfig;
	}

	JSONObject customVariable;

	@Override
	public ITileExecutor setCustomVariable(JSONObject customVariable) {
		this.customVariable = TileRequestParams.copyVariables(customVariable);
		return this;
	}

	/**
	 * 当前矢量瓦片请求是否成功
	 */
	@Getter
	protected boolean successIs = false;

	protected TileExecutorConfig tileExecutorConfig = new TileExecutorConfig();

	// 核心配置参数：直接持有TileRequestParams对象
	protected TileRequestParams requestParams;

	protected TileExecParams tileExecParams;

	protected final AtomicLong sourceGeometries = new AtomicLong();
	protected final AtomicLong emptyGeometries = new AtomicLong();
	protected final AtomicLong failedGeometries = new AtomicLong();
	protected final AtomicLong outsideTileGeometries = new AtomicLong();

	/**
	 * 网格的坐标系
	 */

	int gridSrid;

	/**
	 * 数据的坐标系
	 */
	int sourceDataSrid;

	protected int zoom;

	protected int x;

	protected int y;

	// 执行器（固定依赖，单独维护）
	protected IAdvExecutor iAdvExecutor;

	/**
	 * 图层名称
	 */
	String layerName;

	public AbstractITileExecutor(
			TileRequestParams requestParams, String layerName) {
		this(requestParams, layerName, null);
	}

	public AbstractITileExecutor(
			TileRequestParams requestParams, String layerName, IAdvExecutor iAdvExecutor) {
		this.requestParams = requestParams.copy();
		requestParams = this.requestParams;
		this.layerName = layerName;
		// 初始化执行器（从Params获取数据源ID和Schema）
		gridSrid = requestParams.isGeoIs() ? 4326 : 3857;
		String srid = requestParams.getSrid();
		if (StrUtil.isEmpty(srid) || srid.equals("0")) {
			if (StrUtil.isNotBlank(requestParams.getTransform())) {
				sourceDataSrid = Integer.parseInt(requestParams.getTransform());
			}
			else {
				sourceDataSrid = 3857;
			}
		}
		else {
			sourceDataSrid = Integer.parseInt(srid);
		}
		if (iAdvExecutor != null) {
			this.iAdvExecutor = iAdvExecutor;
		} else {
			this.iAdvExecutor = GirAdvQuery.getIAdvExecutor(
					Objects.isNull(requestParams.getDsId()) ? "-1" : requestParams.getDsId() ,
					requestParams.getSchemaName());
		}
	}

	@Override
	public synchronized TileExecParams getTileExecParams(int zoom, int x, int y) {
		tileExecParams = AdvMvtTileUtils.getTileExecParamsNotHasSql(zoom, x, y, gridSrid, sourceDataSrid);
		String execSql = getExecSql(tileExecParams);
		tileExecParams.setExecSql(execSql);
		return tileExecParams.copy();
	}

	public synchronized void setTileExecutorConfig(TileExecutorConfig tileExecutorConfig) {
		this.tileExecutorConfig = tileExecutorConfig.copy();
	}

	public synchronized TileRequest getTileData(int zoom, int x, int y) {
		// 执行器保留逐瓦片成员变量，同一实例串行执行，工厂创建的不同模式实例彼此独立。
		successIs = false;
		sourceGeometries.set(0L);
		emptyGeometries.set(0L);
		failedGeometries.set(0L);
		outsideTileGeometries.set(0L);
		this.zoom = zoom;
		this.x = x;
		this.y = y;
		TileRequest tileRequest = new TileRequest();
		byte[] pbfData = new byte[0];
		try {
			this.tileExecParams = getTileExecParams(zoom, x, y);
			boolean ignoreMinZoom = tileExecutorConfig.isIgnoreMinZoom();
			if (zoom >= requestParams.getMinZoom() || ignoreMinZoom) {
				VectorTileBuilderConsumer vectorTileBuilder = GirRealMvtHelper.getInstance()
						.getVectorTileBuilderConsumer(this.tileExecParams.getGridExtent(), layerName, gridSrid,
								getTileGlobalConfig());
				getRecordByStream(vectorTileBuilder);
				pbfData = vectorTileBuilder.build();
				successIs = true;
			}
		}
		catch (Exception e) {
			log.error("获取瓦片数据失败，模式：{}，错误类型：{}", requestParams.getGeometryMode(), e.getClass().getSimpleName());
			successIs = false;
			String message = e instanceof MvtGeometryException ? e.getMessage()
					: "瓦片生成失败，几何输出模式 " + requestParams.getGeometryMode().name() + "：数据查询或编码失败";
			pbfData = message.getBytes(StandardCharsets.UTF_8);
		}

		tileRequest.setPbfInfo(new PbfInfo().setData(pbfData).setZoom(zoom).setGridSrid(gridSrid));
		tileRequest.setSuccessIs(successIs);
		tileRequest.setGeometryStatistics(geometryStatistics(successIs ? pbfData : new byte[0]));
		return tileRequest;
	}

	private Map<String, Long> geometryStatistics(byte[] pbf) {
		Map<String, Long> result = new LinkedHashMap<>();
		result.put("sourceFeatures", sourceGeometries.get());
		result.put("emptyGeometryFeatures", emptyGeometries.get());
		result.put("failedGeometryFeatures", failedGeometries.get());
		result.put("outsideTileFeatures", outsideTileGeometries.get());
		long points = 0L;
		long lines = 0L;
		long polygons = 0L;
		try {
			if (pbf.length > 0) {
				for (VectorTile.Tile.Layer layer : VectorTile.Tile.parseFrom(pbf).getLayersList()) {
					for (VectorTile.Tile.Feature feature : layer.getFeaturesList()) {
						switch (feature.getType()) {
							case POINT: points++; break;
							case LINESTRING: lines++; break;
							case POLYGON: polygons++; break;
							default: break;
						}
					}
				}
			}
		} catch (Exception e) {
			// 自定义 Helper 若返回非标准 PBF，计数不能伪装成成功解析。
			result.put("pbfStatisticsFailed", 1L);
		}
		result.put("pointFeatures", points);
		result.put("lineFeatures", lines);
		result.put("polygonFeatures", polygons);
		return result;
	}

}
