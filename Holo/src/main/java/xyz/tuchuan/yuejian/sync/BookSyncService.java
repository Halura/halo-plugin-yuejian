package xyz.tuchuan.yuejian.sync;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.WereadException;
import xyz.tuchuan.yuejian.weread.dto.BookDetail;

/**
 * 单本书同步作业（§4.3 第 6 步；§5.3 组件只允许 DETAIL/PROGRESS/ANNOTATIONS）。
 *
 * <p>DETAIL：{@code /book/info} 写基础字段并加载章节目录进内存缓存；
 * PROGRESS：复用 {@link ProgressRefreshService} 的 24 小时新鲜度规则；
 * ANNOTATIONS：见 {@link AnnotationSyncService}。
 */
@Component
public class BookSyncService {

    static final Set<String> DETAIL_FIELDS = Set.of(
        "title", "author", "coverUrl", "category", "intro", "publisher", "isbn", "rating",
        "fetchedAt", "lastSeenRun");

    private final WereadApi api;
    private final EntryRepository entries;
    private final ProgressRefreshService progressRefresh;
    private final AnnotationSyncService annotationSync;
    private final ChapterCache chapterCache;

    public BookSyncService(WereadApi api, EntryRepository entries,
        ProgressRefreshService progressRefresh, AnnotationSyncService annotationSync,
        ChapterCache chapterCache) {
        this.api = api;
        this.entries = entries;
        this.progressRefresh = progressRefresh;
        this.annotationSync = annotationSync;
        this.chapterCache = chapterCache;
    }

    public Mono<RunResult> sync(String entryId, List<String> components, String runId, Instant now) {
        List<String> requested = components == null || components.isEmpty()
            ? List.of(SyncComponent.DETAIL, SyncComponent.PROGRESS, SyncComponent.ANNOTATIONS)
            : List.copyOf(components);
        for (String component : requested) {
            if (!SyncComponent.isBookAllowed(component)) {
                return Mono.error(YuejianApiException.validationFailed(
                    "单书同步不支持组件：" + component + "（只允许 DETAIL/PROGRESS/ANNOTATIONS）"));
            }
        }
        return entries.require(entryId)
            .onErrorResume(YuejianApiException.class,
                error -> Mono.error(error.code() == xyz.tuchuan.yuejian.support.ApiErrorCode.NOT_FOUND
                    ? YuejianApiException.validationFailed("条目不存在：" + entryId) : error))
            .flatMap(entry -> {
                if (entry.getSpec() == null || !ShelfItem.TYPE_BOOK.equals(entry.getSpec().getSourceType())
                    || entry.getSpec().getSourceId() == null) {
                    return Mono.error(YuejianApiException.validationFailed(
                        "只有书架书籍（BOOK）可以执行单书同步：" + entryId));
                }
                String bookId = entry.getSpec().getSourceId();
                return runComponents(entry, bookId, requested, runId, now);
            });
    }

    private Mono<RunResult> runComponents(YuejianEntry entry, String bookId,
        List<String> requested, String runId, Instant now) {
        Mono<List<ComponentOutcome>> chain = Mono.fromSupplier(() -> new java.util.ArrayList<ComponentOutcome>());
        for (String component : requested) {
            chain = chain.flatMap(outcomes -> outcomeFor(component, entry, bookId, runId, now)
                .doOnNext(outcomes::add).thenReturn(outcomes));
        }
        return chain.map(outcomes -> RunResult.of(outcomes, (String) null));
    }

    private Mono<ComponentOutcome> outcomeFor(String component, YuejianEntry entry, String bookId,
        String runId, Instant now) {
        return switch (component) {
            case SyncComponent.DETAIL -> detail(entry, bookId, runId, now);
            case SyncComponent.PROGRESS -> progressRefresh.refreshOne(
                    entry.getMetadata().getName(), runId, now)
                .then(Mono.fromSupplier(() -> ComponentOutcome.succeeded(SyncComponent.PROGRESS, 1,
                    "阅读进度已刷新")))
                .onErrorResume(throwable -> Mono.just(ComponentOutcome.failed(
                    SyncComponent.PROGRESS, 0, ComponentOutcome.describe(throwable))));
            case SyncComponent.ANNOTATIONS -> annotationSync.sync(
                entry.getMetadata().getName(), bookId, runId, now);
            default -> Mono.just(ComponentOutcome.skipped(component, "未知组件，未执行"));
        };
    }

    private Mono<ComponentOutcome> detail(YuejianEntry entry, String bookId, String runId,
        Instant now) {
        String entryId = entry.getMetadata().getName();
        return api.bookInfo(bookId)
            .filter(Objects::nonNull)
            .switchIfEmpty(Mono.error(WereadException.badResponse("book/info 未返回书籍信息")))
            .flatMap(info -> entries.mergeFromSource(entryId, detailSpec(info, runId, now),
                DETAIL_FIELDS))
            .flatMap(written -> api.chapterInfo(bookId)
                .doOnNext(catalog -> chapterCache.put(bookId, catalog))
                .thenReturn(written))
            .map(written -> ComponentOutcome.succeeded(SyncComponent.DETAIL, 1,
                "书籍详情已刷新，字段 " + written))
            .onErrorResume(throwable -> Mono.just(ComponentOutcome.failed(SyncComponent.DETAIL, 0,
                ComponentOutcome.describe(throwable))));
    }

    private static YuejianEntry.YuejianEntrySpec detailSpec(BookDetail info, String runId,
        Instant now) {
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setTitle(info.title());
        spec.setAuthor(info.author());
        spec.setCoverUrl(info.cover());
        spec.setCategory(info.category());
        spec.setIntro(info.intro());
        spec.setPublisher(info.publisher());
        spec.setIsbn(info.isbn());
        spec.setRating(info.newRating());
        spec.setFetchedAt(now);
        spec.setLastSeenRun(runId);
        return spec;
    }
}
