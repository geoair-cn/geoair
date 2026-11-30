package cn.geoair.map.dynamic.statics.mvt.spark.vectile.impl.v3;

import cn.geoair.map.dynamic.mvt.tools.geometry.MvtFeatureIdentity;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryMode;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtGeometryTransform;
import cn.geoair.map.dynamic.mvt.tools.geometry.MvtLabelPointOwnership;
import org.junit.Assert;
import org.junit.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.io.WKBWriter;
import org.locationtech.jts.io.WKTReader;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 源几何派生规则与旧质心语义的独立验收。 */
public class MvtGeometryTransformTest {
    private final WKTReader reader = new WKTReader();

    @Test
    public void originalAndNullModeReturnIndependentUnchangedGeometry() throws Exception {
        Geometry source = reader.read("POLYGON ((0 0, 8 0, 8 8, 0 8, 0 0))");
        source.setSRID(4490);
        Geometry first = MvtGeometryTransform.transform(source, MvtGeometryMode.ORIGINAL);
        Geometry second = MvtGeometryTransform.transform(source, null);
        Assert.assertNotSame(source, first);
        Assert.assertNotSame(first, second);
        Assert.assertTrue(source.equalsExact(first));
        Assert.assertEquals(4490, first.getSRID());
        first.getCoordinate().x = 99;
        Assert.assertEquals(0, source.getCoordinate().x, 0);
        Assert.assertEquals(0, second.getCoordinate().x, 0);
    }

    @Test
    public void concavePolygonLabelIsInsideWhileCentroidKeepsItsOldMeaning() throws Exception {
        Geometry source = reader.read("POLYGON ((0 0, 8 0, 8 2, 2 2, 2 8, 0 8, 0 0))");
        Geometry label = MvtGeometryTransform.transform(source, MvtGeometryMode.LABEL_POINT);
        Geometry centroid = MvtGeometryTransform.transform(source, MvtGeometryMode.CENTROID);
        Assert.assertTrue(source.contains(label));
        Assert.assertTrue(source.getCentroid().equalsExact(centroid));
        Assert.assertFalse("该凹面质心位于面外，不能把旧 CENTROID 偷换成面内点", source.contains(centroid));
        Assert.assertFalse(label.equalsExact(centroid));
    }

    @Test
    public void donutLabelNeverFallsInHoleAndBoundaryRetainsBothRings() throws Exception {
        Geometry source = reader.read("POLYGON ((0 0, 12 0, 12 12, 0 12, 0 0),"
                + "(3 3, 3 9, 9 9, 9 3, 3 3))");
        Geometry point = MvtGeometryTransform.transform(source, MvtGeometryMode.LABEL_POINT);
        Geometry boundary = MvtGeometryTransform.transform(source, MvtGeometryMode.BOUNDARY);
        Assert.assertTrue(source.contains(point));
        Assert.assertEquals(1, point.getNumGeometries());
        Assert.assertEquals(1, boundary.getDimension());
        Assert.assertEquals(2, boundary.getNumGeometries());
        Assert.assertEquals(72, boundary.getLength(), 0);
        Assert.assertEquals(5, source.getBoundary().getGeometryN(0).getNumPoints());
    }

    @Test
    public void multiPolygonProducesExactlyOneInteriorPointPerRecord() throws Exception {
        Geometry source = reader.read("MULTIPOLYGON (((0 0, 2 0, 2 2, 0 2, 0 0)),"
                + "((10 10, 20 10, 20 20, 10 20, 10 10)))");
        Geometry point = MvtGeometryTransform.transform(source, MvtGeometryMode.LABEL_POINT);
        Assert.assertTrue(point instanceof Point);
        Assert.assertTrue(source.contains(point));
        Assert.assertEquals(1, point.getNumGeometries());
    }

    @Test
    public void lineMidpointUsesLengthRatherThanVerticesOrCentroid() throws Exception {
        Geometry line = reader.read("LINESTRING (0 0, 9 0, 9 1)");
        Coordinate coordinate = MvtGeometryTransform.transform(line, MvtGeometryMode.LABEL_POINT).getCoordinate();
        Assert.assertEquals(5, coordinate.x, 1E-12);
        Assert.assertEquals(0, coordinate.y, 1E-12);
    }

