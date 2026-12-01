package cn.geoair.map.dynamic.mvt.tools.decode;

import cn.geoair.map.dynamic.mvt.tools.model.MvtLayerMetadata;
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import org.junit.Test;
import vector_tile.VectorTile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.*;
import static org.junit.Assert.*;

/** 公开读取API的正常数据、类型语义、gzip及并发回归。 */
public class MvtMetadataReaderTest {
    @Test public void readsOriginalUnicodeNamesAndDictionariesAfterFeatures() throws Exception {
        byte[] bytes=namedPointTile();MvtTileMetadata result=new MvtMetadataReader().read(bytes);
        assertFalse(result.isEmpty());assertFalse(result.isGzip());assertEquals(bytes.length,result.getDecodedBytes());
        assertEquals(1,result.getLayers().size());MvtLayerMetadata layer=result.getLayers().get(0);
        assertEquals("原始图层",layer.getName());assertEquals(2,layer.getVersion());assertEquals(4096,layer.getExtent());
        assertEquals(1L,layer.getFeatureCount());assertEquals("String",layer.getFields().get("名称"));
        assertEquals(Collections.singleton("Point"),layer.getGeometryTypes());
    }

    @Test public void zeroByteMvtAndLayersWithoutFeaturesHaveDistinctMetadata() throws Exception {
        MvtTileMetadata empty=new MvtMetadataReader().read(new byte[0]);
        assertTrue(empty.isEmpty());assertTrue(empty.getLayers().isEmpty());assertEquals(0,empty.getDecodedBytes());
        byte[] minimal={26,5,10,1,97,120,2};MvtTileMetadata layer=new MvtMetadataReader().read(minimal);
        assertTrue(layer.isEmpty());assertEquals("a",layer.getLayers().get(0).getName());
        assertEquals(0L,layer.getLayers().get(0).getFeatureCount());assertEquals(4096,layer.getLayers().get(0).getExtent());
    }

    @Test public void readsMultipleLayersAndAllGeometryTypeNames() throws Exception {
        byte[] line=concat(number(3,2),geometry(9,2,2,10,4,6));
        byte[] polygon=concat(number(3,3),geometry(9,2,2,18,4,0,0,4,15));
        byte[] bytes=tile(layer("points",message(2,point())),layer("lines",message(2,line)),layer("polygons",message(2,polygon)));
        MvtTileMetadata result=new MvtMetadataReader().read(bytes);
        assertEquals(3,result.getLayers().size());assertFalse(result.isEmpty());
        assertEquals(Collections.singleton("LineString"),result.getLayers().get(1).getGeometryTypes());
        assertEquals(Collections.singleton("Polygon"),result.getLayers().get(2).getGeometryTypes());
    }

    @Test public void gzipIsDetectedWithoutChangingTheCallerBytes() throws Exception {
        byte[] plain=namedPointTile();byte[] compressed=gzip(plain);byte[] original=compressed.clone();
        MvtTileMetadata result=new MvtMetadataReader().read(compressed);
        assertTrue(result.isGzip());assertEquals(plain.length,result.getDecodedBytes());assertArrayEquals(original,compressed);
        assertTrue(MvtMetadataReader.isGzip(compressed));assertFalse(MvtMetadataReader.isGzip(plain));
        assertFalse(MvtMetadataReader.isGzip(null));assertFalse(MvtMetadataReader.isGzip(new byte[]{31}));
        assertArrayEquals(plain,MvtMetadataReader.decodeGzip(compressed,plain.length));
        assertTrue(new MvtMetadataReader().read(gzip(new byte[0])).isEmpty());
    }

