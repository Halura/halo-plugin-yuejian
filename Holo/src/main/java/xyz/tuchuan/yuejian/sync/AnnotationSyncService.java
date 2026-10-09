package xyz.tuchuan.yuejian.sync;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.repository.AnnotationRepository;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.weread.CursorPager;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.BookmarkList;
import xyz.tuchuan.yuejian.weread.dto.MyReviews;

/**
 * 单本书的划线/想法同步（§4.3-⑧：笔记正文按打开书籍加载；§4.3 划线合并规则）。
 *
 * <p><strong>合并规则（不假成功）</strong>：
 * <ul>
 *   <li>逐页 upsert，稳定 name（{@code a-<sha256(sourceKind:entryId:sourceId)>}）保证重复同步不产生重复记录；</li>
 *   <li><strong>UPSERT_ONLY（F04-R1-F01；weread-contract.md §9-①、计划 §4.3）</strong>：
 *       T03 未证明来源接口返回「完整快照」，因此本服务<strong>绝不推断删除</strong>：
 *       只逐页 upsert，不调用 {@code markAbsent}，旧记录的 {@code sourcePresent} 一律保持原值，
 *       删除状态<strong>未核实</strong>（界面按「已缓存内容，删除状态未核实」展示）。
 *       将来真实只读调用证明完整性后，才可在「完整快照 + 全部分页成功」前置下引入缺失标记；</li>
 *   <li>任何一步失败 → 组件 FAILED（同步记录数照实报，便于用户判断）。</li>
 * </ul>
 *
 * <p>字段映射：{@code text}=原文/划线正文、{@code abstractText}=想法正文（§2.4「想法有 abstract 时
 * 展示原文+想法」），划线条目没有想法。
 */
@Component
public class AnnotationSyncService {

    static final Set<String> HIGHLIGHT_FIELDS = Set.of(
        "entryId", "sourceKind", "sourceId", "text", "chapterUid", "chapterTitle", "range",
        "createdAt", "sourceHash", "sourcePresent", "lastSeenRun");

    static final Set<String> THOUGHT_FIELDS = Set.of(
        "entryId", "sourceKind", "sourceId", "text", "abstractText", "chapterUid",
        "chapterTitle", "range", "createdAt", "sourceHash", "sourcePresent", "lastSeenRun");

    private final WereadApi api;
    private final AnnotationRepository annotations;

    public AnnotationSyncService(WereadApi api, AnnotationRepository annotations) {
        this.api = api;
        this.annotations = annotations;
    }

    public Mono<ComponentOutcome> sync(String entryId, String bookId, String runId, Instant now) {
        Counters counters = new Counters();
        // UPSERT_ONLY（F04-R1-F01）：T03 未证明来源返回完整快照，绝不用「本页没出现」
        // 推断上游删除——不调用 markAbsent，旧记录 sourcePresent 保持原值。
        return bookmarks(entryId, bookId, runId, now, counters)
            .then(Mono.defer(() -> reviews(entryId, bookId, runId, now, counters, new CursorPager())))
            .then(Mono.fromSupplier(() -> done(counters)))
            .onErrorResume(throwable -> Mono.just(ComponentOutcome.failed(
                SyncComponent.ANNOTATIONS, counters.written.get(),
                ComponentOutcome.describe(throwable) + "（已写入 " + counters.written.get()
                    + " 条，本轮未完成的分页未同步）")));
    }

    private Mono<Void> bookmarks(String entryId, String bookId, String runId, Instant now,
        Counters counters) {
        return api.bookmarkList(bookId)
            .flatMap(list -> {
                List<BookmarkList.Bookmark> items = list.deduplicated();
                counters.pages++;
                return Flux.fromIterable(items)
                    .concatMap(bookmark -> upsertBookmark(entryId, list, bookmark, runId, now,
                        counters))
                    .then();
            });
    }

