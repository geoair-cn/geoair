package cn.geoair.map.tile.forge.fuser.encoding;

import cn.geoair.map.tile.forge.fuser.image.TileImageFormats;
import cn.geoair.map.tile.forge.fuser.utils.TileResourceLimits;
import cn.geoair.tools.image.GirImageCodec;
import cn.geoair.tools.image.GirImageFormat;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.junit.Test;

import static org.junit.Assert.*;

/** 公共核心接入后的原接口默认值、其他格式与资源限制回归。 */
public class TileImagePublicCodecCompatibilityTest {
    @Test
    public void originalCanonicalAndCachePassthroughRemainUnchanged() throws Exception {
        assertEquals("png", TileImageCodec.canonical(null));
        assertEquals("jpeg", TileImageCodec.canonical("image/JPG"));
        byte[] opaque = image("png", 8, 8, false);
        assertSame(opaque, TileImageCodec.normalize(opaque, "png"));
        byte[] arbitrary = {1, 2, 3, 4};
        assertSame(arbitrary, TileImageCodec.normalizeCache(arbitrary, "png"));
        assertNull(TileImageCodec.normalize(null, "png"));
        assertEquals(0, TileImageCodec.normalize(new byte[0], "png").length);
    }

    @Test
    public void legacyTransparentJpegStillRejectsButExplicitBackgroundWorks() throws Exception {
        byte[] transparent = image("png", 16, 16, true);
        IOException rejected = assertThrows(IOException.class, () -> TileImageCodec.normalize(transparent, "jpeg"));
        assertTrue(rejected.getMessage().contains("透明"));
        byte[] jpeg = TileImageCodec.encodeForResponse(transparent, "jpg", 90, Color.GREEN);
        assertEquals("jpeg", TileImageCodec.detect(jpeg));
        BufferedImage output = ImageIO.read(new ByteArrayInputStream(jpeg));
        try {
            Color pixel = new Color(output.getRGB(0, 0));
            assertTrue(pixel.getGreen() > 240);
            assertTrue(pixel.getRed() < 20);
            assertTrue(pixel.getBlue() < 20);
        } finally { output.flush(); }
        assertEquals("png", TileImageCodec.detect(transparent));
        assertThrows(IllegalArgumentException.class, () -> TileImageCodec.encodeForResponse(transparent, "jpg", 0, Color.WHITE));
        assertThrows(IllegalArgumentException.class, () -> TileImageCodec.encodeForResponse(transparent, "jpg", 90, new Color(255, 255, 255, 20)));
    }

    @Test
    public void gifSupportAndPngCopyArePreserved() throws Exception {
        byte[] gif = image("gif", 12, 10, false);
        assertEquals("gif", TileImageFormats.detect(gif));
        assertEquals("png", TileImageFormats.detect(TileImageFormats.toPng(gif)));
        assertSame(gif, TileImageCodec.normalize(gif, "gif"));
        byte[] png = image("png", 12, 10, false);
        byte[] copy = TileImageFormats.toPng(png);
        assertNotSame(png, copy);
        assertArrayEquals(png, copy);
        byte[] jpeg = TileImageCodec.encodeForResponse(png, "jpeg", 90, Color.WHITE);
        assertEquals(GirImageFormat.PNG, GirImageCodec.inspect(TileImageFormats.toPng(jpeg)).getFormat());
    }

    @Test
    public void tileWidthHeightPixelAndByteLimitsReachPublicCore() throws Exception {
        byte[] png = image("png", 12, 10, false);
        int previousWidth = TileResourceLimits.getMaxImageWidth();
        int previousHeight = TileResourceLimits.getMaxImageHeight();
        long previousPixels = TileResourceLimits.getMaxImagePixels();
        int previousBytes = TileResourceLimits.getMaxTileBytes();
        try {
            TileResourceLimits.setMaxImageWidth(11);
            assertThrows(IllegalArgumentException.class, () -> TileImageCodec.normalize(png, "jpeg"));
            TileResourceLimits.setMaxImageWidth(previousWidth);
            TileResourceLimits.setMaxImageHeight(9);
            assertThrows(IllegalArgumentException.class, () -> TileImageFormats.toPng(png));
            TileResourceLimits.setMaxImageHeight(previousHeight);
            TileResourceLimits.setMaxImagePixels(119);
            assertThrows(IllegalArgumentException.class, () -> TileImageFormats.detect(png));
            TileResourceLimits.setMaxImagePixels(previousPixels);
            TileResourceLimits.setMaxTileBytes(png.length - 1);
            assertThrows(IOException.class, () -> TileImageCodec.normalize(png, "png"));
        } finally {
            TileResourceLimits.setMaxImageWidth(previousWidth);
            TileResourceLimits.setMaxImageHeight(previousHeight);
            TileResourceLimits.setMaxImagePixels(previousPixels);
            TileResourceLimits.setMaxTileBytes(previousBytes);
        }
    }

    private byte[] image(String format, int width, int height, boolean transparent) throws IOException {
        BufferedImage image = new BufferedImage(width, height, transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        try {
            if (!transparent) for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) image.setRGB(x, y, Color.RED.getRGB());
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(image, format, output));
            return output.toByteArray();
        } finally { image.flush(); }
    }
}
