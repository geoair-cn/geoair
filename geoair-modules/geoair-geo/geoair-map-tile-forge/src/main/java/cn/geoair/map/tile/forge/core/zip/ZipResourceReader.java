package cn.geoair.map.tile.forge.core.zip;

import cn.geoair.base.log.GiLogger;
import cn.geoair.base.log.GirLoggerFactory;
import cn.geoair.map.tile.forge.core.TileRequest;
import cn.geoair.map.tile.forge.core.config.TileTempPathConfig;
import cn.geoair.map.tile.forge.core.config.ZipReadOptions;
import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import cn.geoair.map.tile.forge.core.utils.ExtractLockUtils;
import cn.geoair.map.tile.forge.core.utils.ExtractLockTimeoutException;
import cn.geoair.map.tile.forge.core.utils.LocalWriteUtils;
import cn.geoair.map.tile.forge.core.zip.cache.LayerPerFileDao;
import cn.geoair.map.tile.forge.core.zip.cache.ZipDirectoryGetter;
import cn.geoair.map.tile.forge.core.zip.cache.ZipArchiveLocks;
import cn.geoair.map.tile.forge.core.zip.model.CentralDirectoryModel;
import cn.geoair.map.tile.forge.core.zip.model.RootPathInfo;
import cn.geoair.web.util.GutilMimeType;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.UncheckedExecutionException;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;

/** 索引只是加速层。缓存均有容量上限，按源版本隔离，不缓存归档正文。 */
public final class ZipResourceReader {
    private static final GiLogger LOG = GirLoggerFactory.getLogger(ZipResourceReader.class);
    private static final Map<ZipResourceReader, Boolean> READERS = Collections.synchronizedMap(new WeakHashMap<ZipResourceReader, Boolean>());
    private final ZipDirectoryGetter owner;
    private final ZipReadOptions options;
    private final Cache<String, RootPathInfo> roots;
    private final Cache<String, CentralDirectoryModel> entries;
    private final Cache<String, Boolean> missing;
    private final Cache<String, Boolean> unavailableIndexes;
    private final Cache<String, String> sources;

    public ZipResourceReader(ZipDirectoryGetter owner) {
        this.owner = owner;
        options = ZipReadOptions.getInstance();
        options.validate();
        roots = CacheBuilder.newBuilder().maximumSize(options.getRootCacheEntries()).build();
        entries = CacheBuilder.newBuilder().maximumSize(options.getEntryCacheEntries()).build();
        missing = CacheBuilder.newBuilder().maximumSize(options.getEntryCacheEntries())
                .expireAfterWrite(options.getMissingCacheSeconds(), TimeUnit.SECONDS).build();
        unavailableIndexes = CacheBuilder.newBuilder().maximumSize(options.getRootCacheEntries())
                .expireAfterWrite(options.getMissingCacheSeconds(), TimeUnit.SECONDS).build();
        sources = CacheBuilder.newBuilder().maximumSize(options.getRootCacheEntries()).build();
        READERS.put(this, Boolean.TRUE);
    }

    public RootPathInfo root(GirLayerConfigContext context) {
        Lock lock = acquire(context);
        try { return root(context, identity(context)); }
        finally { lock.unlock(); }
    }

    private RootPathInfo root(GirLayerConfigContext context, String identity) {
        try {
            return roots.get(identity, () -> owner.preCheckZipAndGetRoot(context, owner.getICompressionHandler()));
        } catch (ExecutionException e) { throw failure(ZipReadFailure.INVALID_ARCHIVE, "无法识别ZIP数据根目录", e.getCause()); }
        catch (UncheckedExecutionException e) { throw failure(ZipReadFailure.INVALID_ARCHIVE, "无法识别ZIP数据根目录", e.getCause()); }
    }

    public Path directory(GirLayerConfigContext context) {
        Lock lock = acquire(context);
        try { return directory(context, identity(context)); }
        finally { lock.unlock(); }
    }

    /** ArcGIS 元数据常位于 _alllayers 的父目录，候选必须是当前数据目录的祖先。 */
    public String readArcgisMetadata(GirLayerConfigContext context, String fileName) {
        Lock lock = acquire(context);
        try { return readArcgisMetadataLocked(context, fileName); }
        finally { lock.unlock(); }
    }