    private Mono<Void> upsertBookmark(String entryId, BookmarkList list,
        BookmarkList.Bookmark bookmark, String runId, Instant now, Counters counters) {
        if (bookmark == null || bookmark.bookmarkId() == null) {
            return Mono.empty();
        }
        String name = StableIds.annotationId(YuejianAnnotation.SOURCE_KIND_HIGHLIGHT, entryId,
            bookmark.bookmarkId());
        YuejianAnnotation.YuejianAnnotationSpec patch = new YuejianAnnotation.YuejianAnnotationSpec();
        patch.setEntryId(entryId);
        patch.setSourceKind(YuejianAnnotation.SOURCE_KIND_HIGHLIGHT);
        patch.setSourceId(bookmark.bookmarkId());
        patch.setText(bookmark.markText());
        patch.setChapterUid(bookmark.chapterUid() == null ? null
            : String.valueOf(bookmark.chapterUid()));
        patch.setChapterTitle(list.chapterTitle(bookmark.chapterUid()));
        patch.setRange(bookmark.range());
        patch.setCreatedAt(instant(bookmark.createTime()));
        patch.setSourceHash(StableIds.sha256Hex(bookmark.markText()));
        patch.setSourcePresent(true);
        patch.setLastSeenRun(runId);
        return annotations.upsert(name, patch, HIGHLIGHT_FIELDS)
            .doOnNext(written -> counters.written.incrementAndGet())
            .then();
    }

    private Mono<Void> reviews(String entryId, String bookId, String runId, Instant now,
        Counters counters, CursorPager pager) {
        return api.myReviews(bookId, pager.current())
            .flatMap(my -> {
                counters.pages++;
                List<MyReviews.Review> items = my.reviews() == null ? List.of() : my.reviews();
                return Flux.fromIterable(items)
                    .concatMap(review -> upsertReview(entryId, review, runId, now, counters))
                    .then(Mono.defer(() -> {
                        if (!my.hasNextPage()) {
                            return Mono.empty();
                        }
                        if (!pager.accept(my.nextCursor())) {
                            return Mono.error(new SyncProtocolException(
                                "想法分页声明还有下一页但游标未前进（"
                                    + pager.describe().orElse("无游标") + "）"));
                        }
                        return reviews(entryId, bookId, runId, now, counters, pager);
                    }));
            });
    }

    private Mono<Void> upsertReview(String entryId, MyReviews.Review review, String runId,
        Instant now, Counters counters) {
        if (review == null || review.reviewId() == null) {
            return Mono.empty();
        }
        String name = StableIds.annotationId(YuejianAnnotation.SOURCE_KIND_THOUGHT, entryId,
            review.reviewId());
        YuejianAnnotation.YuejianAnnotationSpec patch = new YuejianAnnotation.YuejianAnnotationSpec();
        patch.setEntryId(entryId);
        patch.setSourceKind(YuejianAnnotation.SOURCE_KIND_THOUGHT);
        patch.setSourceId(review.reviewId());
        patch.setText(review.abstractText());
        patch.setAbstractText(review.content());
        patch.setChapterUid(review.chapterUid() == null ? null : String.valueOf(review.chapterUid()));
        patch.setChapterTitle(review.chapterName());
        patch.setRange(review.range());
        patch.setCreatedAt(instant(review.createTime()));
        patch.setSourceHash(StableIds.sha256Hex(review.content()));
        patch.setSourcePresent(true);
        patch.setLastSeenRun(runId);
        return annotations.upsert(name, patch, THOUGHT_FIELDS)
            .doOnNext(written -> counters.written.incrementAndGet())
            .then();
    }

    private static ComponentOutcome done(Counters counters) {
        String message = "划线/想法已同步（页数 " + counters.pages + "，写入 " + counters.written.get()
            + " 条；UPSERT_ONLY：未推断删除，旧记录删除状态未核实）";
        if (counters.failed.get() > 0) {
            return ComponentOutcome.failed(SyncComponent.ANNOTATIONS, counters.written.get(),
                message + "，其中 " + counters.failed.get() + " 条失败");
        }
        return ComponentOutcome.succeeded(SyncComponent.ANNOTATIONS, counters.written.get(), message);
    }

    private static Instant instant(Long epochSeconds) {
        return epochSeconds == null ? null : Instant.ofEpochSecond(epochSeconds);
    }

    private static final class Counters {
        private final AtomicInteger written = new AtomicInteger();
        private final AtomicInteger failed = new AtomicInteger();
        private int pages;
    }
}