    @Test
    public void longestNonemptyMultilineUsesFirstInputSegmentWhenLengthsTie() throws Exception {
        Geometry line = reader.read("MULTILINESTRING (EMPTY, (0 0, 10 0), (50 20, 60 20), (0 90, 1 90))");
        Coordinate coordinate = MvtGeometryTransform.transform(line, MvtGeometryMode.LABEL_POINT).getCoordinate();
        Assert.assertEquals(5, coordinate.x, 0);
        Assert.assertEquals(0, coordinate.y, 0);
        Geometry longer = reader.read("MULTILINESTRING ((0 0, 1 0), (10 20, 10 40))");
        Assert.assertEquals(30, MvtGeometryTransform.transform(longer, MvtGeometryMode.LABEL_POINT)
                .getCoordinate().y, 0);
    }

    @Test
    public void pointAndMultipointHaveDeterministicCoordinates() throws Exception {
        Geometry point = reader.read("POINT (113.25 30.75)");
        Assert.assertTrue(point.equalsExact(MvtGeometryTransform.transform(point, MvtGeometryMode.LABEL_POINT)));
        Geometry multi = reader.read("MULTIPOINT ((5 1), (-2 8), (-2 3), (9 0))");
        Geometry reordered = reader.read("MULTIPOINT ((9 0), (-2 3), (5 1), (-2 8))");
        Geometry label = MvtGeometryTransform.transform(multi, MvtGeometryMode.LABEL_POINT);
        Assert.assertEquals(-2, label.getCoordinate().x, 0);
        Assert.assertEquals(3, label.getCoordinate().y, 0);
        Assert.assertTrue(label.equalsExact(MvtGeometryTransform.transform(reordered, MvtGeometryMode.LABEL_POINT)));
    }

    @Test
    public void boundaryOfNonPolygonKeepsDocumentedJtsSemantics() throws Exception {
        Assert.assertNull(MvtGeometryTransform.transform(reader.read("POINT (1 2)"), MvtGeometryMode.BOUNDARY));
        Assert.assertNull(MvtGeometryTransform.transform(reader.read("MULTIPOINT ((1 2),(3 4))"),
                MvtGeometryMode.BOUNDARY));
        Geometry endpoints = MvtGeometryTransform.transform(reader.read("LINESTRING (0 0, 10 0)"),
                MvtGeometryMode.BOUNDARY);
        Assert.assertEquals(0, endpoints.getDimension());
        Assert.assertEquals(2, endpoints.getNumGeometries());
        Geometry sharedEndpoint = MvtGeometryTransform.transform(
                reader.read("MULTILINESTRING ((0 0, 10 0),(10 0,20 0))"), MvtGeometryMode.BOUNDARY);
        Assert.assertEquals(2, sharedEndpoint.getNumGeometries());
        Assert.assertFalse(sharedEndpoint.intersects(reader.read("POINT (10 0)")));
    }

    @Test
    public void nullAndEmptyAreSkippedForAllModes() throws Exception {
        for (MvtGeometryMode mode : MvtGeometryMode.values()) {
            Assert.assertNull(MvtGeometryTransform.transform(null, mode));
            Assert.assertNull(MvtGeometryTransform.transform(reader.read("POLYGON EMPTY"), mode));
            Assert.assertNull(MvtGeometryTransform.transform(reader.read("GEOMETRYCOLLECTION EMPTY"), mode));
        }
    }

    @Test
    public void invalidAndUnsupportedDerivedGeometryFailWithModeAndReason() throws Exception {
        Geometry invalid = reader.read("POLYGON ((0 0, 8 8, 0 8, 8 0, 0 0))");
        assertFailure(invalid, MvtGeometryMode.LABEL_POINT, "无效");
        assertFailure(invalid, MvtGeometryMode.BOUNDARY, "无效");
        Geometry collection = reader.read("GEOMETRYCOLLECTION (POINT (1 2), LINESTRING (0 0,1 1))");
        assertFailure(collection, MvtGeometryMode.LABEL_POINT, "GeometryCollection");
        assertFailure(collection, MvtGeometryMode.BOUNDARY, "GeometryCollection");
        Geometry nonfinite = new GeometryFactory().createPoint(new Coordinate(Double.POSITIVE_INFINITY, 0));
        assertFailure(nonfinite, MvtGeometryMode.LABEL_POINT, "有限");
        Assert.assertTrue(invalid.equalsExact(MvtGeometryTransform.transform(invalid, MvtGeometryMode.ORIGINAL)));
    }

