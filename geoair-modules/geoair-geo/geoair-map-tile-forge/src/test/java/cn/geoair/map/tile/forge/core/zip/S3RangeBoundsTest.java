package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.tile.forge.core.s3.S3ClientGetter;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.GetObjectRequest;
import com.amazonaws.services.s3.model.S3Object;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.ProtocolException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.Assert.*;

/** S3响应即使忽略Range也不能收集整包，同时保留合法短读续传和原IO重试。 */
public class S3RangeBoundsTest {
    private S3ClientGetter previous;
    private final AtomicInteger requests=new AtomicInteger();
    private final AtomicInteger consumed=new AtomicInteger();
    private final List<long[]> requestedRanges=new ArrayList<>();

    @Before public void rememberClient(){previous=S3CompressionHandler.s3ClientGetter;}
    @After public void restoreClient(){S3CompressionHandler.s3ClientGetter=previous;}

    private S3CompressionHandler handler(Function<long[],InputStream> response) {
        AmazonS3 client=(AmazonS3)Proxy.newProxyInstance(AmazonS3.class.getClassLoader(),new Class<?>[]{AmazonS3.class},(proxy,method,args)->{
            if(!"getObject".equals(method.getName()))throw new UnsupportedOperationException(method.getName());
            GetObjectRequest request=(GetObjectRequest)args[0];long[] range=request.getRange();
            assertNotNull("不允许无Range下载",range);requestedRanges.add(range.clone());requests.incrementAndGet();
            S3Object object=new S3Object();object.setObjectContent(response.apply(range));return object;
        });
        S3CompressionHandler.s3ClientGetter=new ZipTestS3ClientGetter(client);return new S3CompressionHandler();
    }

    private InputStream counted(byte[] bytes) {
        return new ByteArrayInputStream(bytes) {
            @Override public synchronized int read(byte[] target,int offset,int length) {
                int count=super.read(target,offset,length);if(count>0)consumed.addAndGet(count);return count;
            }
            @Override public synchronized int read() {
                int value=super.read();if(value>=0)consumed.incrementAndGet();return value;
            }
        };
    }

    @Test public void ignoredRangeStopsAfterTheRequestedBytesAndOneProbeWithoutRetry() {
        byte[] entireArchive=new byte[1024*1024];S3CompressionHandler handler=handler(range->counted(entireArchive));
        assertThrows(ProtocolException.class,()->handler.readRange("source.zip",100,131));
        assertEquals("超长响应不应重试或读取整包",1,requests.get());
        assertEquals("只累计32字节，另用1字节确认超长",33,consumed.get());
    }

    @Test public void exactRangeResponseDoesNotRequireAnExtraPayloadByte() throws Exception {
        byte[] payload={1,2,3,4};S3CompressionHandler handler=handler(range->counted(payload));
        assertArrayEquals(payload,handler.readRange("source.zip",10,13));assertEquals(1,requests.get());assertEquals(4,consumed.get());
    }

    @Test public void aCompleteShortResponseContinuesAtItsActualEnd() throws Exception {
        byte[] payload=new byte[16];for(int i=0;i<payload.length;i++)payload[i]=(byte)i;
        S3CompressionHandler handler=handler(range->{
            int end=requests.get()==1?(int)range[0]+3:(int)range[1]+1;
            return counted(Arrays.copyOfRange(payload,(int)range[0],end));
        });
        assertArrayEquals(Arrays.copyOfRange(payload,2,10),handler.readRange("source.zip",2,9));
        assertEquals(2,requests.get());assertEquals(8,consumed.get());
        assertArrayEquals(new long[]{2,9},requestedRanges.get(0));assertArrayEquals(new long[]{5,9},requestedRanges.get(1));
    }

    @Test public void anOverlongContinuationIsLimitedToTheRemainingRequest() {
        S3CompressionHandler handler=handler(range->counted(new byte[requests.get()==1?2:1024*1024]));
        assertThrows(ProtocolException.class,()->handler.readRange("source.zip",0,15));
        assertEquals(2,requests.get());assertEquals(17,consumed.get());
        assertArrayEquals(new long[]{2,15},requestedRanges.get(1));
    }

    @Test public void aRecoverableStreamFailureStillRetriesTheSameRange() throws Exception {
        byte[] payload={3,4,5};S3CompressionHandler handler=handler(range->{
            if(requests.get()==1)return new InputStream(){@Override public int read() throws IOException {throw new IOException("模拟网络读取中断");}};
            return counted(payload);
        });
        assertArrayEquals(payload,handler.readRange("source.zip",20,22));assertEquals(2,requests.get());
        assertArrayEquals(new long[]{20,22},requestedRanges.get(0));assertArrayEquals(new long[]{20,22},requestedRanges.get(1));
    }
}