    @Test public void rejectsTruncatedGzipAndItsChecksumMismatch() throws Exception {
        byte[] compressed=gzip(namedPointTile());byte[] damaged=compressed.clone();damaged[damaged.length-5]^=1;
        assertThrows(IOException.class,()->new MvtMetadataReader().read(damaged));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(Arrays.copyOf(compressed,compressed.length-3)));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(new byte[]{31,(byte)139}));
    }

    @Test public void observesStringNumberBooleanUnknownAndMixedFields() throws Exception {
        byte[] fields=concat(string(3,"name"),string(3,"number"),string(3,"enabled"),string(3,"unused"));
        byte[] values=concat(message(4,string(1,"a")),message(4,number(4,42)),message(4,number(7,1)));
        byte[] first=concat(message(2,new byte[]{0,0,1,1,2,2}),point());
        byte[] second=taggedPoint(0,1);
        MvtLayerMetadata result=new MvtMetadataReader().read(tile(layer("fields",message(2,first),message(2,second),fields,values))).getLayers().get(0);
        assertEquals("Mixed",result.getFields().get("name"));assertEquals("Number",result.getFields().get("number"));
        assertEquals("Boolean",result.getFields().get("enabled"));assertEquals("Unknown",result.getFields().get("unused"));
        assertEquals(2L,result.getFeatureCount());
    }

    @Test public void dictionaryValueWithSeveralObservedTypesIsMixed() throws Exception {
        byte[] value=concat(string(1,"text"),number(7,1));
        byte[] bytes=tile(layer("mixed",message(2,taggedPoint(0,0)),string(3,"value"),message(4,value)));
        assertEquals("Mixed",new MvtMetadataReader().read(bytes).getLayers().get(0).getFields().get("value"));
    }

    @Test public void repeatedPackedAndUnpackedTagsCanCrossFieldBoundaries() throws Exception {
        byte[] feature=concat(message(2,new byte[]{0}),number(2,0),point());
        byte[] bytes=tile(layer("tags",message(2,feature),string(3,"name"),message(4,string(1,"x"))));
        assertEquals("String",new MvtMetadataReader().read(bytes).getLayers().get(0).getFields().get("name"));
    }

    @Test public void repeatedPackedAndUnpackedGeometryCanCrossFieldBoundaries() throws Exception {
        byte[] feature=concat(number(3,1),message(4,new byte[]{9}),number(4,20),message(4,new byte[]{40}));
        MvtTileMetadata metadata=new MvtMetadataReader().read(tile(layer("split",message(2,feature))));
        assertEquals(1L,metadata.getLayers().get(0).getFeatureCount());assertFalse(metadata.isEmpty());
    }

    @Test public void readsBytesProducedByTheExistingProtobufSchema() throws Exception {
        VectorTile.Tile.Feature feature=VectorTile.Tile.Feature.newBuilder().setId(Long.MAX_VALUE)
                .setType(VectorTile.Tile.GeomType.POINT).addTags(0).addTags(0).addGeometry(9).addGeometry(20).addGeometry(40).build();
        VectorTile.Tile.Layer layer=VectorTile.Tile.Layer.newBuilder().setVersion(2).setName("schema_layer")
                .setExtent(8192).addFeatures(feature).addKeys("name").addValues(VectorTile.Tile.Value.newBuilder().setStringValue("value").build()).build();
        byte[] bytes=VectorTile.Tile.newBuilder().addLayers(layer).build().toByteArray();
        MvtLayerMetadata metadata=new MvtMetadataReader().read(bytes).getLayers().get(0);
        assertEquals("schema_layer",metadata.getName());assertEquals(8192,metadata.getExtent());
        assertEquals("String",metadata.getFields().get("name"));assertEquals(1L,metadata.getFeatureCount());
    }

    @Test public void repeatedReadsDoNotShareMutableResultCollections() throws Exception {
        MvtMetadataReader reader=new MvtMetadataReader();byte[] bytes=namedPointTile();
        MvtTileMetadata first=reader.read(bytes);first.getLayers().get(0).getFields().clear();first.getLayers().clear();
        MvtTileMetadata second=reader.read(bytes);assertEquals(1,second.getLayers().size());
        assertEquals("String",second.getLayers().get(0).getFields().get("名称"));
    }

    @Test public void theSameReaderCanBeUsedConcurrently() throws Exception {
        MvtMetadataReader reader=new MvtMetadataReader();byte[] plain=namedPointTile();byte[] zipped=gzip(plain);
        ExecutorService workers=Executors.newFixedThreadPool(4);
        try {
            List<Callable<Boolean>> tasks=new ArrayList<>();
            for(int task=0;task<12;task++)tasks.add(()->{
                for(int iteration=0;iteration<20;iteration++) {
                    MvtTileMetadata result=reader.read(iteration%2==0?plain:zipped);
                    if(result.getLayers().size()!=1||!"原始图层".equals(result.getLayers().get(0).getName()))return false;
                }
                return true;
            });
            for(Future<Boolean> result:workers.invokeAll(tasks))assertTrue(result.get());
        } finally {workers.shutdownNow();}
    }

    @Test public void interruptedGzipDecodeStopsAndPreservesTheInterruptFlag() throws Exception {
        byte[] zipped=gzip(namedPointTile());Thread.currentThread().interrupt();
        try {assertThrows(IOException.class,()->new MvtMetadataReader().read(zipped));assertTrue(Thread.currentThread().isInterrupted());}
        finally {Thread.interrupted();}
    }
}