    @Test
    public void concurrentModesNeverChangeSharedInputGeometry() throws Exception {
        final Geometry source = reader.read("POLYGON ((0 0, 12 0, 12 12, 0 12, 0 0),"
                + "(3 3, 3 9, 9 9, 9 3, 3 3))");
        final byte[] original = new WKBWriter().write(source);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> work = new ArrayList<>();
            for (int i = 0; i < 120; i++) {
                final MvtGeometryMode mode = MvtGeometryMode.values()[i % MvtGeometryMode.values().length];
                work.add(() -> {
                    Geometry result = MvtGeometryTransform.transform(source, mode);
                    Assert.assertNotSame(source, result);
                    return result.getDimension();
                });
            }
            List<Future<Integer>> results = pool.invokeAll(work);
            for (int i = 0; i < results.size(); i++) {
                MvtGeometryMode mode = MvtGeometryMode.values()[i % MvtGeometryMode.values().length];
                Assert.assertEquals(mode == MvtGeometryMode.ORIGINAL ? 2
                        : mode == MvtGeometryMode.BOUNDARY ? 1 : 0, results.get(i).get().intValue());
            }
        } finally {
            pool.shutdownNow();
        }
        Assert.assertArrayEquals(original, new WKBWriter().write(source));
    }

    @Test
    public void modeParsingUsesNamesAndRejectsUnknownNames() {
        Assert.assertEquals(MvtGeometryMode.ORIGINAL, MvtGeometryMode.parse(null));
        Assert.assertEquals(MvtGeometryMode.ORIGINAL, MvtGeometryMode.parse(" "));
        Assert.assertEquals(MvtGeometryMode.LABEL_POINT, MvtGeometryMode.parse("LABEL_POINT"));
        try {
            MvtGeometryMode.parse("label_point");
            Assert.fail("未知模式不能回落到 ORIGINAL");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("未知"));
        }
    }

    @Test
    public void businessIdentityNeverUsesTemporaryOrLossyNumericIds() {
        Assert.assertEquals(Long.valueOf(42), MvtFeatureIdentity.numericId(42L));
        Assert.assertEquals(Long.valueOf(MvtFeatureIdentity.MAX_SAFE_INTEGER),
                MvtFeatureIdentity.numericId(MvtFeatureIdentity.MAX_SAFE_INTEGER));
        Assert.assertNull(MvtFeatureIdentity.numericId("42"));
        Assert.assertNull(MvtFeatureIdentity.numericId(-1));
        Assert.assertNull(MvtFeatureIdentity.numericId(1.5));
        Assert.assertNull(MvtFeatureIdentity.numericId(Long.MAX_VALUE));
        Assert.assertNull(MvtFeatureIdentity.numericId(new BigInteger("18446744073709551616")));
        Assert.assertEquals("9223372036854775807", MvtFeatureIdentity.attributeId(Long.MAX_VALUE));
        Assert.assertEquals("18446744073709551616",
                MvtFeatureIdentity.attributeId(new BigInteger("18446744073709551616")));
        Assert.assertEquals("业务-42", MvtFeatureIdentity.attributeId("业务-42"));
    }

    @Test
    public void pointOwnershipUsesHalfOpenTilesAndClosesOnlyOuterWorldEdges() throws Exception {
        Geometry center = reader.read("POINT (0 0)");
        Assert.assertTrue(MvtLabelPointOwnership.owns(center, new Envelope(0, 10, -10, 0), 3857));
        Assert.assertFalse(MvtLabelPointOwnership.owns(center, new Envelope(-10, 0, -10, 0), 3857));
        Assert.assertFalse(MvtLabelPointOwnership.owns(center, new Envelope(0, 10, 0, 10), 3857));
        Assert.assertFalse(MvtLabelPointOwnership.owns(center, new Envelope(-10, 0, 0, 10), 3857));
        double edge = Math.PI * 6378137.0;
        Geometry mercatorCorner = new GeometryFactory().createPoint(new Coordinate(edge, -edge));
        Assert.assertTrue(MvtLabelPointOwnership.owns(mercatorCorner,
                new Envelope(edge / 2, edge, -edge, -edge / 2), 3857));
        Geometry geographicCorner = reader.read("POINT (180 -90)");
        Assert.assertTrue(MvtLabelPointOwnership.owns(geographicCorner,
                new Envelope(157.5, 180, -90, -67.5), 4490));
        Assert.assertFalse(MvtLabelPointOwnership.owns(geographicCorner,
                new Envelope(135, 157.5, -90, -67.5), 4490));
    }

    private static void assertFailure(Geometry source, MvtGeometryMode mode, String reason) {
        try {
            MvtGeometryTransform.transform(source, mode);
            Assert.fail("应拒绝 " + mode);
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains(mode.name()));
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains(reason));
        }
    }
}
