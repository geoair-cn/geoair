package cn.geoair.map.dynamic.mvt.tools.geometry;

/** 可返回调用方的几何错误，不携带源记录或连接内容。 */
public class MvtGeometryException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public MvtGeometryException(MvtGeometryMode mode, String reason) {
        super("几何输出模式 " + mode.name() + " 失败：" + reason);
    }
}
