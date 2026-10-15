package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;

/**
 * 有界缓存验收（DEVELOPMENT_PLAN.md §4.4）：TTL、单书章节数上限、总字节上限、LRU 淘汰。
 * 缓存只是加速层：未命中/过期一律空，绝不用缓存内容代替权威数据。
 */
class ChapterCacheTest {

    private static final Instant T0 = Instant.parse("2026-10-09T00:00:00Z");

    private static Clock movableClock(AtomicReference<Instant> now) {
        return new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
    }

    private static ChapterCatalog catalog(String bookId, int chapters) {
        List<ChapterCatalog.Chapter> list = new ArrayList<>();
        for (int i = 0; i < chapters; i++) {
            list.add(new ChapterCatalog.Chapter((long) i + 1, i, "第" + i + "章", 1000, 1,
                null, null, null, null));
        }
        return new ChapterCatalog(bookId, null, null, list);
    }

    @Test
    @DisplayName("TTL 内命中；恰好 24 小时即过期（缓存永不假装新鲜）")
    void hitWithinTtlAndExpireAtBoundary() {
        AtomicReference<Instant> now = new AtomicReference<>(T0);
        ChapterCache cache = new ChapterCache(movableClock(now));

        assertThat(cache.put("b1", catalog("b1", 3))).isTrue();
        assertThat(cache.get("b1").block()).isNotNull();
        assertThat(cache.size()).isEqualTo(1);

        now.set(T0.plus(Duration.ofHours(24)));
        assertThat(cache.get("b1").block()).as("恰好 TTL 即过期").isNull();
        assertThat(cache.size()).as("过期项在读取时清除").isEqualTo(0);
    }

    @Test
    @DisplayName("超过单书章节数上限（10_000）不缓存；恰好上限可以缓存")
    void oversizedBookNotCached() {
        ChapterCache cache = new ChapterCache(Clock.fixed(T0, ZoneId.of("UTC")));

        assertThat(cache.put("big", catalog("big", 10_001)))
            .as("超限不缓存，绝不截断目录").isFalse();
        assertThat(cache.get("big").block()).isNull();
        assertThat(cache.size()).isEqualTo(0);

        assertThat(cache.put("edge", catalog("edge", 10_000)))
            .as("恰好 10_000 章可以缓存").isTrue();
        assertThat(cache.get("edge").block()).isNotNull();
    }

    @Test
    @DisplayName("空目录 / null 不缓存")
    void emptyOrNullOrNullNotCached() {
        ChapterCache cache = new ChapterCache(Clock.fixed(T0, ZoneId.of("UTC")));
        assertThat(cache.put("null-book", null)).isFalse();
        assertThat(cache.put("empty", catalog("empty", 0))).isFalse();
        assertThat(cache.put(null, catalog("x", 1))).isFalse();
        assertThat(cache.size()).isEqualTo(0);
    }

    @Test
    @DisplayName("条目数上限：LRU 淘汰最久未使用；get 会刷新使用顺序")
    void entryCapEvictsLruAndGetRefreshesOrder() {
        BoundedTtlCache<String, String> cache =
            new BoundedTtlCache<>(Duration.ofHours(1), 2, 1_000, v -> 1L,
                Clock.fixed(T0, ZoneId.of("UTC")));

        cache.put("a", "va");
        cache.put("b", "vb");
        assertThat(cache.get("a")).as("a 被访问后变最新").isPresent();
        cache.put("c", "vc");
        assertThat(cache.get("a")).as("a 仍命中（刚被访问过）").isPresent();
        assertThat(cache.get("b")).as("最久未使用的 b 被淘汰").isEmpty();
        assertThat(cache.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("字节上限：超限时先清过期再按最久未使用淘汰，bytes 账目一致")
    void byteCapEvictsOldestAndKeepsAccounting() {
        AtomicReference<Instant> now = new AtomicReference<>(T0);
        BoundedTtlCache<String, String> cache =
            new BoundedTtlCache<>(Duration.ofHours(1), 10, 30L, v -> v.length(),
                movableClock(now));

        cache.put("big", "0123456789012345678901234567890123456789"); // 40 字节 > 30
        assertThat(cache.size()).as("单条超限不保留：读时重新出站，绝不截断").isEqualTo(0);
        assertThat(cache.bytes()).isEqualTo(0);

        cache.put("small", "abc"); // 40 + 3 > 30 → big（最旧）被淘汰
        assertThat(cache.get("big")).isEmpty();
        assertThat(cache.get("small")).isPresent();
        assertThat(cache.bytes()).isEqualTo(3);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("过期清扫：sweep 移除过期项；put 也会先清过期再淘汰")
    void sweepRemovesExpiredEntries() {
        AtomicReference<Instant> now = new AtomicReference<>(T0);
        BoundedTtlCache<String, String> cache =
            new BoundedTtlCache<>(Duration.ofMinutes(10), 10, 1_000, v -> 1L,
                movableClock(now));

        cache.put("a", "va");
        cache.put("b", "vb");
        now.set(T0.plus(Duration.ofMinutes(10)));
        cache.sweep();
        assertThat(cache.size()).as("恰好 TTL 的项被清扫").isEqualTo(0);
        assertThat(cache.bytes()).isEqualTo(0);
    }

    @Test
    @DisplayName("invalidate / clear：删除单条与清空")
    void invalidateAndClear() {
        ChapterCache cache = new ChapterCache(Clock.fixed(T0, ZoneId.of("UTC")));
        cache.put("b1", catalog("b1", 2));
        cache.put("b2", catalog("b2", 2));
        cache.invalidate("b1");
        assertThat(cache.get("b1").block()).isNull();
        assertThat(cache.get("b2").block()).isNotNull();
        cache.clear();
        assertThat(cache.size()).isEqualTo(0);
        assertThat(cache.bytes()).isEqualTo(0);
    }
}
