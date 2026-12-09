package cn.geoair.map.dynamic.mvt.tools.decode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

/** 手工构造协议边界，不依赖本次读取器实现生成测试正文。 */
final class MvtTestFixtures {
    private MvtTestFixtures() {}

    static byte[] concat(byte[]... items) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(byte[] item:items)out.write(item);
        return out.toByteArray();
    }

    static byte[] varint(long value) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        while((value&~127L)!=0){out.write((int)(value&127)|128);value>>>=7;}
        out.write((int)value);return out.toByteArray();
    }

    static byte[] number(long field,long value) throws IOException {return concat(varint(field<<3),varint(value));}

    static byte[] message(long field,byte[] value) throws IOException {
        return concat(varint((field<<3)|2),varint(value.length),value);
    }

    static byte[] string(long field,String value) throws IOException {return message(field,value.getBytes(StandardCharsets.UTF_8));}

    static byte[] geometry(long... commands) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(long command:commands)out.write(varint(command));
        return message(4,out.toByteArray());
    }

    static byte[] point() throws IOException {return concat(number(3,1),geometry(9,20,40));}

    static byte[] taggedPoint(long key,long value) throws IOException {
        return concat(message(2,concat(varint(key),varint(value))),point());
    }

    static byte[] layer(String name,byte[]... content) throws IOException {
        return concat(number(15,2),string(1,name),concat(content));
    }

    static byte[] tile(byte[]... layers) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(byte[] layer:layers)out.write(message(3,layer));
        return out.toByteArray();
    }

    static byte[] namedPointTile() throws IOException {
        return tile(layer("原始图层",message(2,taggedPoint(0,0)),string(3,"名称"),message(4,string(1,"测试地物")),number(5,4096)));
    }

    static byte[] gzip(byte[] bytes) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream gzip=new GZIPOutputStream(out)){gzip.write(bytes);}
        return out.toByteArray();
    }
}
