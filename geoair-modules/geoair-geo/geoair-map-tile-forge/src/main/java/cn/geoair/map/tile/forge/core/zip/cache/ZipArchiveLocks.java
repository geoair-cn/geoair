package cn.geoair.map.tile.forge.core.zip.cache;

import cn.geoair.map.tile.forge.core.model.GirLayerConfigContext;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 固定数量的归档读写锁，仅协调本进程缓存失效，不改变索引或源身份。 */
public final class ZipArchiveLocks {
    private static final ReentrantReadWriteLock[] LOCKS = createLocks();

    private ZipArchiveLocks() { }

    private static ReentrantReadWriteLock[] createLocks() {
        ReentrantReadWriteLock[] locks = new ReentrantReadWriteLock[64];
        for (int i = 0; i < locks.length; i++) locks[i] = new ReentrantReadWriteLock(true);
        return locks;
    }

    public static String key(GirLayerConfigContext context) {
        return context.getStorageType() + "\0" + context.getDataId() + "\0" + context.getObjectKey();
    }

    public static Lock readLock(GirLayerConfigContext context) {
        return lock(context).readLock();
    }

    public static Lock writeLock(GirLayerConfigContext context) {
        return lock(context).writeLock();
    }

    private static ReentrantReadWriteLock lock(GirLayerConfigContext context) {
        return LOCKS[Math.floorMod(key(context).hashCode(), LOCKS.length)];
    }
}
