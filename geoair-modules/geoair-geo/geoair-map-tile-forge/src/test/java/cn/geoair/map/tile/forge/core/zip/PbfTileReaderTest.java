package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.dynamic.mvt.tools.decode.MvtReadLimits;
import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.cache.TileCache;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.pbf.PbfTilePaths;
import cn.geoair.map.tile.forge.core.pbf.PbfTileReader;
import cn.geoair.map.tile.forge.core.s3.S3ClientGetter;
import cn.geoair.map.tile.forge.core.support.ITileStorageSupport;
import cn.geoair.map.tile.forge.core.support.TileStorageSupportAdapter;
import cn.geoair.map.tile.forge.core.zip.cache.LayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.TileCentralDirectoryModel;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.GetObjectRequest;
import com.amazonaws.services.s3.model.ObjectMetadata;
import com.amazonaws.services.s3.model.S3Object;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.stream.Stream;

import static org.junit.Assert.*;

/** 同一公开API在本地和S3 ZIP下读取真实MVT样片，S3只允许范围读取。 */
@RunWith(Parameterized.class)
public class PbfTileReaderTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final GirStorageType storage;
    private final ZipFixtureHelper helper = new ZipFixtureHelper();
    private final AtomicInteger ranges = new AtomicInteger();
    private String previous;
    private S3ClientGetter previousS3;
    private Path source;
    private GirLayerConfigContext context;
    private PbfTileReader reader;
    private byte[] point;
    private byte[] compressed;

    public PbfTileReaderTest(GirStorageType storage) { this.storage = storage; }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> storages() {
        return Arrays.asList(new Object[]{GirStorageType.LOCAL_ZIP}, new Object[]{GirStorageType.S3_ZIP});
    }

    @Before public void setup() throws Exception {
        previous = TileTempPathConfig.getInstance().getTempPath();
        previousS3 = S3CompressionHandler.s3ClientGetter;
        TileTempPathConfig.getInstance().setTempPath(folder.getRoot().toString());
        source = folder.getRoot().toPath().resolve("原始 瓦片.zip");
        point = PbfFixtureBytes.point("roads"); compressed = PbfFixtureBytes.gzip(point);
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("mapboxTiles/0/0/0.pbf", new byte[]{26, 5, 10, 1, 97, 120, 2});
        files.put("mapboxTiles/4/2/3.pbf", point);
        files.put("mapboxTiles/4/2/4.pbf", compressed);
        files.put("mapboxTiles/4/3/2.pbf", PbfFixtureBytes.point("original-swapped-path"));
        files.put("mapboxTiles/04/002/003.mvt", point);
        files.put("mapboxTiles/17-bak/2/3.pbf", point);
        files.put("mapboxTiles/17.zip", compressed);
        files.put("mapboxTiles/4/2/3.png", point);
        archive(files);
        context = new GirLayerConfigContext().setDataId("pbf_" + storage)
                .setStorageType(storage).setMapTileType(GirMapTileType.PBF_TILES)
                .setTilePathPrefix("mapboxTiles/").setObjectKey(storage == GirStorageType.S3_ZIP ? "archive/pbf.zip" : source.toString());
        reader = new PbfTileReader(helper);
    }

    @After public void restore() {
        TileTempPathConfig.getInstance().setTempPath(previous);
        S3CompressionHandler.s3ClientGetter = previousS3;
    }

    @Test public void noStyleJsonIsRequiredAndMetadataComesFromTheActualSample() throws Exception {
        assertEquals("mapboxTiles/", reader.resolveRoot(context).getRootPath());
        TileRequest tile = reader.readTile(context, "4/2/3.pbf");
        assertTrue(tile.isExists()); assertArrayEquals(point, tile.getBytes());
        assertEquals("application/vnd.mapbox-vector-tile", tile.getMimeType().getMimeType());
        MvtTileMetadata metadata = reader.readMetadata(context, "4/2/3.pbf");
        assertFalse(metadata.isEmpty()); assertFalse(metadata.isGzip());
        assertEquals(point.length, metadata.getDecodedBytes());
        assertEquals("roads", metadata.getLayers().get(0).getName());
        assertEquals("String", metadata.getLayers().get(0).getFields().get("name"));
        assertEquals(1, metadata.getLayers().get(0).getFeatureCount());
        assertTrue(metadata.getLayers().get(0).getGeometryTypes().contains("Point"));
        if (storage == GirStorageType.S3_ZIP) assertTrue(ranges.get() > 0);
    }

    @Test public void gzipBodyIsPreservedAndDecodedOnlyByTheToolsReader() throws Exception {
        assertArrayEquals(compressed, reader.readTile(context, "4/2/4.pbf").getBytes());
        MvtTileMetadata metadata = reader.readMetadata(context, "4/2/4.pbf");
        assertTrue(metadata.isGzip()); assertEquals(point.length, metadata.getDecodedBytes());
        assertEquals("roads", metadata.getLayers().get(0).getName());
    }

    @Test public void numbersAndLeadingZerosAreReadExactlyWithoutCoordinateConversion() throws Exception {
        assertEquals("original-swapped-path", reader.readMetadata(context, "4/3/2.pbf").getLayers().get(0).getName());
        assertEquals("roads", reader.readMetadata(context, "4/2/3.pbf").getLayers().get(0).getName());
        assertArrayEquals(point, reader.readTile(context, "04/002/003.mvt").getBytes());
        ITileStorageSupport support = new TileStorageSupportAdapter(helper).getSupport(context);
        context.setFormat("mvt"); assertArrayEquals(point, support.getTileData(context, "04", "002", "003").getBytes());
        context.setFormat(null); assertArrayEquals(point, support.getTileData(context, "4", "2", "3").getBytes());
    }

    @Test public void selectedRootIndexExcludesBackupArchiveAndOtherExtensions() throws Exception {
        reader.rebuildIndex(context);
        try (LayerPerFileDao index = helper.getLayerPerFileDao(context)) {
            AtomicInteger count = new AtomicInteger(); index.findAll(row -> count.incrementAndGet()); assertEquals(5, count.get());
            assertNull(index.findByFileName("17.zip")); assertNull(index.findByFileName("17-bak/2/3.pbf"));
            TileCentralDirectoryModel entry = index.findByFileName("4/2/3.pbf");
            assertNotNull(entry); assertEquals("mapboxTiles/4/2/3.pbf", entry.getName());
            assertEquals("4/2/3.pbf", entry.getFileName()); assertEquals("2", entry.getX()); assertEquals("3", entry.getY());
            CRC32 crc = new CRC32(); crc.update(point); assertEquals(Long.valueOf(crc.getValue()), entry.getCrc32());
        }
        assertArrayEquals(point, new PbfTileReader(helper).readTile(context, "4/2/3.pbf").getBytes());
    }

    @Test public void missingSampleIsSeparateFromAnInvalidRequestedPath() throws Exception {
        assertFalse(reader.readTile(context, "4/2/99.pbf").isExists());
        assertNull(reader.readMetadata(context, "4/2/99.pbf"));
        for (String path : new String[]{"../4/2/3.pbf", "/4/2/3.pbf", "17-bak/2/3.pbf", "4/2/3.png", "4/2/3.pbf/extra", "17.zip", "4/2/-1.pbf"}) {
            try { reader.readTile(context, path); fail(path); }
            catch (ZipReadException expected) { assertEquals(ZipReadFailure.INVALID_PATH, expected.getFailure()); }
        }
    }

    @Test public void explicitSamplingLimitsAreEnforced() throws Exception {
        MvtReadLimits limits = new MvtReadLimits(); limits.setMaxMvtBytes(point.length - 1);
        PbfTileReader bounded = new PbfTileReader(helper, limits);
        try { bounded.readMetadata(context, "4/2/3.pbf"); fail("应拒绝超过正文上限的样片"); }
        catch (IOException | ZipReadException expected) { assertNotNull(expected.getMessage()); }
        Path extracted = folder.getRoot().toPath().resolve("zip_resources");
        if (Files.exists(extracted)) try (Stream<Path> files = Files.walk(extracted)) {
            assertFalse("超限在正文提取前生效", files.anyMatch(Files::isRegularFile));
        }
        reader.readTile(context, "4/2/3.pbf");
        try { bounded.readMetadata(context, "4/2/3.pbf"); fail("已有缓存也不能绕过读取上限"); }
        catch (IOException | ZipReadException expected) { assertNotNull(expected.getMessage()); }
    }

    @Test public void changingTheCallerLimitsDoesNotChangeAnExistingReader() throws Exception {
        MvtReadLimits limits = new MvtReadLimits(); limits.setMaxMvtBytes(point.length + 16);
        PbfTileReader bounded = new PbfTileReader(helper, limits); limits.setMaxMvtBytes(1);
        assertEquals("roads", bounded.readMetadata(context, "4/2/3.pbf").getLayers().get(0).getName());
    }

    @Test public void creatingReadersDoesNotReplaceTheApplicationGlobalAdapter() throws Exception {
        Field global = TileStorageSupportAdapter.class.getDeclaredField("instance"); global.setAccessible(true);
        Object previousAdapter = global.get(null);
        try {
            ZipFixtureHelper applicationHelper = new ZipFixtureHelper(); applicationHelper.broken = true;
            TileStorageSupportAdapter application = new TileStorageSupportAdapter(applicationHelper);
            PbfTileReader independent = new PbfTileReader(helper);
            assertSame(application, TileStorageSupportAdapter.getInstance());
            assertArrayEquals(point, independent.readTile(context, "4/2/3.pbf").getBytes());
            assertSame(applicationHelper, application.getContextHelper());
        } finally { global.set(null, previousAdapter); }
    }

    @Test public void zeroByteAndGzipEmptyTilesExistAndAreReportedAsEmpty() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("mapboxTiles/0/0/0.pbf", new byte[0]);
        files.put("mapboxTiles/1/0/0.pbf", PbfFixtureBytes.gzip(new byte[0])); archive(files);
        TileRequest empty = reader.readTile(context, "0/0/0.pbf");
        assertTrue(empty.isExists()); assertEquals(0, empty.getBytes().length);
        MvtTileMetadata first = reader.readMetadata(context, "0/0/0.pbf");
        assertTrue(first.isEmpty()); assertTrue(first.getLayers().isEmpty());
        MvtTileMetadata second = reader.readMetadata(context, "1/0/0.pbf");
        assertTrue(second.isEmpty()); assertTrue(second.isGzip()); assertEquals(0, second.getDecodedBytes());
    }

    @Test public void precacheHonorsCaseInsensitivePbfExtension() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>(); files.put("mapboxTiles/4/2/3.PBF", point); archive(files);
        AtomicInteger writes = new AtomicInteger();
        TileCache cache = (TileCache) Proxy.newProxyInstance(TileCache.class.getClassLoader(), new Class<?>[]{TileCache.class}, (proxy, method, args) -> {
            if (method.getName().equals("buildTileCacheKey")) return "pbf-key";
            if (method.getName().equals("putTile")) {
                writes.incrementAndGet(); assertEquals("pbf", args[2]); assertArrayEquals(point, ((TileRequest) args[1]).getBytes()); return null;
            }
            throw new UnsupportedOperationException(method.getName());
        });
        context.setFormat("pbf"); new TileStorageSupportAdapter(helper).getSupport(context).preCacheTiles(context, cache, null);
        assertEquals(1, writes.get());
    }

    @Test public void ordinaryMvtStylePackageRetainsItsStyleJsonRequirement() throws Exception {
        context.setMapTileType(GirMapTileType.MVT_TILES);
        try { new TileStorageSupportAdapter(helper).getSupport(context).getTileData(context, "style.json", "", ""); fail("旧MVT样式包不能静默改成原始PBF"); }
        catch (ZipReadException expected) { assertEquals(ZipReadFailure.ROOT_NOT_FOUND, expected.getFailure()); }
    }

    @Test public void ambiguousSiblingRootsNeedExplicitPrefix() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>(); files.put("a/4/2/3.pbf", point); files.put("b/4/2/3.pbf", point); archive(files);
        context.setTilePathPrefix(null);
        try { reader.resolveRoot(context); fail("应要求明确根目录"); }
        catch (ZipReadException expected) { assertEquals(ZipReadFailure.ROOT_NOT_FOUND, expected.getFailure()); }
        context.setTilePathPrefix("b"); assertEquals("b/", reader.resolveRoot(context).getRootPath());
    }

    @Test public void rootPathRecognizerDoesNotTreatBackupsAndNestedZipAsTiles() {
        assertEquals("mapboxTiles/", PbfTilePaths.rootOf("mapboxTiles/17/95481/46810.pbf"));
        assertNull(PbfTilePaths.rootOf("mapboxTiles/17-bak/95481/46810.pbf"));
        assertNull(PbfTilePaths.rootOf("mapboxTiles/L17/95481/46810.pbf"));
        assertNull(PbfTilePaths.rootOf("abc4/2/3.pbf"));
        assertNull(PbfTilePaths.rootOf("mapboxTiles/17.zip"));
        assertTrue(PbfTilePaths.isRelativeTile("04/002/003.mvt"));
    }

    @Test public void explicitRootDoesNotSilentlyDescendIntoABackupRoot() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>(); files.put("mapboxTiles/17-bak/4/2/3.pbf", point); archive(files);
        try { reader.resolveRoot(context); fail("已选定根下没有数字三级瓦片，不能改用备份子目录"); }
        catch (ZipReadException expected) { assertEquals(ZipReadFailure.ROOT_NOT_FOUND, expected.getFailure()); }
    }

    private void archive(Map<String, byte[]> files) throws Exception {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(source))) {
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                ZipEntry zipEntry = new ZipEntry(entry.getKey());
                if (entry.getKey().endsWith("4/2/3.pbf")) {
                    CRC32 crc = new CRC32(); crc.update(entry.getValue()); zipEntry.setMethod(ZipEntry.STORED);
                    zipEntry.setSize(entry.getValue().length); zipEntry.setCompressedSize(entry.getValue().length); zipEntry.setCrc(crc.getValue());
                }
                output.putNextEntry(zipEntry); output.write(entry.getValue()); output.closeEntry();
            }
        }
        if (storage == GirStorageType.S3_ZIP) simulateS3(Files.readAllBytes(source));
    }

    private void simulateS3(byte[] bytes) {
        AmazonS3 client = (AmazonS3) Proxy.newProxyInstance(AmazonS3.class.getClassLoader(), new Class<?>[]{AmazonS3.class}, (proxy, method, args) -> {
            ObjectMetadata metadata = new ObjectMetadata(); metadata.setContentLength(bytes.length); metadata.setHeader("ETag", "pbf-fixture");
            if (method.getName().equals("getObjectMetadata")) return metadata;
            if (method.getName().equals("getObject")) {
                GetObjectRequest request = (GetObjectRequest) args[0]; assertNotNull("不允许下载整个ZIP", request.getRange());
                long[] range = request.getRange(); ranges.incrementAndGet();
                S3Object object = new S3Object(); object.setObjectMetadata(metadata);
                object.setObjectContent(new ByteArrayInputStream(Arrays.copyOfRange(bytes, (int) range[0], (int) range[1] + 1))); return object;
            }
            throw new UnsupportedOperationException(method.getName());
        });
        S3CompressionHandler.s3ClientGetter = new ZipTestS3ClientGetter(client);
    }
}
