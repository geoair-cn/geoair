package cn.geoair.map.dynamic.mvt.tools.decode;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.*;
import static org.junit.Assert.*;

/** 验证每项资源限制的边界和配置快照，避免只测试默认成功路径。 */
public class MvtReadLimitsTest {
    @Test public void nullInputAndInputByteLimitAreRejected() throws Exception {
        assertThrows(IOException.class,()->new MvtMetadataReader().read(null));
        byte[] bytes=namedPointTile();MvtReadLimits limits=new MvtReadLimits();limits.setMaxMvtBytes(bytes.length);
        assertEquals(bytes.length,new MvtMetadataReader(limits).read(bytes).getDecodedBytes());
        limits.setMaxMvtBytes(bytes.length-1);assertThrows(IOException.class,()->new MvtMetadataReader(limits).read(bytes));
    }

    @Test public void gzipExpansionIsLimitedSeparatelyFromItsCompressedInput() throws Exception {
        char[] repeated=new char[8192];Arrays.fill(repeated,'a');byte[] plain=tile(layer(new String(repeated)));byte[] zipped=gzip(plain);
        MvtReadLimits limits=new MvtReadLimits();limits.setMaxMvtBytes(1024);assertTrue(zipped.length<1024);
        assertThrows(IOException.class,()->new MvtMetadataReader(limits).read(zipped));
        assertArrayEquals(plain,MvtMetadataReader.decodeGzip(zipped,plain.length));
        assertThrows(IOException.class,()->MvtMetadataReader.decodeGzip(zipped,plain.length-1));
        assertThrows(IOException.class,()->MvtMetadataReader.decodeGzip(zipped,0));
        assertThrows(IOException.class,()->MvtMetadataReader.decodeGzip(null,1024));
    }

    @Test public void layerCountAllowsTheExactLimit() throws Exception {
        MvtReadLimits limits=new MvtReadLimits();limits.setMaxLayers(2);
        assertEquals(2,new MvtMetadataReader(limits).read(tile(layer("a"),layer("b"))).getLayers().size());
        assertThrows(IOException.class,()->new MvtMetadataReader(limits).read(tile(layer("a"),layer("b"),layer("c"))));
    }

    @Test public void keyAndValueDictionariesAreLimitedEvenWhenUnused() throws Exception {
        MvtReadLimits limits=new MvtReadLimits();limits.setMaxFieldsPerLayer(1);limits.setMaxValuesPerLayer(1);
        byte[] exactly=tile(layer("a",string(3,"key"),message(4,string(1,"value"))));
        assertTrue(new MvtMetadataReader(limits).read(exactly).isEmpty());
        assertThrows(IOException.class,()->new MvtMetadataReader(limits).read(tile(layer("a",string(3,"a"),string(3,"b")))));
        assertThrows(IOException.class,()->new MvtMetadataReader(limits).read(tile(layer("a",message(4,number(4,1)),message(4,number(4,2))))));
    }

    @Test public void featureCountAllowsTheExactPerLayerLimit() throws Exception {
        MvtReadLimits limits=new MvtReadLimits();limits.setMaxFeaturesPerLayer(1);
        assertEquals(1L,new MvtMetadataReader(limits).read(tile(layer("a",message(2,point())))).getLayers().get(0).getFeatureCount());
        assertThrows(IOException.class,()->new MvtMetadataReader(limits).read(tile(layer("a",message(2,point()),message(2,point())))));
        assertEquals(2,new MvtMetadataReader(limits).read(tile(layer("a",message(2,point())),layer("b",message(2,point())))).getLayers().size());
    }

    @Test public void readerCopiesTheLimitsBeforeTheCallerCanChangeThem() throws Exception {
        MvtReadLimits limits=new MvtReadLimits();limits.setMaxLayers(1);MvtMetadataReader frozen=new MvtMetadataReader(limits);
        limits.setMaxLayers(2);byte[] two=tile(layer("a"),layer("b"));
        assertThrows(IOException.class,()->frozen.read(two));assertEquals(2,new MvtMetadataReader(limits).read(two).getLayers().size());
        limits.setMaxLayers(0);assertEquals(1,frozen.read(tile(layer("a"))).getLayers().size());
    }

    @Test public void everyResourceLimitMustBePositive() {
        List<Consumer<MvtReadLimits>> invalid=Arrays.asList(value->value.setMaxMvtBytes(0),value->value.setMaxLayers(0),
                value->value.setMaxFieldsPerLayer(-1),value->value.setMaxValuesPerLayer(0),value->value.setMaxFeaturesPerLayer(0));
        for(Consumer<MvtReadLimits> change:invalid) {
            MvtReadLimits limits=new MvtReadLimits();change.accept(limits);
            assertThrows(IllegalArgumentException.class,()->new MvtMetadataReader(limits));
        }
        assertThrows(IllegalArgumentException.class,()->new MvtMetadataReader(null));
    }
}
