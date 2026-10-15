package xyz.tuchuan.yuejian.sync;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;

/**
 * 章节目录的内存缓存（§4.4：TTL 24 小时、容量有界）。
 *
 * <p>章节目录不是正式数据（只在打开书籍时按需加载），所以放内存、不落 Halo。
 * 两层容量上限：单本书章节数不超过 {@code CHAPTER_CACHE_MAX_ITEMS_PER_BOOK}，
 * 全体缓存字节数不超过 {@code CHAPTER_CACHE_MAX_BYTES_TOTAL}；超限时先清过期、
 * 再按最久未使用淘汰。超限的书目<strong>不进缓存</strong>而不是截断（截断的目录会让人误以为书只有几章）。
 */
@Component
public class ChapterCache {

    /** 单本书超过这个章节数就不缓存（避免一本超长书籍挤掉整个缓存）。 */
    private static final int MAX_ENTRIES = 512;

    private final BoundedTtlCache<String, ChapterCatalog> cache;

    public ChapterCache() {
        this(Clock.systemUTC());
    }

    ChapterCache(Clock clock) {
        this.cache = new BoundedTtlCache<>(
            Duration.ofHours(24),
            MAX_ENTRIES,
            YuejianConstants.CHAPTER_CACHE_MAX_BYTES_TOTAL,
            ChapterCache::sizeOf,
            clock);
    }

    public Mono<ChapterCatalog> get(String bookId) {
        return cache.get(bookId).map(Mono::just).orElseGet(Mono::empty);
    }

    /** 目录过大或没有章节时不缓存（返回 false），调用方据此知道自己拿到的是"未缓存"结果。 */
    public boolean put(String bookId, ChapterCatalog catalog) {
        if (catalog == null || bookId == null) {
            return false;
        }
        List<ChapterCatalog.Chapter> chapters = catalog.chapters();
        if (chapters == null || chapters.isEmpty()
            || chapters.size() > YuejianConstants.CHAPTER_CACHE_MAX_ITEMS_PER_BOOK) {
            return false;
        }
        cache.put(bookId, catalog);
        return true;
    }

    public void invalidate(String bookId) {
        cache.remove(bookId);
    }

    public void clear() {
        cache.clear();
    }

    public int size() {
        return cache.size();
    }

    public long bytes() {
        return cache.bytes();
    }

    static long sizeOf(ChapterCatalog catalog) {
        long bytes = 64;
        if (catalog != null && catalog.chapters() != null) {
            for (ChapterCatalog.Chapter chapter : catalog.chapters()) {
                bytes += 32L;
                if (chapter.title() != null) {
                    bytes += chapter.title().getBytes(StandardCharsets.UTF_8).length;
                }
            }
        }
        return bytes;
    }
}