    private String readArcgisMetadataLocked(GirLayerConfigContext context, String fileName) {
        ZipPaths.relative(fileName);
        String identity = identity(context);
        String directory = root(context, identity).getRootPath();
        ICompressionHandler handler = owner.getICompressionHandler();
        try {
            CentralDirectoryModel entry = entries.get(identity + ":@metadata:" + fileName, () -> {
                CentralDirectoryModel[] selected = {null};
                handler.scanAllEntries(context.getObjectKey(), (candidate, total, current) -> {
                    String name = candidate.getName();
                    int split = name.lastIndexOf('/') + 1;
                    if (!candidate.isDirectoryIs() && name.substring(split).equalsIgnoreCase(fileName)
                            && directory.startsWith(name.substring(0, split))
                            && (selected[0] == null || name.length() > selected[0].getName().length())) selected[0] = candidate;
                    return true;
                });
                if (selected[0] == null) throw new ZipReadException(ZipReadFailure.RESOURCE_NOT_FOUND, "ZIP中缺少ArcGIS配置文件", null);
                return selected[0];
            });
            byte[] bytes = handler.readAndDecompressEntry(entry, context.getObjectKey());
            if (!identity.equals(identity(context))) throw new ZipReadException(ZipReadFailure.SOURCE_CHANGED, "ZIP源已变化，请重试", null);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (ExecutionException | UncheckedExecutionException e) { throw failure(ZipReadFailure.INVALID_ARCHIVE, "ZIP配置文件定位失败", e.getCause()); }
        catch (IOException e) { throw failure(ZipReadFailure.READ_FAILED, "ZIP配置文件读取失败", e); }
    }

    private Path directory(GirLayerConfigContext context, String identity) {
        // dataId 不参与目录拼接，防止错误配置越出缓存根；身份哈希已经包含图层、格式和源版本。
        Path root = Paths.get(TileTempPathConfig.getInstance().getTempPath()).toAbsolutePath().normalize()
                .resolve("zip_resources").resolve(identity);
        try { Files.createDirectories(root); }
        catch (IOException e) { throw failure(ZipReadFailure.EXTRACTION_FAILED, "无法创建ZIP资源缓存目录", e); }
        return root;
    }

    public TileRequest readTile(GirLayerConfigContext context, String relative) {
        return readTile(context, relative, Long.MAX_VALUE);
    }

    /** 调用级别限额不改变全局ZIP选项，缓存命中与首次提取遵守同一正文边界。 */
    public TileRequest readTile(GirLayerConfigContext context, String relative, long maxEntryBytes) {
        if (maxEntryBytes <= 0) throw new IllegalArgumentException("ZIP条目读取上限必须大于0");
        Lock lock = acquire(context);
        try { return readTileLocked(context, relative, maxEntryBytes); }
        finally { lock.unlock(); }
    }

    private TileRequest readTileLocked(GirLayerConfigContext context, String relative, long maxEntryBytes) {
        TileRequest response = TileRequest.emptyByContext(context);
        Path path = extractLocked(context, relative, maxEntryBytes);
        if (path == null) return response;
        try {
            checkFileSize(path, maxEntryBytes);
            byte[] bytes = readLimited(path, maxEntryBytes);
            response.setBytes(bytes);
            response.setSize((long) bytes.length);
            response.setLastModified(Files.getLastModifiedTime(path).toMillis());
            response.setMimeType(GutilMimeType.fromExtension(extension(relative)));
            response.setExists(true);
            return response;
        } catch (IOException e) { throw failure(ZipReadFailure.READ_FAILED, "读取ZIP提取文件失败", e); }
    }

    public Path extract(GirLayerConfigContext context, String relative) {
        Lock lock = acquire(context);
        try { return extractLocked(context, relative, Long.MAX_VALUE); }
        finally { lock.unlock(); }
    }

    private Path extractLocked(GirLayerConfigContext context, String relative, long maxEntryBytes) {
        ZipPaths.relative(relative);
        String identity = identity(context);
        Path root = directory(context, identity);
        Path target = ZipPaths.inside(root, relative);
        try {
            return ExtractLockUtils.withLock(target.toString(), options.getLockTimeoutMillis(), () -> {
                if (Files.isRegularFile(target)) { checkFileSize(target, maxEntryBytes); return target; }
                CentralDirectoryModel entry = find(context, identity, relative);
                if (entry == null) return null;
                if (entry.getCompressedSize() < 0 || entry.getCompressedSize() > maxEntryBytes
                        || entry.getUncompressedSize() < 0 || entry.getUncompressedSize() > maxEntryBytes)
                    throw new ZipReadException(ZipReadFailure.READ_FAILED, "ZIP条目超过本次读取大小上限", null);
                Files.createDirectories(target.getParent());
                ZipPaths.inside(root, relative); // 建目录后复核，拒绝已有符号链接跳出缓存范围。
                Path temporary = Files.createTempFile(target.getParent(), ".zip-", ".part");
                try {
                    owner.getICompressionHandler().readAndDecompressEntryToLocal(entry, context.getObjectKey(), temporary.toString());
                    checkFileSize(temporary, maxEntryBytes);
                    if (!identity.equals(identity(context)))
                        throw new ZipReadException(ZipReadFailure.SOURCE_CHANGED, "ZIP源在读取期间发生变化，请重试", null);
                    LocalWriteUtils.replaceAtomically(temporary, target);
                    return target;
                } catch (IOException e) { throw failure(ZipReadFailure.EXTRACTION_FAILED, "ZIP资源提取失败", e); }
                finally { LocalWriteUtils.deleteIfExistsQuietly(temporary); }
            });
        } catch (Exception e) {
            ZipReadFailure stage = Thread.currentThread().isInterrupted() ? ZipReadFailure.INTERRUPTED
                    : e instanceof ExtractLockTimeoutException ? ZipReadFailure.WAIT_TIMEOUT : ZipReadFailure.EXTRACTION_FAILED;
            throw failure(stage, "ZIP资源提取未完成", e);
        }
    }

    private CentralDirectoryModel find(GirLayerConfigContext context, String identity, String relative) {
        String key = identity + ":" + relative;
        if (missing.getIfPresent(key) != null) return null;
        try {
            return entries.get(key, () -> {
                CentralDirectoryModel indexed = indexed(context, identity, relative);
                if (indexed != null) return indexed;
                RootPathInfo root = root(context, identity);
                String path = relative.equals(root.getRootFileStandardName()) ? root.getRootFilePath() : root.getRootPath() + relative;
                ICompressionHandler reader = owner.getICompressionHandler();
                CentralDirectoryModel entry = reader.findEntryInCentralDir(
                        reader.parseEocd(reader.getFileSize(context.getObjectKey()), context.getObjectKey()), path, context.getObjectKey());
                if (entry == null || entry.isDirectoryIs()) {
                    missing.put(key, true);
                    throw new ZipReadException(ZipReadFailure.RESOURCE_NOT_FOUND, "ZIP资源不存在", null);
                }
                return entry;
            });
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ZipReadException
                    && ((ZipReadException) e.getCause()).getFailure() == ZipReadFailure.RESOURCE_NOT_FOUND) return null;
            throw failure(ZipReadFailure.INVALID_ARCHIVE, "ZIP条目定位失败", e.getCause());
        } catch (UncheckedExecutionException e) {
            if (e.getCause() instanceof ZipReadException
                    && ((ZipReadException) e.getCause()).getFailure() == ZipReadFailure.RESOURCE_NOT_FOUND) return null;
            throw failure(ZipReadFailure.INVALID_ARCHIVE, "ZIP条目定位失败", e.getCause());
        }
    }

