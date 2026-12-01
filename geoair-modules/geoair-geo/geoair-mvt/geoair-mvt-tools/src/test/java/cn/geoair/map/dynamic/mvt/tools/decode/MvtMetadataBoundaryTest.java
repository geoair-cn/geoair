package cn.geoair.map.dynamic.mvt.tools.decode;

import cn.geoair.map.dynamic.mvt.tools.model.MvtLayerMetadata;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;

import static cn.geoair.map.dynamic.mvt.tools.decode.MvtTestFixtures.*;
import static org.junit.Assert.*;

/** protobuf消息、字典和几何的失败边界，拒绝损坏正文而非抛出数组越界。 */
public class MvtMetadataBoundaryTest {
    @Test public void rejectsOtherProtobufWithoutMvtLayers() throws Exception {
        byte[] other=string(1,"OSMHeader");
        assertThrows(IOException.class,()->new MvtMetadataReader().read(other));
    }

    @Test public void everyTruncatedPrefixOfALayerFailsWithinItsDeclaredBoundary() throws Exception {
        byte[] full=namedPointTile();
        for(int length=1;length<full.length;length++) {
            byte[] prefix=Arrays.copyOf(full,length);
            assertThrows("截断位置="+length,IOException.class,()->new MvtMetadataReader().read(prefix));
        }
    }

    @Test public void rejectsZeroTagsOversizedTagsAndInvalidVarints() throws Exception {
        byte[][] cases={new byte[]{0},new byte[]{2,0},new byte[]{(byte)128},
                new byte[]{(byte)128,(byte)128,(byte)128,(byte)128,(byte)128,(byte)128,(byte)128,(byte)128,(byte)128,2},varint(1L<<32)};
        for(byte[] bytes:cases)assertThrows(IOException.class,()->new MvtMetadataReader().read(bytes));
    }

    @Test public void rejectsInvalidMessageLengthsAndUnsupportedWireTypes() throws Exception {
        assertThrows(IOException.class,()->new MvtMetadataReader().read(new byte[]{26,100,1}));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(concat(number(15,2),new byte[]{10,100,1}))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(concat(new byte[]{26},varint(-1))));
        for(int wire:new int[]{3,4,6,7}) {
            byte[] bytes=varint((10L<<3)|wire);
            assertThrows(IOException.class,()->new MvtMetadataReader().read(bytes));
        }
    }

    @Test public void skipsUnknownFieldsOfEverySupportedWireTypeIncludingUnsignedTagBoundary() throws Exception {
        byte[] unknown=concat(number(20,-1L),message(21,new byte[]{1,2,3}),
                varint((22L<<3)|1),new byte[8],varint((536870911L<<3)|5),new byte[4]);
        byte[] bytes=concat(unknown,namedPointTile());
        assertEquals("原始图层",new MvtMetadataReader().read(bytes).getLayers().get(0).getName());
    }

    @Test public void layerNameVersionAndExtentMustBeValid() throws Exception {
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(string(1,"missing_version"))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(number(15,2))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer(""))));
        for(long invalid:new long[]{0,3,2147483648L}) {
            byte[] bytes=tile(concat(string(1,"layer"),number(15,invalid)));
            assertThrows(IOException.class,()->new MvtMetadataReader().read(bytes));
        }
        for(long invalid:new long[]{0,2147483648L}) {
            byte[] bytes=tile(layer("layer",number(5,invalid)));
            assertThrows(IOException.class,()->new MvtMetadataReader().read(bytes));
        }
        MvtLayerMetadata versionOne=new MvtMetadataReader().read(tile(concat(string(1,"legacy"),number(15,1)))).getLayers().get(0);
        assertEquals(1,versionOne.getVersion());assertEquals(4096,versionOne.getExtent());
    }

    @Test public void rejectsDuplicateLayersAndWrongKnownFieldWireTypes() throws Exception {
        byte[] duplicate=tile(layer("same"),layer("same"));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(duplicate));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(number(3,1)));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(concat(number(1,1),number(15,2)))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",string(5,"bad_extent")))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(4,number(1,1))))));
    }

    @Test public void namesKeysAndStringValuesRequireStrictUtf8() throws Exception {
        byte[] invalid={(byte)0xc3,0x28};
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(concat(number(15,2),message(1,invalid)))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(3,invalid)))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(4,message(1,invalid))))));
    }

    @Test public void tagsMustBePairedAndReferToExistingDictionaryEntries() throws Exception {
        byte[] dictionary=concat(string(3,"name"),message(4,string(1,"value")));
        byte[][] tags={new byte[]{0},new byte[]{1,0},new byte[]{0,1},concat(varint(-1),varint(0))};
        for(byte[] indices:tags) {
            byte[] feature=concat(message(2,indices),point());byte[] bytes=tile(layer("a",message(2,feature),dictionary));
            assertThrows(IOException.class,()->new MvtMetadataReader().read(bytes));
        }
        byte[] noDictionary=tile(layer("a",message(2,taggedPoint(0,0))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(noDictionary));
    }

    @Test public void geometryCommandsMustHaveKnownIdsCountsAndCompleteParameters() throws Exception {
        long[][] invalid={{0},{11},{10,2,2},{15},{9,2},{9,2,2,23},{9,2,4294967296L}};
        for(long[] commands:invalid) {
            byte[] bytes=tile(layer("a",message(2,concat(number(3,1),geometry(commands)))));
            assertThrows(IOException.class,()->new MvtMetadataReader().read(bytes));
        }
    }

    @Test public void rejectsUnknownGeometryTypesAndWrongFeatureWireTypes() throws Exception {
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(2,number(3,4))))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(2,string(3,"wrong"))))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(2,concat(varint(33),new byte[8]))))));
        assertThrows(IOException.class,()->new MvtMetadataReader().read(tile(layer("a",message(2,concat(varint(17),new byte[8]))))));
    }

    @Test public void fixedFloatDoubleAndSignedValuesAreReportedAsNumbers() throws Exception {
        byte[] values=concat(message(4,concat(varint(21),new byte[4])),message(4,concat(varint(25),new byte[8])),
                message(4,number(5,-1)),message(4,number(6,3)));
        byte[] keys=concat(string(3,"float"),string(3,"double"),string(3,"int"),string(3,"sint"));
        byte[] feature=concat(message(2,new byte[]{0,0,1,1,2,2,3,3}),point());
        MvtLayerMetadata layer=new MvtMetadataReader().read(tile(layer("numbers",message(2,feature),keys,values))).getLayers().get(0);
        for(String field:new String[]{"float","double","int","sint"})assertEquals("Number",layer.getFields().get(field));
    }

    @Test public void cursorConstructorRejectsInvalidSlicesBeforeAccessingBytes() {
        assertThrows(IllegalArgumentException.class,()->new MvtProtoCursor(new byte[1],-1,1));
        assertThrows(IllegalArgumentException.class,()->new MvtProtoCursor(new byte[1],0,2));
        assertThrows(IllegalArgumentException.class,()->new MvtProtoCursor(new byte[1],Integer.MAX_VALUE,1));
    }
}
