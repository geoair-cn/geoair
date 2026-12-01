package cn.geoair.tools.image;

import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** 真实JDK ImageIO编解码、参数边界和独立实例并发验证。 */
public class GirImageCodecTest {
    @Test
    public void normalizesNamesAndMimeWithoutGuessingUnknownValues() {
        assertEquals(GirImageFormat.PNG, GirImageFormats.fromName(" Image/PNG "));
        for (String value : Arrays.asList("jpg", "JPEG", "image/JPG", "image/jpeg"))
            assertEquals(GirImageFormat.JPEG, GirImageFormats.fromName(value));
        assertEquals("image/jpeg", GirImageFormat.JPEG.getMimeType());
        assertEquals("jpeg", GirImageFormat.JPEG.getCanonicalName());
        assertNull(GirImageFormats.fromName(null));
        assertNull(GirImageFormats.fromName(""));
        assertNull(GirImageFormats.fromName("webp"));
        assertThrows(IllegalArgumentException.class, () -> GirImageFormats.parseOutput(""));
        assertThrows(IllegalArgumentException.class, () -> GirImageFormats.parseOutput("gif"));
    }

    @Test
    public void recognizesRealBytesWithoutUsingDeclaredExtension() throws Exception {
        byte[] png = png(16, 12);
        byte[] jpeg = GirImageCodec.convert(png, GirImageFormat.JPEG).getBytes();
        assertEquals(GirImageFormat.PNG, GirImageFormats.detect(png));
        assertEquals(GirImageFormat.JPEG, GirImageFormats.detect(jpeg));
        assertThrows(IOException.class, () -> GirImageFormats.detect("not an image".getBytes("UTF-8")));
        assertThrows(IOException.class, () -> GirImageFormats.detect(null));
    }

    @Test
    public void sameFormatAndUnspecifiedFormatPreserveOriginalBytes() throws Exception {
        byte[] png = png(16, 12);
        byte[] original = png.clone();
        GirImageResult same = GirImageCodec.convert(png, GirImageFormat.PNG);
        assertSame(png, same.getBytes());
        assertFalse(same.isConverted());
        assertEquals(16, same.getWidth());
        assertEquals(12, same.getHeight());
        byte[] jpeg = GirImageCodec.convert(png, GirImageFormat.JPEG).getBytes();
        GirImageResult absent = GirImageCodec.convert(jpeg, null);
        assertEquals(GirImageFormat.JPEG, absent.getFormat());
        assertSame(jpeg, absent.getBytes());
        assertSame(jpeg, GirImageCodec.convert(absent.getBytes(), GirImageFormat.JPEG).getBytes());
        assertArrayEquals(original, png);
    }

    @Test
    public void convertingBothDirectionsPreservesDimensions() throws Exception {
        GirImageResult jpeg = GirImageCodec.convert(png(19, 13), GirImageFormat.JPEG);
        assertTrue(jpeg.isConverted());
        GirImageResult png = GirImageCodec.convert(jpeg.getBytes(), GirImageFormat.PNG);
        assertTrue(png.isConverted());
        assertEquals(GirImageFormat.PNG, GirImageFormats.detect(png.getBytes()));
        BufferedImage decoded = GirImageCodec.decode(png.getBytes());
        try {
            assertEquals(19, decoded.getWidth());
            assertEquals(13, decoded.getHeight());
        } finally { decoded.flush(); }
    }

    @Test
    public void transparentImageUsesDefaultWhiteAndExplicitBackground() throws Exception {
        BufferedImage transparent = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
        byte[] source;
        try { source = GirImageCodec.encode(transparent, GirImageFormat.PNG); }
        finally { transparent.flush(); }
        assertColor(GirImageCodec.convert(source, GirImageFormat.JPEG).getBytes(), Color.WHITE, 2);
        GirImageEncodeOptions options = new GirImageEncodeOptions();
        options.setJpegBackground(new Color(20, 80, 180));
        assertColor(GirImageCodec.convert(source, GirImageFormat.JPEG, options).getBytes(), options.getJpegBackground(), 3);
    }