    private CentralDirectoryModel indexed(GirLayerConfigContext context, String identity, String relative) {
        if (unavailableIndexes.getIfPresent(identity) != null) return null;
        try (LayerPerFileDao index = owner.getContextHelper().getLayerPerFileDao(context)) {
            // 未标记版本的旧索引不可信，也不在请求线程下载或初始化索引文件。
            if (!identity.equals(index.getArchiveVersion())) {
                unavailableIndexes.put(identity, true);
                return null;
            }
            return index.findReadyByFileName(identity, relative);
        } catch (Exception e) {
            unavailableIndexes.put(identity, true);
            LOG.warn("ZIP索引不可用，本次从源归档读取，数据={}，原因={}", context.getDataId(), e.getClass().getSimpleName());
            return null;
        }
    }

    private String identity(GirLayerConfigContext context) {
        try {
            String identity = ZipSourceIdentity.of(context, owner.getICompressionHandler());
            sources.put(identity, ZipArchiveLocks.key(context));
            return identity;
        }
        catch (Exception e) { throw failure(ZipReadFailure.READ_FAILED, "无法读取ZIP源版本", e); }
    }

    private Lock acquire(GirLayerConfigContext context) {
        Lock lock = ZipArchiveLocks.readLock(context);
        try {
            if (!lock.tryLock(options.getLockTimeoutMillis(), TimeUnit.MILLISECONDS))
                throw failure(ZipReadFailure.WAIT_TIMEOUT, "等待ZIP缓存重建超时", null);
            return lock;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure(ZipReadFailure.INTERRUPTED, "等待ZIP缓存重建时被中断", e);
        }
    }

