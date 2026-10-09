package xyz.tuchuan.yuejian.query;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.ChapterCache;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;

/**
 * 主人条目详情（§5.3 GET O/entries/{entryId}）与章节按需缓存
 * （GET O/entries/{entryId}/chapters，仅 BOOK）。
 *
 * <p>能力布尔由服务端计算：章节/相似是 BOOK 专属能力，ALBUM/MP 恒 false；
 * 详情/笔记/私人笔记/发布对三类来源恒可用（MP 只有入口说明）。
 * components 状态取自本地证据：有 lastSeenRun → FRESH（附 fetchedAt）；
 * 无 → UNFETCHED。不伪造 STALE/ERROR——这两个状态只能由同步流程落库（T04 口径），
 * 查询侧绝不猜测。
 */
@Component
public class EntryDetailService {

    private final EntryRepository entries;
    private final ChapterCache chapters;
    private final WereadApi api;

    public EntryDetailService(EntryRepository entries, ChapterCache chapters, WereadApi api) {
        this.entries = entries;
        this.chapters = chapters;
        this.api = api;
    }

    /** 详情：条目 + 能力标记 + 组件状态。 */
    public Mono<EntryDetail> detail(String entryId) {
        return entries.require(entryId).flatMap(this::assemble);
    }

    private Mono<EntryDetail> assemble(YuejianEntry entry) {
        boolean book = isBook(entry);
        String bookId = entry.getSpec().getSourceId();
        Mono<Boolean> chaptersCached = book
            ? chapters.get(bookId).hasElement().defaultIfEmpty(false)
            : Mono.just(false);
        return chaptersCached.map(cached -> {
            Map<String, Boolean> capabilities = new LinkedHashMap<>();
            capabilities.put("detail", true);
            capabilities.put("chapters", book);
            capabilities.put("annotations", true);
            capabilities.put("privateNote", true);
            capabilities.put("similar", book);
            capabilities.put("publication", true);

            Map<String, ComponentState> components = new LinkedHashMap<>();
            components.put("detail", stateOf(entry.getSpec().getLastSeenRun(),
                entry.getSpec().getFetchedAt()));
            components.put("chapters", book
                ? (cached
                    ? new ComponentState("FRESH", null, null, null)
                    : new ComponentState("UNFETCHED", null, null, null))
                : new ComponentState("UNFETCHED", null, null, null));
            components.put("annotations", stateOf(entry.getSpec().getLastSeenRun(), null));
            return new EntryDetail(entry, capabilities, components);
        });
    }

    /** 章节目录：仅 BOOK；ALBUM/MP → CAPABILITY_UNAVAILABLE；按需出站+有界缓存。 */
    public Mono<ChapterCatalogView> chapters(String entryId) {
        return entries.require(entryId).flatMap(entry -> {
            if (!isBook(entry)) {
                return Mono.error(new YuejianApiException(ApiErrorCode.CAPABILITY_UNAVAILABLE,
                    "该条目类型（" + entry.getSpec().getSourceType() + "）不提供章节目录"));
            }
            String bookId = entry.getSpec().getSourceId();
            return chapters.get(bookId)
                .map(catalog -> new ChapterCatalogView(catalog, true))
                // defer：缓存命中时绝不调用/订阅上游方法（急切组装会把"没发出的出站"
                // 也计入调用计数，且真实客户端在链组装期就有校验副作用）。
                .switchIfEmpty(Mono.defer(() -> api.chapterInfo(bookId)
                    .map(fresh -> {
                        chapters.put(bookId, fresh);
                        return new ChapterCatalogView(fresh, false);
                    })));
        });
    }

    private static boolean isBook(YuejianEntry entry) {
        return "BOOK".equalsIgnoreCase(entry.getSpec().getSourceType());
    }

    private static ComponentState stateOf(String lastSeenRun, Instant fetchedAt) {
        if (lastSeenRun == null || lastSeenRun.isBlank()) {
            return new ComponentState("UNFETCHED", null, null, null);
        }
        return new ComponentState("FRESH", fetchedAt, "SNAPSHOT", null);
    }

    /** 详情聚合视图。 */
    public record EntryDetail(YuejianEntry entry, Map<String, Boolean> capabilities,
                              Map<String, ComponentState> components) {
    }

    /** 组件状态（§5.3 components.*）。 */
    public record ComponentState(String state, Instant fetchedAt, String completeness,
                                 String lastError) {
    }

    /** 章节目录视图（cacheHit 仅测试断言用，不进 JSON）。 */
    public record ChapterCatalogView(ChapterCatalog catalog, boolean cacheHit) {
    }
}
