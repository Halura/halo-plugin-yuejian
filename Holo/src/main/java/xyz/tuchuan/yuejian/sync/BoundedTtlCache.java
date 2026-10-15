package xyz.tuchuan.yuejian.sync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToLongFunction;

/**
 * 有界 TTL 内存缓存（DEVELOPMENT_PLAN.md §4.4）。
 *
 * <p>三个上限同时生效：条目数、总字节数、单条目存活时间。超出上限时按最久未使用（LRU）
 * 淘汰，{@link #bytes()} 用调用方给的大小估算函数累加。缓存永远只是加速层：读取未命中或
 * 已过期一律返回空，由调用方重新出站，<strong>不用缓存内容代替权威数据</strong>。
 */
public final class BoundedTtlCache<K, V> {

    private final Duration ttl;
    private final int maxEntries;
    private final long maxBytes;
    private final ToLongFunction<V> sizeOf;
    private final Clock clock;
    private final LinkedHashMap<K, Entry<V>> entries =
        new LinkedHashMap<>(16, 0.75f, true);

    private long bytes;

    public BoundedTtlCache(Duration ttl, int maxEntries, long maxBytes,
        ToLongFunction<V> sizeOf) {
        this(ttl, maxEntries, maxBytes, sizeOf, Clock.systemUTC());
    }

    public BoundedTtlCache(Duration ttl, int maxEntries, long maxBytes,
        ToLongFunction<V> sizeOf, Clock clock) {
        this.ttl = ttl == null ? Duration.ofMinutes(10) : ttl;
        this.maxEntries = Math.max(1, maxEntries);
        this.maxBytes = Math.max(1L, maxBytes);
        this.sizeOf = sizeOf == null ? value -> 0L : sizeOf;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** 读；未命中或已过期返回空。 */
    public synchronized Optional<V> get(K key) {
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (expired(entry)) {
            remove(key, entry);
            return Optional.empty();
        }
        return Optional.ofNullable(entry.value);
    }

    /** 写；写入后立即按三个上限收敛。 */
    public synchronized void put(K key, V value) {
        if (key == null || value == null) {
            return;
        }
        remove(key);
        long size = Math.max(0L, sizeOf.applyAsLong(value));
        Entry<V> entry = new Entry<>(value, clock.instant(), size);
        entries.put(key, entry);
        bytes += size;
        evict();
    }

    public synchronized void remove(K key) {
        Entry<V> existing = entries.get(key);
        if (existing != null) {
            remove(key, existing);
        }
    }

    public synchronized void clear() {
        entries.clear();
        bytes = 0;
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized long bytes() {
        return bytes;
    }

    /** 淘汰过期项；用于长时间没有访问时的兜底。 */
    public synchronized void sweep() {
        Instant now = clock.instant();
        Iterator<Map.Entry<K, Entry<V>>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<K, Entry<V>> next = it.next();
            if (!next.getValue().createdAt.plus(ttl).isAfter(now)) {
                bytes -= next.getValue().bytes;
                it.remove();
            }
        }
        if (bytes < 0) {
            bytes = 0;
        }
    }

    private void remove(K key, Entry<V> entry) {
        entries.remove(key);
        bytes -= entry.bytes;
        if (bytes < 0) {
            bytes = 0;
        }
    }

    private boolean expired(Entry<V> entry) {
        return !entry.createdAt.plus(ttl).isAfter(clock.instant());
    }

    private void evict() {
        sweep();
        Iterator<Map.Entry<K, Entry<V>>> it = entries.entrySet().iterator();
        while (it.hasNext() && (entries.size() > maxEntries || bytes > maxBytes)) {
            Map.Entry<K, Entry<V>> oldest = it.next();
            bytes -= oldest.getValue().bytes;
            it.remove();
            if (bytes < 0) {
                bytes = 0;
            }
        }
    }

    private record Entry<V>(V value, Instant createdAt, long bytes) {
    }
}
