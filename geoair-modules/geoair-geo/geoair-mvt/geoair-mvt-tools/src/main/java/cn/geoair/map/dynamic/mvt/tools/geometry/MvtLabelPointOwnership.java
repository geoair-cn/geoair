package cn.geoair.map.dynamic.mvt.tools.geometry;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;

/** 固定注记点按核心瓦片归属：x 左闭右开，y 上闭下开，不生成缓冲副本。 */
public final class MvtLabelPointOwnership {
    private MvtLabelPointOwnership() {
    }

    public static boolean owns(Geometry point, Envelope tile) {
        return owns(point, tile, 0);
    }

    /** 世界最外的右边与下边闭合到末列/末行，不环绕到另一侧世界。 */
    public static boolean owns(Geometry point, Envelope tile, int gridSrid) {
        if (point == null || point.isEmpty()) {
            return false;
        }
        Coordinate coordinate = point.getCoordinate();
        double worldMaxX = gridSrid == 3857 ? Math.PI * 6378137.0D : 180.0D;
        double worldMinY = gridSrid == 3857 ? -worldMaxX : -90.0D;
        boolean closeWorldEdge = gridSrid == 3857 || gridSrid == 4326 || gridSrid == 4490;
        boolean lastColumn = closeWorldEdge && coordinate.x == tile.getMaxX()
                && Math.abs(tile.getMaxX() - worldMaxX) <= Math.ulp(worldMaxX) * 8;
        boolean lastRow = closeWorldEdge && coordinate.y == tile.getMinY()
                && Math.abs(tile.getMinY() - worldMinY) <= Math.ulp(worldMinY) * 8;
        return coordinate.x >= tile.getMinX() && (coordinate.x < tile.getMaxX() || lastColumn)
                && (coordinate.y > tile.getMinY() || lastRow) && coordinate.y <= tile.getMaxY();
    }
}
