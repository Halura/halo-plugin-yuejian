package xyz.tuchuan.yuejian.sync;

import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.weread.CursorPager;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.NotebookOverview;

/**
 * §4.3-⑦：按真实游标完整拉取 {@code /user/notebooks}，<strong>只更新计数</strong>。
 *
 * <p>要点：
 * <ul>
 *   <li>必须翻完所有页才算成功；任何一页失败都不能用「第一页」生成总览
 *       （否则"笔记为 0"会把已有计数盖成 0）；</li>
 *   <li>书目 ID 走稳定 ID（{@code e-<sha256>}），重复同步不会产生第二条条目；</li>
 *   <li>书架外但有笔记的书也会建条目（便于展示"有笔记但已移出书架"），
 *       但走 {@code upsertFromSource}，<strong>不可能</strong>写入
 *       {@code inShelf/sourceSecret/privacyCheckedAt}，因此不计入书架总量（§2.2）；</li>
 *   <li>计数映射（§2.4 口径）：{@code highlightCount}←上游 noteCount（划线数）、
 *       {@code thoughtCount}←上游 reviewCount（想法数）、{@code bookmarkCount}←上游
 *       bookmarkCount（书签数，只作数量统计）；上游 noteSum=三者合计不落库。</li>
 * </ul>
 */
@Component
public class NotebooksSyncService {

    /** 只写计数与来源字段；隐私三字段不在列表内（入口本身也禁止）。 */
    static final Set<String> FIELDS = Set.of(
        "bookmarkCount", "highlightCount", "thoughtCount", "fetchedAt", "lastSeenRun");

    private final WereadApi api;
    private final EntryRepository entries;

    public NotebooksSyncService(WereadApi api, EntryRepository entries) {
        this.api = api;
        this.entries = entries;
    }

    public Mono<ComponentOutcome> sync(String runId, Instant now) {
        return page(new CursorPager(), new Counters(), runId, now)
            .onErrorResume(throwable -> Mono.just(ComponentOutcome.failed(
                SyncComponent.NOTEBOOKS, 0, ComponentOutcome.describe(throwable))));
    }

    private Mono<ComponentOutcome> page(CursorPager pager, Counters counters, String runId,
        Instant now) {
        return api.notebooks(pager.current())
            .flatMap(overview -> {
                counters.pages++;
                return Flux.fromIterable(overview.books())
                    .concatMap(notebook -> writeCounts(notebook, runId, now, counters))
                    .then(Mono.defer(() -> {
                        if (!overview.hasNextPage()) {
                            return Mono.just(done(counters, "笔记本概览已完整拉取"));
                        }
                        if (!pager.accept(overview.nextCursor())) {
                            return Mono.just(ComponentOutcome.failed(SyncComponent.NOTEBOOKS,
                                counters.updated.get(),
                                "协议错误：笔记本概览声明还有下一页但游标未前进（"
                                    + pager.describe().orElse("无游标") + "）"));
                        }
                        return page(pager, counters, runId, now);
                    }));
            });
    }

    private Mono<Void> writeCounts(NotebookOverview.Notebook notebook, String runId, Instant now,
        Counters counters) {
        if (notebook == null || notebook.bookId() == null) {
            return Mono.empty();
        }
        String entryId = StableIds.entryId(ShelfItem.TYPE_BOOK, notebook.bookId());
        return entries.upsertFromSource(entryId, spec -> {
            spec.setSourceType(ShelfItem.TYPE_BOOK);
            spec.setSourceId(notebook.bookId());
            spec.setHighlightCount(notebook.noteCount());
            spec.setThoughtCount(notebook.reviewCount());
            spec.setBookmarkCount(notebook.bookmarkCount());
            spec.setFetchedAt(now);
            spec.setLastSeenRun(runId);
        }).doOnNext(ignored -> counters.updated.incrementAndGet()).then();
    }

    private static ComponentOutcome done(Counters counters, String prefix) {
        return ComponentOutcome.succeeded(SyncComponent.NOTEBOOKS, counters.updated.get(),
            prefix + "（页数 " + counters.pages + "，更新 " + counters.updated.get() + " 条）");
    }

    private static final class Counters {
        private final java.util.concurrent.atomic.AtomicInteger updated =
            new java.util.concurrent.atomic.AtomicInteger();
        private int pages;
    }
}
