package cn.geoair.map.dynamic.tools.simple;

import cn.geoair.tools.image.GirImageEncodeOptions;
import cn.geoair.tools.image.GirImageFormat;
import cn.geoair.tools.image.GirImageResult;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.junit.Test;

import static org.junit.Assert.*;

/** 严格公共入口与历史图像工具行为分开验证，不修改其他图像增强路径。 */
public class GirImageUtilPublicCodecTest {
    @Test
    public void strictConversionPreservesBytesAndExposesActualMime() throws Exception {
        BufferedImage image = GirImageUtil.createEmptyPng(16);
        try {
            byte[] png = GirImageUtil.imageToBytes(image, "png");
            GirImageResult unchanged = GirImageUtil.convertImage(png, null);
            assertSame(png, unchanged.getBytes());
            assertFalse(unchanged.isConverted());
            assertEquals("image/png", unchanged.getFormat().getMimeType());
            GirImageEncodeOptions options = new GirImageEncodeOptions();
            options.setJpegBackground(Color.WHITE);
            GirImageResult converted = GirImageUtil.convertImage(png, GirImageFormat.JPEG, options);
            assertTrue(converted.isConverted());
            assertEquals("image/jpeg", converted.getFormat().getMimeType());
            assertEquals(16, converted.getWidth());
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(converted.getBytes()));
            try { assertEquals(Color.WHITE.getRGB(), decoded.getRGB(0, 0)); }
            finally { decoded.flush(); }
        } finally { image.flush(); }
    }

    @Test
    public void strictErrorsAreVisibleAndLegacyEmptyEncodingIsRetained() throws Exception {
        assertThrows(IOException.class, () -> GirImageUtil.convertImage(new byte[] {1, 2, 3}, GirImageFormat.PNG));
        BufferedImage image = GirImageUtil.createEmptyJpeg(8);
        try {
            assertEquals(0, GirImageUtil.imageToBytes(image, "unsupported-format").length);
            byte[] encoded = GirImageUtil.encodeImage(image, GirImageFormat.PNG, new GirImageEncodeOptions());
            GirImageEncodeOptions limited = new GirImageEncodeOptions();
            limited.setMaxPixels(63);
            assertThrows(IOException.class, () -> GirImageUtil.decodeImage(encoded, limited));
            BufferedImage decoded = GirImageUtil.bytesToImage(encoded);
            try { assertEquals(8, decoded.getWidth()); }
            finally { decoded.flush(); }
        } finally { image.flush(); }
    }
}
