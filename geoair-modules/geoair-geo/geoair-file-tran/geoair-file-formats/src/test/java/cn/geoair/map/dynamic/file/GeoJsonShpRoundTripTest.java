package cn.geoair.map.dynamic.file;

import cn.geoair.map.dynamic.file.core.enums.TranStatus;
import cn.geoair.map.dynamic.file.core.read.GeoFileReader;
import cn.geoair.map.dynamic.file.core.tran.GeoFileTranImpl;
import cn.geoair.map.dynamic.file.core.tran.model.TranContext;
import cn.geoair.map.dynamic.file.core.tran.model.TranResult;
import cn.geoair.map.dynamic.file.core.write.GeoFileWriter;
import cn.geoair.map.dynamic.file.core.write.config.WriteConfig;
import cn.geoair.map.dynamic.file.geojson.GeoJsonGeoFileReader;
import cn.geoair.map.dynamic.file.geojson.GeoJsonGeoFileWriter;
import cn.geoair.map.dynamic.file.geojson.GeoJsonLinkInfo;
import cn.geoair.map.dynamic.file.geojson.geotools.GirGeoJSONReader;
import cn.geoair.map.dynamic.file.shp.ShpGeoFileReader;
import cn.geoair.map.dynamic.file.shp.ShpGeoFileWriter;
import cn.geoair.map.dynamic.file.shp.ShpLinkInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Geometry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeoJsonShpRoundTripTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void preservesCoordinatesAndUtf8AttributesAcrossFormats() throws Exception {
        Path source = temporaryDirectory.resolve("source.geojson");
        Path shape = temporaryDirectory.resolve("points.shp");
        Path output = temporaryDirectory.resolve("output.geojson");
        Files.write(source, ("{\"type\":\"FeatureCollection\",\"features\":[{"
                + "\"type\":\"Feature\",\"properties\":{\"label\":\"塔城\"},"
                + "\"geometry\":{\"type\":\"Point\",\"coordinates\":[120.25,30.5]}}]}")
                .getBytes(StandardCharsets.UTF_8));

        GeoJsonGeoFileReader input = new GeoJsonGeoFileReader();
        input.setLinkInfo(new GeoJsonLinkInfo().setGeoJsonFilePath(source.toString()));
        ShpLinkInfo shapeLink = new ShpLinkInfo().setShpFilePath(shape.toString()).setCharset("UTF-8");
        ShpGeoFileWriter shapeWriter = new ShpGeoFileWriter();
        shapeWriter.setLinkInfo(shapeLink);
        shapeWriter.setWriteConfig(new WriteConfig().setOutPutSrid(4326));
        transform(input, shapeWriter);
        assertTrue(Files.isRegularFile(temporaryDirectory.resolve("points.prj")));
        assertTrue(Files.isRegularFile(temporaryDirectory.resolve("points.dbf")));

        ShpGeoFileReader shapeReader = new ShpGeoFileReader();
        shapeReader.setLinkInfo(shapeLink);
        GeoJsonGeoFileWriter outputWriter = new GeoJsonGeoFileWriter();
        outputWriter.setLinkInfo(new GeoJsonLinkInfo().setGeoJsonFilePath(output.toString()));
        outputWriter.setWriteConfig(new WriteConfig().setOutPutSrid(4326));
        transform(shapeReader, outputWriter);

        String json = new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
        try (SimpleFeatureIterator features = GirGeoJSONReader.parseFeatureCollection(json).features()) {
            assertTrue(features.hasNext());
            SimpleFeature feature = features.next();
            assertEquals("塔城", feature.getAttribute("label"));
            Geometry geometry = (Geometry) feature.getDefaultGeometry();
            assertEquals(120.25, geometry.getCoordinate().x, 1e-9);
            assertEquals(30.5, geometry.getCoordinate().y, 1e-9);
            assertFalse(features.hasNext());
        }
    }

    private void transform(GeoFileReader reader, GeoFileWriter writer) {
        TranResult result = new GeoFileTranImpl().transform(reader, writer, new TranContext().setSkipErrorRecord(false));
        assertEquals(TranStatus.SUCCESS, result.getStatus(), () -> result.getExceptions().toString());
    }
}
