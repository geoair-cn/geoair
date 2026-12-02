package cn.geoair.map.dynamic.mvt.tools.decode;

import cn.geoair.map.dynamic.mvt.tools.model.MvtLayerMetadata;
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.concat;
import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.geometry;
import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.gzip;
import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.layer;
import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.message;
import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.number;
import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.tile;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** 真实PBF局部坐标四至回归；预期值由完整坐标列给出，不依据extent推断或裁剪。 */
public class MvtGeometryBoundsTest {
    @Test
    public void pointsKeepNegativeAndBeyondExtentBufferCoordinates() throws Exception {
        assertBounds(readFeatures(4096, feature(1, 9, zig(10), zig(20))), 10, 20, 10, 20);

        // 一个MoveTo包含三个点：(-12,-9)、(300,280)、(-20,260)。
        MvtLayerMetadata buffered = readFeatures(256, feature(1, 25,
                zig(-12), zig(-9), zig(312), zig(289), zig(-320), zig(-20)));
        assertEquals(256, buffered.getExtent());
        assertBounds(buffered, -20, -9, 300, 280);
    }

    @Test
    public void multipartLinesAccumulateDeltasAcrossMoveToCommands() throws Exception {
        // 第一段(100,100)->(140,160)->(120,200)，第二段(-50,20)->(20,30)。
        MvtLayerMetadata result = readFeatures(4096, feature(2,
                9, zig(100), zig(100),
                18, zig(40), zig(60), zig(-20), zig(40),
                9, zig(-170), zig(-180),
                10, zig(70), zig(10)));
        assertBounds(result, -50, 20, 140, 200);
        assertEquals(1L, result.getFeatureCount());
    }

    @Test
    public void polygonHolesAndPartsKeepTheCursorAtLastVertexAfterClosePath() throws Exception {
        // 外环、孔洞及第二个离散外环共用一个feature游标，ClosePath不把游标移回环起点。
        MvtLayerMetadata result = readFeatures(4096, polygonWithHoleAndAnotherPart());
        assertBounds(result, 10, -10, 90, 40);
        assertEquals(1L, result.getFeatureCount());
        assertTrue(result.getGeometryTypes().contains("Polygon"));
    }

    @Test
    public void layerUnionsFeatureBoundsButEachFeatureStartsFromOrigin() throws Exception {
        MvtLayerMetadata result = readFeatures(4096,
                feature(1, 9, zig(100), zig(200)),
                feature(1, 9, zig(-5), zig(8)),
                feature(2, 9, zig(10), zig(-20), 10, zig(20), zig(-20)));
        assertBounds(result, -5, -40, 100, 200);
        assertEquals(3L, result.getFeatureCount());
    }

    @Test
    public void absentAndEmptyGeometryHaveNullBoundsWhileZeroPointHasRealBounds() throws Exception {
        byte[] bytes = tile(layer("no-features"),
                layer("empty-features", message(2, number(3, 1)),
                        message(2, concat(number(3, 2), geometry()))),
                layer("zero-point", message(2, feature(1, 9, 0, 0))));
        MvtTileMetadata result = new MvtMetadataReader().read(bytes);
        assertNull(result.getLayers().get(0).getGeometryBounds());
        assertNull(result.getLayers().get(1).getGeometryBounds());
        assertEquals(2L, result.getLayers().get(1).getFeatureCount());
        assertBounds(result.getLayers().get(2), 0, 0, 0, 0);
        assertTrue(new MvtMetadataReader().read(new byte[0]).getLayers().isEmpty());
    }

    @Test
    public void layerBoundsAndRepeatedReaderResultsDoNotShareMutableState() throws Exception {
        byte[] bytes = tile(layer("first", message(2, feature(1, 9, zig(10), zig(20)))),
                layer("second", message(2, feature(1, 9, zig(-100), zig(-200)))));
        MvtMetadataReader reader = new MvtMetadataReader();
        MvtTileMetadata firstRead = reader.read(bytes);
        MvtLayerMetadata firstLayer = firstRead.getLayers().get(0);
        MvtLayerMetadata secondLayer = firstRead.getLayers().get(1);
        assertBounds(firstLayer, 10, 20, 10, 20);
        assertBounds(secondLayer, -100, -200, -100, -200);
        assertNotSame(firstLayer.getGeometryBounds(), secondLayer.getGeometryBounds());
        firstLayer.getGeometryBounds().set(0, Long.MIN_VALUE);
        assertBounds(secondLayer, -100, -200, -100, -200);

        MvtTileMetadata secondRead = reader.read(bytes);
        assertBounds(secondRead.getLayers().get(0), 10, 20, 10, 20);
        assertNotSame(firstLayer.getGeometryBounds(), secondRead.getLayers().get(0).getGeometryBounds());
        byte[] other = tile(layer("other", message(2, feature(1, 9, zig(5), zig(6)))));
        assertBounds(reader.read(other).getLayers().get(0), 5, 6, 5, 6);
        assertBounds(secondRead.getLayers().get(1), -100, -200, -100, -200);
    }