    private static void checkFileSize(Path file, long limit) throws IOException {
        if (Files.size(file) > limit) throw new IOException("ZIP缓存正文超过本次读取大小上限");
    }

    private static byte[] readLimited(Path file, long limit) throws IOException {
        try (InputStream input = Files.newInputStream(file); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > limit - total || total + count > Integer.MAX_VALUE - 8)
                    throw new IOException("ZIP缓存正文超过本次读取大小上限");
                output.write(buffer, 0, count);
                total += count;
            }
            return output.toByteArray();
        }
    }

    /** 调用方持有同一归档的写锁，只清理当前数据已知源指纹，不清空共享缓存根。 */
    public static void invalidate(GirLayerConfigContext context, String... fingerprints) throws IOException {
        String source = ZipArchiveLocks.key(context);
        Set<String> identities = new HashSet<String>();
        for (String fingerprint : fingerprints) {
            if (fingerprint != null && fingerprint.matches("[a-f0-9]{64}")) identities.add(fingerprint);
        }
        List<ZipResourceReader> readers = readers();
        for (ZipResourceReader reader : readers) {
            for (Map.Entry<String, String> entry : reader.sources.asMap().entrySet()) {
                if (source.equals(entry.getValue())) identities.add(entry.getKey());
            }
        }
        for (ZipResourceReader reader : readers) {
            reader.roots.invalidateAll(identities);
            reader.unavailableIndexes.invalidateAll(identities);
            reader.sources.invalidateAll(identities);
            for (String key : reader.entries.asMap().keySet()) {
                int separator = key.indexOf(':');
                if (separator > 0 && identities.contains(key.substring(0, separator))) reader.entries.invalidate(key);
            }
            for (String key : reader.missing.asMap().keySet()) {
                int separator = key.indexOf(':');
                if (separator > 0 && identities.contains(key.substring(0, separator))) reader.missing.invalidate(key);
            }
        }
        for (String identity : identities) deleteDirectory(identity);
    }

    /** 当前索引已完整写入，立即解除构建期间的索引不可用缓存。 */
    public static void indexReady(String identity) {
        for (ZipResourceReader reader : readers()) reader.unavailableIndexes.invalidate(identity);
    }

    private static List<ZipResourceReader> readers() {
        synchronized (READERS) { return new ArrayList<ZipResourceReader>(READERS.keySet()); }
    }

    private static void deleteDirectory(String identity) throws IOException {
        Path base = Paths.get(TileTempPathConfig.getInstance().getTempPath()).toAbsolutePath().normalize().resolve("zip_resources");
        final Path target = base.resolve(identity);
        if (!Files.exists(target)) return;
        final Path expected = base.toRealPath().resolve(identity);
        if (!target.getParent().equals(base) || !target.toRealPath().equals(expected))
            throw new IOException("ZIP缓存目录包含重定向，拒绝清理");
        Files.walkFileTree(target, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                if (!directory.toRealPath().equals(expected.resolve(target.relativize(directory))))
                    throw new IOException("ZIP缓存子目录包含重定向，拒绝清理");
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String extension(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "bin" : path.substring(dot + 1);
    }

    private static ZipReadException failure(ZipReadFailure stage, String message, Throwable cause) {
        if (cause instanceof ZipReadException) return (ZipReadException) cause;
        if (cause instanceof SocketTimeoutException) stage = ZipReadFailure.READ_TIMEOUT;
        else if (cause instanceof InterruptedException || cause instanceof InterruptedIOException
                || Thread.currentThread().isInterrupted()) stage = ZipReadFailure.INTERRUPTED;
        return new ZipReadException(stage, message, cause);
    }
}
