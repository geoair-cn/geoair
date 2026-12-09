package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.tile.forge.core.zip.decompression.Bzip2Handler;
import cn.geoair.map.tile.forge.core.zip.decompression.DecompressionLimits;
import cn.geoair.map.tile.forge.core.zip.decompression.GzipHandler;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** 声明长度是实际展开边界，零长度和较小声明同样需要生效。 */
public class DeclaredDecompressionLimitTest {
    @Test
    public void gzipAndBzip2KeepExactAndEmptyBodies() throws Exception {
        for (byte[] body : new byte[][]{new byte[0], new byte[]{1, 2, 3}}) {
            assertArrayEquals(body, new GzipHandler().decompress(compress(body, false), body.length));
            assertArrayEquals(body, new Bzip2Handler().decompress(compress(body, true), body.length));
        }
    }

    @Test
    public void gzipAndBzip2RejectExpansionBeyondTheDeclaredLength() throws Exception {
        byte[] body = new byte[1024 * 1024];
        for (long declared : new long[]{0, 8}) {
            for (boolean bzip : new boolean[]{false, true}) {
                try {
                    if (bzip) new Bzip2Handler().decompress(compress(body, true), declared);
                    else new GzipHandler().decompress(compress(body, false), declared);
                    fail("展开大小超过声明时必须停止");
                } catch (IOException expected) {
                    assertTrue(expected.getMessage().contains("超出限制"));
                }
            }
        }
    }

    @Test
    public void boundedReaderConsumesOnlyLimitAndOneProbeByte() throws Exception {
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[1024 * 1024]);
        try {
            DecompressionLimits.readAllLimited(input, 8);
            fail("不得先消费整个异常展开流");
        } catch (IOException expected) {
            assertEquals(1024 * 1024 - 9, input.available());
        }
    }

    @Test(timeout = 3000)
    public void largestConfiguredLimitDoesNotOverflowTheNextReadLength() throws Exception {
        long previous = DecompressionLimits.getMaxDecompressedEntrySize();
        try {
            DecompressionLimits.setMaxDecompressedEntrySize(Long.MAX_VALUE);
            byte[] body = {1, 2, 3};
            assertArrayEquals(body, DecompressionLimits.readAllLimited(new ByteArrayInputStream(body), Long.MAX_VALUE));
        } finally {
            DecompressionLimits.setMaxDecompressedEntrySize(previous);
        }
    }

    private byte[] compress(byte[] body, boolean bzip) throws Exception {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (bzip) {
                try (BZip2CompressorOutputStream compressor = new BZip2CompressorOutputStream(output)) {
                    compressor.write(body);
                }
            } else {
                try (GZIPOutputStream compressor = new GZIPOutputStream(output)) {
                    compressor.write(body);
                }
            }
            return output.toByteArray();
        }
    }
}