    @Test
    public void packedAndUnpackedSlicesMaySplitCoordinatePairsWithoutResettingBounds() throws Exception {
        // 一个MoveTo(3)被拆到四段geometry字段，中间还插入无关feature.id和空packed字段。
        // 完整点列为(-8,4)、(12,-5)、(-18,10)。
        byte[] split = concat(number(3, 1),
                geometry(25, zig(-8)),
                number(1, 123), number(4, zig(4)), geometry(),
                geometry(zig(20), zig(-9), zig(-30)),
                number(4, zig(15)));
        assertBounds(readFeatures(4096, split), -18, -5, 12, 10);
        assertBounds(readFeatures(4096, feature(1, 25,
                zig(-8), zig(4), zig(20), zig(-9), zig(-30), zig(15))), -18, -5, 12, 10);
    }

    @Test
    public void validUint32DeltasAccumulateBeyondSignedIntRangeWithoutWrapping() throws Exception {
        MvtLayerMetadata positive = readFeatures(4096, feature(1, 25,
                zig(Integer.MAX_VALUE), zig(Integer.MIN_VALUE),
                zig(Integer.MAX_VALUE), zig(Integer.MIN_VALUE),
                zig(Integer.MAX_VALUE), zig(Integer.MIN_VALUE)));
        assertBounds(positive, 2147483647L, -6442450944L, 6442450941L, -2147483648L);

        MvtLayerMetadata negative = readFeatures(4096, feature(2,
                9, zig(Integer.MIN_VALUE), zig(Integer.MAX_VALUE),
                10, zig(Integer.MIN_VALUE), zig(Integer.MAX_VALUE)));
        assertBounds(negative, -4294967296L, 2147483647L, -2147483648L, 4294967294L);
    }

    @Test
    public void gzipAndPlainMvtReportTheSameRawGeometryBounds() throws Exception {
        byte[] plain = tile(layer("areas", number(5, 256), message(2, polygonWithHoleAndAnotherPart())),
                layer("buffered-points", message(2, feature(1, 17,
                        zig(-8), zig(5000), zig(9008), zig(-5004)))));
        MvtMetadataReader reader = new MvtMetadataReader();
        MvtTileMetadata decoded = reader.read(plain);
        MvtTileMetadata compressed = reader.read(gzip(plain));
        assertTrue(compressed.isGzip());
        assertEquals(plain.length, compressed.getDecodedBytes());
        assertEquals(decoded.getLayers().size(), compressed.getLayers().size());
        for (int i = 0; i < decoded.getLayers().size(); i++) {
            MvtLayerMetadata left = decoded.getLayers().get(i);
            MvtLayerMetadata right = compressed.getLayers().get(i);
            assertEquals(left.getName(), right.getName());
            assertEquals(left.getGeometryBounds(), right.getGeometryBounds());
            assertNotSame(left.getGeometryBounds(), right.getGeometryBounds());
        }
        assertBounds(compressed.getLayers().get(0), 10, -10, 90, 40);
        assertBounds(compressed.getLayers().get(1), -8, -4, 9000, 5000);
    }

    private static byte[] polygonWithHoleAndAnotherPart() throws IOException {
        return feature(3,
                // 外环：(10,10)、(40,10)、(40,40)、(10,40)。
                9, zig(10), zig(10), 26, zig(30), 0, 0, zig(30), zig(-30), 0, 15,
                // 孔洞：(20,20)、(20,30)、(30,30)、(30,20)。
                9, zig(10), zig(-20), 26, 0, zig(10), zig(10), 0, 0, zig(-10), 15,
                // 第二外环：(70,-10)、(90,-10)、(90,10)、(70,10)。
                9, zig(40), zig(-30), 26, zig(20), 0, 0, zig(20), zig(-20), 0, 15);
    }

    private static byte[] feature(int type, long... commands) throws IOException {
        return concat(number(3, type), geometry(commands));
    }

    private static MvtLayerMetadata readFeatures(int extent, byte[]... features) throws IOException {
        byte[][] fields = new byte[features.length + 1][];
        fields[0] = number(5, extent);
        for (int i = 0; i < features.length; i++) {
            fields[i + 1] = message(2, features[i]);
        }
        return new MvtMetadataReader().read(tile(layer("bounds", fields))).getLayers().get(0);
    }

    /** 仅编码独立测试坐标差值，保留uint32的完整正数取值。 */
    private static long zig(int delta) {
        return ((long) delta << 1) ^ (delta >> 31);
    }

    private static void assertBounds(MvtLayerMetadata layer, long minX, long minY, long maxX, long maxY) {
        List<Long> expected = Arrays.asList(minX, minY, maxX, maxY);
        assertEquals(layer.getName(), expected, layer.getGeometryBounds());
    }
}