    @Test
    public void partialAlphaIsComposedBeforeJpegEncoding() throws Exception {
        BufferedImage image = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 24; y++) for (int x = 0; x < 24; x++) image.setRGB(x, y, 0x80FF0000);
        byte[] png;
        try { png = GirImageCodec.encode(image, GirImageFormat.PNG); }
        finally { image.flush(); }
        assertColor(GirImageCodec.convert(png, GirImageFormat.JPEG).getBytes(), new Color(255, 127, 127), 4);
    }

    @Test
    public void grayAndIndexedImagesCanBeWrittenAsJpeg() throws Exception {
        for (int type : new int[] {BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_BYTE_INDEXED}) {
            BufferedImage image = new BufferedImage(12, 9, type);
            try {
                byte[] jpeg = GirImageCodec.encode(image, GirImageFormat.JPEG);
                assertEquals(GirImageFormat.JPEG, GirImageCodec.inspect(jpeg).getFormat());
            } finally { image.flush(); }
        }
    }

    @Test
    public void jpegQualityChangesEncodingButNotSameFormatPassThrough() throws Exception {
        BufferedImage image = patterned(128, 128);
        GirImageEncodeOptions low = new GirImageEncodeOptions(), high = new GirImageEncodeOptions();
        low.setJpegQuality(0.1f);
        high.setJpegQuality(1f);
        try {
            byte[] lowBytes = GirImageCodec.encode(image, GirImageFormat.JPEG, low);
            byte[] highBytes = GirImageCodec.encode(image, GirImageFormat.JPEG, high);
            assertTrue(highBytes.length > lowBytes.length);
            assertSame(lowBytes, GirImageCodec.convert(lowBytes, GirImageFormat.JPEG, high).getBytes());
        } finally { image.flush(); }
    }

    @Test
    public void huffmanOptimizationCanPreserveLegacyTileChoice() throws Exception {
        BufferedImage image = patterned(64, 64);
        GirImageEncodeOptions ordinary = new GirImageEncodeOptions(), optimized = new GirImageEncodeOptions();
        optimized.setOptimizeHuffmanTables(true);
        try {
            byte[] plain = GirImageCodec.encode(image, GirImageFormat.JPEG, ordinary);
            byte[] compact = GirImageCodec.encode(image, GirImageFormat.JPEG, optimized);
            assertTrue(compact.length <= plain.length);
            assertEquals(64, GirImageCodec.inspect(compact).getWidth());
        } finally { image.flush(); }
    }

    @Test
    public void rejectsTruncatedContainersAndNonImages() throws Exception {
        byte[] png = png(16, 16);
        byte[] jpeg = GirImageCodec.convert(png, GirImageFormat.JPEG).getBytes();
        assertThrows(IOException.class, () -> GirImageCodec.inspect(Arrays.copyOf(png, png.length - 5)));
        assertThrows(IOException.class, () -> GirImageCodec.decode(Arrays.copyOf(jpeg, jpeg.length - 2)));
        assertThrows(IOException.class, () -> GirImageCodec.convert(new byte[] {1, 2}, GirImageFormat.PNG));
        assertThrows(IOException.class, () -> GirImageCodec.decode(new byte[0]));
    }

    @Test
    public void containerLengthArithmeticDoesNotOverflow() throws Exception {
        byte[] invalid = png(8, 8);
        Arrays.fill(invalid, 8, 12, (byte) 255);
        assertThrows(IOException.class, () -> GirImageCodec.inspect(invalid));
    }

    @Test
    public void inputByteLimitAppliesToSameFormatAndDecode() throws Exception {
        byte[] png = png(16, 16);
        GirImageEncodeOptions options = new GirImageEncodeOptions();
        options.setMaxInputBytes(png.length - 1);
        assertThrows(IOException.class, () -> GirImageCodec.convert(png, GirImageFormat.PNG, options));
        assertThrows(IOException.class, () -> GirImageCodec.decode(png, options));
    }

    @Test
    public void pixelWidthAndHeightLimitsApplyBeforeDecodeOrPassThrough() throws Exception {
        byte[] png = png(16, 12);
        GirImageEncodeOptions options = new GirImageEncodeOptions();
        options.setMaxPixels(191);
        assertThrows(IOException.class, () -> GirImageCodec.convert(png, GirImageFormat.PNG, options));
        options.setMaxPixels(192);
        options.setMaxWidth(15);
        assertThrows(IOException.class, () -> GirImageCodec.inspect(png, options));
        options.setMaxWidth(16);
        options.setMaxHeight(11);
        assertThrows(IOException.class, () -> GirImageCodec.decode(png, options));
        options.setMaxHeight(12);
        assertEquals(16, GirImageCodec.inspect(png, options).getWidth());
    }

    @Test
    public void boundedEncodingFailsWhileWritingAndDoesNotPoisonNextCall() throws Exception {
        BufferedImage image = patterned(96, 96);
        GirImageEncodeOptions tiny = new GirImageEncodeOptions();
        tiny.setMaxOutputBytes(80);
        try {
            assertThrows(IOException.class, () -> GirImageCodec.encode(image, GirImageFormat.PNG, tiny));
            assertThrows(IOException.class, () -> GirImageCodec.encode(image, GirImageFormat.JPEG, tiny));
            assertTrue(GirImageCodec.encode(image, GirImageFormat.JPEG).length > 80);
        } finally { image.flush(); }
    }

    @Test
    public void outputLimitAlsoAppliesWhenReturningOriginalBytes() throws Exception {
        byte[] png = png(16, 16);
        GirImageEncodeOptions options = new GirImageEncodeOptions();
        options.setMaxOutputBytes(png.length - 1);
        assertThrows(IOException.class, () -> GirImageCodec.convert(png, null, options));
    }

    @Test
    public void rejectsInvalidOptionsAndMissingImages() {
        GirImageEncodeOptions options = new GirImageEncodeOptions();
        for (float quality : new float[] {-0.1f, 1.1f, Float.NaN, Float.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class, () -> options.setJpegQuality(quality));
        assertThrows(IllegalArgumentException.class, () -> options.setJpegBackground(null));
        assertThrows(IllegalArgumentException.class, () -> options.setJpegBackground(new Color(1, 2, 3, 100)));
        assertThrows(IllegalArgumentException.class, () -> options.setMaxPixels(0));
        assertThrows(IllegalArgumentException.class, () -> options.setMaxWidth(0));
        assertThrows(IllegalArgumentException.class, () -> options.setMaxHeight(0));
        assertThrows(IllegalArgumentException.class, () -> options.setMaxInputBytes(0));
        assertThrows(IllegalArgumentException.class, () -> options.setMaxOutputBytes(0));
        assertThrows(IOException.class, () -> GirImageCodec.encode(null, GirImageFormat.PNG));
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        try { assertThrows(IllegalArgumentException.class, () -> GirImageCodec.encode(image, null)); }
        finally { image.flush(); }
    }

    @Test
    public void explicitThenSuffixThenDefaultThenSource() throws Exception {
        assertEquals(GirImageFormat.JPEG, GirImageFormatResolver.resolve(Arrays.asList(" JPG "), "/tile", GirImageFormat.PNG));
        assertEquals(GirImageFormat.JPEG, GirImageFormatResolver.resolve(Collections.<String>emptyList(), "/tile.jpeg", GirImageFormat.PNG));
        assertEquals(GirImageFormat.PNG, GirImageFormatResolver.resolve(null, "/tile", GirImageFormat.PNG));
        assertNull(GirImageFormatResolver.resolveRequested(null, "/tile"));
        assertEquals(GirImageFormat.JPEG, GirImageCodec.convert(
                GirImageCodec.convert(png(8, 8), GirImageFormat.JPEG).getBytes(),
                GirImageFormatResolver.resolveRequested(null, "/tile")).getFormat());
    }

    @Test
    public void emptyParameterContinuesThroughNormalFallback() {
        for (String value : Arrays.asList(null, "", "  ")) {
            assertEquals(GirImageFormat.JPEG, GirImageFormatResolver.resolve(Arrays.asList(value), "/tile.jpg", GirImageFormat.PNG));
            assertEquals(GirImageFormat.PNG, GirImageFormatResolver.resolve(Arrays.asList(value), "/tile", GirImageFormat.PNG));
            assertNull(GirImageFormatResolver.resolveRequested(Arrays.asList(value), "/tile"));
        }
    }

    @Test
    public void rejectsDuplicatesInvalidTargetsAndSuffixConflict() {
        for (List<String> values : Arrays.asList(Arrays.asList("png", "png"), Arrays.asList("", ""), Arrays.asList("", "jpg")))
            assertThrows(IllegalArgumentException.class, () -> GirImageFormatResolver.resolveRequested(values, "/tile"));
        assertThrows(IllegalArgumentException.class, () -> GirImageFormatResolver.resolveRequested(Arrays.asList("webp"), "/tile"));
        assertThrows(IllegalArgumentException.class, () -> GirImageFormatResolver.resolveRequested(Arrays.asList("jpg"), "/tile.png"));
        assertEquals(GirImageFormat.JPEG, GirImageFormatResolver.resolveRequested(Arrays.asList("JPEG"), "/tile.JPG"));
    }

    @Test
    public void rawPathDecodesExactlyOnceAndRetainsPlus() {
        assertEquals(GirImageFormat.PNG, GirImageFormats.fromRawPath("/a+b.%70%6e%67?format=jpg#fragment"));
        assertNull(GirImageFormats.fromRawPath("/a.%2570%256e%2567"));
        assertNull(GirImageFormats.fromDecodedPath("/a.%70%6e%67"));
        assertNull(GirImageFormats.fromRawPath("/a.png+"));
        assertNull(GirImageFormats.fromRawPath("/a.png%3Fname"));
        assertThrows(IllegalArgumentException.class, () -> GirImageFormats.fromRawPath("/a.%Q1"));
        assertEquals(GirImageFormat.PNG, GirImageFormatResolver.resolveDecodedPath(null, "/目录/a.png", null));
    }

    @Test
    public void unsupportedGifIsNotSilentlyTurnedIntoPng() throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try { assertTrue(ImageIO.write(image, "gif", bytes)); }
        finally { image.flush(); }
        assertThrows(IOException.class, () -> GirImageCodec.convert(bytes.toByteArray(), GirImageFormat.PNG));
    }

    @Test
    public void operationsDoNotChangeImageIoGlobalCacheSettings() throws Exception {
        boolean useCache = ImageIO.getUseCache();
        Object cacheDirectory = ImageIO.getCacheDirectory();
        GirImageCodec.convert(png(16, 16), GirImageFormat.JPEG);
        assertEquals(useCache, ImageIO.getUseCache());
        assertEquals(cacheDirectory, ImageIO.getCacheDirectory());
    }

    @Test
    public void concurrentConversionsKeepSourceAndPerRequestOptionsIsolated() throws Exception {
        final byte[] source = png(48, 48);
        final byte[] before = source.clone();
        ExecutorService workers = Executors.newFixedThreadPool(8);
        List<Callable<Boolean>> tasks = new ArrayList<Callable<Boolean>>();
        for (int index = 0; index < 64; index++) {
            final int current = index;
            tasks.add(() -> {
                GirImageEncodeOptions options = new GirImageEncodeOptions();
                options.setJpegQuality(current % 2 == 0 ? 0.2f : 0.9f);
                GirImageResult jpeg = GirImageCodec.convert(source, GirImageFormat.JPEG, options);
                GirImageResult png = GirImageCodec.convert(jpeg.getBytes(), GirImageFormat.PNG, options);
                return png.getWidth() == 48 && png.getHeight() == 48 && png.getFormat() == GirImageFormat.PNG;
            });
        }
        try {
            for (Future<Boolean> result : workers.invokeAll(tasks, 30, TimeUnit.SECONDS)) assertTrue(result.get());
        } finally { workers.shutdownNow(); assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS)); }
        assertArrayEquals(before, source);
    }

    private static byte[] png(int width, int height) throws IOException {
        BufferedImage image = patterned(width, height);
        try { return GirImageCodec.encode(image, GirImageFormat.PNG); }
        finally { image.flush(); }
    }

    private static BufferedImage patterned(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            image.setRGB(x, y, ((x * 13 + y * 7) & 255) << 16 | ((x * 3 + y * 19) & 255) << 8 | ((x * 17 + y * 11) & 255));
        return image;
    }

    private static void assertColor(byte[] bytes, Color expected, int tolerance) throws IOException {
        BufferedImage image = GirImageCodec.decode(bytes);
        try {
            Color actual = new Color(image.getRGB(image.getWidth() / 2, image.getHeight() / 2));
            assertTrue(Math.abs(actual.getRed() - expected.getRed()) <= tolerance);
            assertTrue(Math.abs(actual.getGreen() - expected.getGreen()) <= tolerance);
            assertTrue(Math.abs(actual.getBlue() - expected.getBlue()) <= tolerance);
        } finally { image.flush(); }
    }
}
