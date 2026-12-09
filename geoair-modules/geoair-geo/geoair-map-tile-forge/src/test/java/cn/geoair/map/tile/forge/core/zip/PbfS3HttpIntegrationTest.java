package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.map.dynamic.mvt.tools.model.MvtTileMetadata;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.enums.GirMapTileType;
import cn.geoair.map.tile.forge.core.enums.GirStorageType;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.pbf.PbfTileReader;
import cn.geoair.map.tile.forge.core.s3.S3ClientGetter;
import com.amazonaws.ClientConfiguration;
import com.amazonaws.auth.AWSStaticCredentialsProvider;
import com.amazonaws.auth.BasicAWSCredentials;
import com.amazonaws.client.builder.AwsClientBuilder;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.AmazonS3ClientBuilder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 使用真实AWS SDK访问回环HTTP端点，检查S3适配确实发送Range并能处理分段返回。 */
public class PbfS3HttpIntegrationTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void readsPbfAndMetadataOverRealSdkBeforeAndAfterIndex() throws Exception {
        exercise(false);
    }

    @Test
    public void completesAValidShortRangeResponseOverRealSdk() throws Exception {
        exercise(true);
    }

    private void exercise(boolean firstRangeIsShort) throws Exception {
        byte[] tile = {26, 21, 10, 5, 114, 111, 97, 100, 115, 18, 7, 24, 1, 34, 3, 9, 2, 4, 40, (byte) 128, 32, 120, 2};
        byte[] archive = archive(tile);
        AtomicInteger ranges = new AtomicInteger();
        AtomicInteger heads = new AtomicInteger();
        AtomicBoolean shortResponse = new AtomicBoolean(firstRangeIsShort);
        AtomicReference<Throwable> endpointFailure = new AtomicReference<>();
        HttpServer endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "pbf-s3-http-test");
            thread.setDaemon(true);
            return thread;
        });
        endpoint.setExecutor(executor);
        endpoint.createContext("/bucket/source.zip", exchange -> {
            try {
                respond(exchange, archive, ranges, heads, shortResponse);
            } catch (Throwable failure) {
                endpointFailure.compareAndSet(null, failure);
                exchange.close();
            }
        });
        endpoint.start();
        AmazonS3 client = null;
        String previousTemp = TileTempPathConfig.getInstance().getTempPath();
        S3ClientGetter previousS3 = S3CompressionHandler.s3ClientGetter;
        try {
            // 仅使用测试生成的虚拟凭据，不读取用户AWS配置或任何真实对象存储。
            client = AmazonS3ClientBuilder.standard()
                    .withEndpointConfiguration(new AwsClientBuilder.EndpointConfiguration(
                            "http://127.0.0.1:" + endpoint.getAddress().getPort(), "us-east-1"))
                    .withCredentials(new AWSStaticCredentialsProvider(new BasicAWSCredentials("pbf-test-access", "pbf-test-secret")))
                    .withClientConfiguration(new ClientConfiguration().withConnectionTimeout(2000).withSocketTimeout(2000).withMaxErrorRetry(0))
                    .withPathStyleAccessEnabled(true).disableChunkedEncoding().build();
            S3CompressionHandler.s3ClientGetter = new ZipTestS3ClientGetter(client);
            TileTempPathConfig.getInstance().setTempPath(folder.getRoot().getAbsolutePath());
            GirLayerConfigContext context = new GirLayerConfigContext().setDataId("pbf_http")
                    .setStorageType(GirStorageType.S3_ZIP).setMapTileType(GirMapTileType.PBF_TILES)
                    .setObjectKey("source.zip").setTilePathPrefix("tiles/").setFormat("pbf");
            PbfTileReader reader = new PbfTileReader(new ZipFixtureHelper());
            assertArrayEquals(tile, reader.readTile(context, "3/7/2.pbf").getBytes());
            reader.rebuildIndex(context);
            TileRequest indexed = reader.readTile(context, "3/7/2.pbf");
            assertTrue(indexed.isExists());
            assertArrayEquals(tile, indexed.getBytes());
            MvtTileMetadata metadata = reader.readMetadata(context, "3/7/2.pbf");
            assertEquals(1, metadata.getLayers().size());
            assertEquals("roads", metadata.getLayers().get(0).getName());
            assertEquals(1L, metadata.getLayers().get(0).getFeatureCount());
            assertTrue("真实SDK必须发出HTTP Range请求", ranges.get() > 0);
            assertTrue("真实SDK必须读取对象元信息", heads.get() > 0);
            if (firstRangeIsShort) assertTrue("首段应已按预期截短", !shortResponse.get());
        } catch (Exception failure) {
            IOException diagnostic = new IOException("回环S3检查失败: HEAD=" + heads.get() + ", Range=" + ranges.get()
                    + ", endpointFailure=" + endpointFailure.get(), failure);
            if (endpointFailure.get() != null) diagnostic.addSuppressed(endpointFailure.get());
            throw diagnostic;
        } finally {
            S3CompressionHandler.s3ClientGetter = previousS3;
            TileTempPathConfig.getInstance().setTempPath(previousTemp);
            if (client != null) client.shutdown();
            endpoint.stop(0);
            executor.shutdownNow();
            assertTrue("回环端点线程应退出", executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private void respond(HttpExchange exchange, byte[] bytes, AtomicInteger ranges,
            AtomicInteger heads, AtomicBoolean shortResponse) throws IOException {
        try {
            // 此简易端点逐次关闭交换，显式声明关闭连接，避免SDK复用已经结束的HEAD连接。
            exchange.getResponseHeaders().set("Connection", "close");
            exchange.getResponseHeaders().set("ETag", "\"pbf-fixture\"");
            exchange.getResponseHeaders().set("Last-Modified", "Tue, 01 Dec 2026 00:00:00 GMT");
            exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            if ("HEAD".equals(exchange.getRequestMethod())) {
                heads.incrementAndGet();
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(bytes.length));
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range == null || !range.startsWith("bytes=")) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            ranges.incrementAndGet();
            String[] bounds = range.substring(6).split("-", -1);
            int start = Integer.parseInt(bounds[0]);
            int requestedEnd = bounds[1].isEmpty() ? bytes.length - 1 : Integer.parseInt(bounds[1]);
            int end = Math.min(requestedEnd, bytes.length - 1);
            if (start < 0 || end < start || start >= bytes.length) {
                exchange.getResponseHeaders().set("Content-Range", "bytes */" + bytes.length);
                exchange.sendResponseHeaders(416, -1);
                return;
            }
            // 返回一个更短但完整的合法206区间，验证读取器会从已读位置继续拉取。
            if (shortResponse.getAndSet(false) && end > start) end = start + (end - start) / 2;
            int size = end - start + 1;
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + bytes.length);
            exchange.sendResponseHeaders(206, size);
            exchange.getResponseBody().write(bytes, start, size);
        } finally {
            exchange.close();
        }
    }

    private byte[] archive(byte[] tile) throws Exception {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            try (ZipOutputStream zip = new ZipOutputStream(output)) {
                zip.putNextEntry(new ZipEntry("tiles/3/7/2.pbf"));
                zip.write(tile);
                zip.closeEntry();
            }
            return output.toByteArray();
        }
    }
}
