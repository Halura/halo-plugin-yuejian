package xyz.tuchuan.yuejian.publication;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.repository.AnnotationRepository;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.PublicationRepository;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.Revisions;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.SourceVisibilityGate;

/** 服务端选源、生成白名单快照、条件写及查询时再次校验当前源。 */
@Component
public class PublicationService {
    private final PublicationRepository publications;
    private final EntryRepository entries;
    private final AnnotationRepository annotations;
    private final StatsRepository stats;
    private final StateRepository states;
    private final SourceVisibilityGate gate;
    private final YuejianConfigService config;
    private final SafeMode safeMode;
    private final Clock clock;

    public PublicationService(PublicationRepository publications, EntryRepository entries,
                              AnnotationRepository annotations, StatsRepository stats,
                              StateRepository states, SourceVisibilityGate gate,
                              YuejianConfigService config, SafeMode safeMode, Clock clock) {
        this.publications = publications;
        this.entries = entries;
        this.annotations = annotations;
        this.stats = stats;
        this.states = states;
        this.gate = gate;
        this.config = config;
        this.safeMode = safeMode;
        this.clock = clock;
    }

    public record Candidate(String kind, String sourceRef, String sourceHash, String entryId,
                            String parentId, YuejianPublication.PublicationSnapshot snapshot,
                            Instant sourceFetchedAt) {
    }

    public record Preview(String kind, String sourceRef, String sourceHash, String parentBookPublicationId,
                          Instant sourceFetchedAt, Map<String, Object> snapshot, String warning) {
    }

    public record Receipt(String publicationId, String revision, String status,
                          Instant publishedAt, Instant updatedAt) {
        static Receipt of(YuejianPublication p) {
            return new Receipt(p.getMetadata().getName(), Revisions.of(p.getMetadata().getVersion()),
                p.getSpec().getStatus(), p.getSpec().getPublishedAt(), p.getSpec().getUpdatedAt());
        }
    }

    public record OwnerItem(String publicationId, String revision, String kind, String status,
                            String sourceRef, String suspendReason, Instant publishedAt) {
        static OwnerItem of(YuejianPublication p) {
            var s = p.getSpec();
            return new OwnerItem(p.getMetadata().getName(), Revisions.of(p.getMetadata().getVersion()),
                s.getKind(), s.getStatus(), s.getSourceRef(), s.getSuspendReason(), s.getPublishedAt());
        }
    }

    public record Page<T>(List<T> items, int page, int size, long total) {
    }

    public Mono<Preview> preview(String kind, String sourceRef, boolean includeProgress) {
        Mono<Boolean> stateFresh = stateFreshness().cache();
        return candidate(kind, sourceRef, includeProgress, stateFresh).map(c -> {
            var ephemeral = publication(c, clock.instant());
            Map<String, Object> snapshot = new LinkedHashMap<>(switch (kind) {
                case YuejianPublication.KIND_BOOK -> PublicProjection.book(ephemeral);
                case YuejianPublication.KIND_ANNOTATION -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("kind", c.snapshot().getSourceKind());
                    view.put("text", c.snapshot().getText());
                    if (c.snapshot().getAbstractText() != null) {
                        view.put("abstract", c.snapshot().getAbstractText());
                    }
                    if (c.snapshot().getChapterTitle() != null) {
                        view.put("chapterTitle", c.snapshot().getChapterTitle());
                    }
                    yield view;
                }
                case YuejianPublication.KIND_STATS -> PublicProjection.stats(ephemeral);
                default -> throw YuejianApiException.validationFailed("不允许发布该来源类型");
            });
            // Preview is a candidate, not yet a publication.
            snapshot.remove("publicationId");
            snapshot.remove("publishedAt");
            return new Preview(kind, sourceRef, c.sourceHash(), c.parentId(),
                c.sourceFetchedAt(), snapshot,
                "公开副本可能已被访客下载，撤回无法追回；统计总量可能包括私密阅读活动");
        });
    }

    public Mono<Receipt> create(String kind, String ref, boolean includeProgress,
                                String expectedHash) {
        String id = StableIds.publicationId(kind, ref);
        // 写前读（T3）：保留墓碑，否则已删的发布记录会被当成"不存在"而 create 撞 409。
        return publications.fetchIncludingDeleted(id).flatMap(ignored -> Mono.<Receipt>error(
                YuejianApiException.versionConflict("发布记录已存在，请用条件更新")))
            .switchIfEmpty(Mono.defer(() -> candidate(kind, ref, includeProgress,
                    stateFreshness().cache())
                .flatMap(c -> {
                    requireHash(c, expectedHash);
                    return publications.create(publication(c, clock.instant())).map(Receipt::of);
                })));
    }

    public Mono<Receipt> update(String id, String kind, String ref, boolean includeProgress,
                                String expectedHash, String revision) {
        if (!StableIds.isValidName(id)) {
            return Mono.error(YuejianApiException.notFound("发布不存在"));
        }
        // 写前读（T3）：条件更新要在墓碑上也保持"已存在 + 版本校验"的修复前行为。
        return publications.fetchIncludingDeleted(id)
            .switchIfEmpty(Mono.error(YuejianApiException.notFound("发布不存在")))
            .flatMap(existing -> {
                if (!ExtensionLiveness.isLive(existing)) {
                    // T4：墓碑上不写业务数据；明确报可重试错误，等 GC 释放 name
                    return Mono.error(YuejianApiException.versionConflict(
                        "发布记录正在删除，请稍后重试"));
                }
                Revisions.requireMatches(revision, existing.getMetadata().getVersion());
                if (!id.equals(StableIds.publicationId(kind, ref))) {
                    return Mono.error(YuejianApiException.validationFailed("发布来源不可变更"));
                }
                return candidate(kind, ref, includeProgress, stateFreshness().cache())
                    .flatMap(c -> {
                    requireHash(c, expectedHash);
                    var spec = existing.getSpec();
                    spec.setSnapshot(c.snapshot());
                    spec.setSourceHash(c.sourceHash());
                    spec.setEntryId(c.entryId());
                    spec.setParentBookPublicationId(c.parentId());
                    spec.setStatus(YuejianPublication.STATUS_PUBLISHED);
                    spec.setSuspendReason(null);
                    spec.setPublishedAt(clock.instant());
                    spec.setUpdatedAt(clock.instant());
                    return publications.update(existing).map(Receipt::of);
                });
            });
    }

    public Mono<Void> withdraw(String id, String revision) {
        if (!StableIds.isValidName(id)) {
            return Mono.error(YuejianApiException.notFound("发布不存在"));
        }
        // 写前读（T3）：撤回是 update，必须看见墓碑（写侧保护见 T4）。
        return publications.fetchIncludingDeleted(id)
            .switchIfEmpty(Mono.error(YuejianApiException.notFound("发布不存在")))
            .flatMap(p -> {
                if (!ExtensionLiveness.isLive(p)) {
                    return Mono.error(YuejianApiException.versionConflict(
                        "发布记录正在删除，请稍后重试"));
                }
                Revisions.requireMatches(revision, p.getMetadata().getVersion());
                p.getSpec().setStatus(YuejianPublication.STATUS_WITHDRAWN);
                p.getSpec().setUpdatedAt(clock.instant());
                return publications.update(p).then();
            });
    }

    public Mono<Page<OwnerItem>> ownerList(String kind, String status, int page, int size) {
        // 全量读取改为按已建索引的 spec.kind / spec.status 在库里过滤；状态新鲜度只读一次。
        Mono<Boolean> stateFresh = stateFreshness().cache();
        return publications.listFiltered(kind, status)
            .concatMap(p -> {
                if (YuejianPublication.KIND_BOOK.equals(p.getSpec().getKind())) {
                    return bookVisible(p, stateFresh).thenReturn(p);
                }
                if (YuejianPublication.KIND_ANNOTATION.equals(p.getSpec().getKind())) {
                    return annotationParent(p, stateFresh).thenReturn(p);
                }
                return Mono.just(p);
            })
            .sort(Comparator.comparing((YuejianPublication p) -> p.getSpec().getPublishedAt(),
                Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(p -> p.getMetadata().getName()))
            .map(OwnerItem::of).collectList().map(all -> slice(all, page, size));
    }

    public Mono<Page<Map<String, Object>>> publicBooks(String q, String status, String sort,
                                                       int page, int size) {
        String query = q == null ? null : q.toLowerCase(java.util.Locale.ROOT);
        Mono<Boolean> stateFresh = stateFreshness().cache();
        return publicEnabled().flatMap(enabled -> enabled
            ? publications.listFiltered(YuejianPublication.KIND_BOOK, null)
                .concatMap(p -> bookVisible(p, stateFresh)
                    .filter(Boolean::booleanValue).map(v -> p))
                .filter(p -> query == null ||
                    Objects.toString(p.getSpec().getSnapshot().getTitle(), "")
                        .toLowerCase(java.util.Locale.ROOT).contains(query))
                .filter(p -> status == null || status.equals(p.getSpec().getSnapshot().getReadingState()))
                .sort(bookOrder(sort))
                .map(PublicProjection::book).collectList().map(all -> slice(all, page, size))
            : Mono.just(new Page<>(List.of(), page, size, 0)));
    }

    public Mono<Map<String, Object>> publicBook(String id) {
        if (id == null || !id.matches("p-[a-f0-9]{64}")) {
            return Mono.error(YuejianApiException.notFound("内容不存在"));
        }
        Mono<Boolean> stateFresh = stateFreshness().cache();
        return publicEnabled().flatMap(enabled -> enabled ? publications.fetch(id)
            .filter(p -> YuejianPublication.KIND_BOOK.equals(p.getSpec().getKind()))
            .flatMap(p -> bookVisible(p, stateFresh).filter(Boolean::booleanValue)
                .map(v -> PublicProjection.book(p))) : Mono.empty())
            .switchIfEmpty(Mono.error(YuejianApiException.notFound("内容不存在")));
    }

    public Mono<Page<Map<String, Object>>> publicAnnotations(String parentId, String kind,
                                                               int page, int size) {
        // A direct child route must not reveal whether an unpublished parent has children.
        Mono<Void> parentCheck = parentId == null ? Mono.empty() : publicBook(parentId).then();
        Mono<Boolean> stateFresh = stateFreshness().cache();
        return parentCheck.then(publicEnabled().flatMap(enabled -> enabled
            ? publications.listFiltered(YuejianPublication.KIND_ANNOTATION, null)
                .filter(p -> parentId == null || parentId.equals(p.getSpec().getParentBookPublicationId()))
                .filter(p -> p.getSpec().getSnapshot() != null)
                .filter(p -> kind == null || kind.equals(p.getSpec().getSnapshot().getSourceKind()))
                .concatMap(p -> annotationParent(p, stateFresh)
                    .map(parent -> PublicProjection.annotation(p, parent)))
                .collectList().map(all -> slice(all, page, size))
            : Mono.just(new Page<>(List.of(), page, size, 0))));
    }

    public Mono<Page<Map<String, Object>>> publicStats(int page, int size) {
        return publicEnabled().flatMap(enabled -> enabled
            ? publications.listFiltered(YuejianPublication.KIND_STATS,
                    YuejianPublication.STATUS_PUBLISHED)
                .sort(Comparator.comparing((YuejianPublication p) -> p.getSpec().getPublishedAt(),
                    Comparator.nullsLast(Comparator.reverseOrder())))
                .map(PublicProjection::stats).collectList().map(all -> slice(all, page, size))
            : Mono.just(new Page<>(List.of(), page, size, 0)));
    }

    private Mono<Candidate> candidate(String kind, String ref, boolean progress,
                                      Mono<Boolean> stateFresh) {
        if (ref == null || ref.isBlank() || ref.length() > 253) {
            return Mono.error(YuejianApiException.validationFailed("sourceRef 不合法"));
        }
        return switch (kind) {
            case YuejianPublication.KIND_BOOK -> entries.fetch(ref)
                .switchIfEmpty(Mono.error(YuejianApiException.notFound("来源不存在")))
                .flatMap(entry -> bookReady(entry, stateFresh).flatMap(ready -> ready
                    ? Mono.just(candidateOf(entry, progress))
                    : bookBlocked(entry, stateFresh).flatMap(reason -> Mono.<Candidate>error(reason))));
            case YuejianPublication.KIND_ANNOTATION -> annotations.fetch(ref)
                .switchIfEmpty(Mono.error(YuejianApiException.notFound("来源不存在")))
                .flatMap(a -> {
                    var s = a.getSpec();
                    if (s == null || !Boolean.TRUE.equals(s.getSourcePresent())
                        || !("HIGHLIGHT".equals(s.getSourceKind()) || "THOUGHT".equals(s.getSourceKind()))
                        || s.getSourceId() == null || s.getEntryId() == null
                        || !ref.equals(StableIds.annotationId(s.getSourceKind(), s.getEntryId(), s.getSourceId()))
                        || s.getSourceHash() == null || s.getText() == null) {
                        return Mono.error(blocked(BLOCKED_ANNOTATION_INCOMPLETE));
                    }
                    String parentId = StableIds.publicationId(YuejianPublication.KIND_BOOK, s.getEntryId());
                    return publications.fetch(parentId)
                        .switchIfEmpty(Mono.error(blocked(BLOCKED_PARENT_MISSING)))
                        .flatMap(parent -> requireParentVisible(parent, stateFresh)
                            .then(Mono.defer(() -> {
                                var snapshot = new YuejianPublication.PublicationSnapshot();
                                snapshot.setSourceKind(s.getSourceKind());
                                snapshot.setText(s.getText());
                                snapshot.setAbstractText(s.getAbstractText());
                                snapshot.setChapterTitle(s.getChapterTitle());
                                return Mono.just(new Candidate(kind, ref, hashAnnotation(snapshot),
                                    s.getEntryId(), parentId, snapshot, a.getSpec().getCreatedAt()));
                            })));
                });
            case YuejianPublication.KIND_STATS -> stats.fetch(StableIds.statsId(ref))
                .switchIfEmpty(Mono.error(YuejianApiException.notFound("来源不存在")))
                .flatMap(s -> {
                    var spec = s.getSpec();
                    if (spec == null || !ref.equals(spec.getPeriodKey())
                        || spec.getFetchedAt() == null || spec.getTotalReadSeconds() == null
                        || (!YuejianReadingStats.MODE_OVERALL.equals(spec.getMode())
                            && (spec.getPeriodStart() == null || spec.getPeriodEnd() == null))) {
                        return Mono.error(blocked(BLOCKED_STATS_INCOMPLETE));
                    }
                    var snapshot = new YuejianPublication.PublicationSnapshot();
                    snapshot.setMode(spec.getMode());
                    snapshot.setPeriodStart(spec.getPeriodStart());
                    snapshot.setPeriodEnd(spec.getPeriodEnd());
                    snapshot.setTotalReadSeconds(spec.getTotalReadSeconds());
                    snapshot.setReadDays(spec.getReadDays());
                    snapshot.setSourceFetchedAt(spec.getFetchedAt());
                    return Mono.just(new Candidate(kind, ref, hashStats(snapshot), null, null,
                        snapshot, spec.getFetchedAt()));
                });
            default -> Mono.error(YuejianApiException.validationFailed("不允许发布该来源类型"));
        };
    }

    /** BOOK 候选快照（{@code includeProgress=false} 时不写进度字段，匿名输出也就没有它们）。 */
    private static Candidate candidateOf(YuejianEntry entry, boolean progress) {
        var s = entry.getSpec();
        var snapshot = new YuejianPublication.PublicationSnapshot();
        snapshot.setTitle(s.getTitle());
        snapshot.setAuthor(s.getAuthor());
        snapshot.setCoverUrl(s.getCoverUrl());
        snapshot.setCategory(s.getCategory());
        snapshot.setIntro(s.getIntro());
        snapshot.setPublisher(s.getPublisher());
        snapshot.setSourceFetchedAt(s.getFetchedAt());
        if (progress) {
            snapshot.setReadingState(s.getReadingState());
            snapshot.setProgressPercent(s.getProgressPercent());
        }
        return new Candidate(YuejianPublication.KIND_BOOK, entry.getMetadata().getName(),
            hashBook(snapshot), entry.getMetadata().getName(), null, snapshot, s.getFetchedAt());
    }

    /**
     * F01：父书必须已发布且此刻可见；不可见时给出**可操作**的分支原因。
     * 仍然只报同一个错误码 409 PUBLICATION_BLOCKED，不加机器字段（契约不变）。
     */
    private Mono<Void> requireParentVisible(YuejianPublication parent, Mono<Boolean> stateFresh) {
        if (!YuejianPublication.STATUS_PUBLISHED.equals(parent.getSpec().getStatus())) {
            return Mono.error(blocked(BLOCKED_PARENT_NOT_VISIBLE));
        }
        return bookVisible(parent, stateFresh).flatMap(visible -> visible
            ? Mono.empty()
            : parentBlockedReason(parent, stateFresh)
                .flatMap(reason -> Mono.<Void>error(blocked(reason))));
    }

    /** 已发布的父书为何不可见：门禁/新鲜度 → 条目本身。 */
    private Mono<String> parentBlockedReason(YuejianPublication parent, Mono<Boolean> stateFresh) {
        if (!gate.isOpen()) {
            return Mono.just(BLOCKED_STALE_OR_GATE_CLOSED);
        }
        String ref = parent.getSpec().getSourceRef();
        return stateFresh.flatMap(fresh -> fresh && ref != null
            ? entries.fetch(ref).map(PublicationService::bookEntryBlockReason)
                .switchIfEmpty(Mono.just(BLOCKED_PARENT_NOT_VISIBLE))
            : Mono.just(BLOCKED_STALE_OR_GATE_CLOSED));
    }

    /** BOOK 为何不能发布：先分门禁/新鲜度，再分条目本身（私密/移出 vs 核查过期）。 */
    private Mono<YuejianApiException> bookBlocked(YuejianEntry entry, Mono<Boolean> stateFresh) {
        if (!gate.isOpen()) {
            return Mono.just(blocked(BLOCKED_STALE_OR_GATE_CLOSED));
        }
        return stateFresh.map(fresh -> blocked(fresh
            ? bookEntryBlockReason(entry)
            : BLOCKED_STALE_OR_GATE_CLOSED));
    }

    /** 书架已新鲜时，条目本身的阻断原因（与 bookSourceValid 的条件一一对应）。 */
    private static String bookEntryBlockReason(YuejianEntry entry) {
        var s = entry.getSpec();
        if (s == null || entry.getMetadata() == null || !"BOOK".equals(s.getSourceType())
            || s.getSourceId() == null
            || !Objects.equals(entry.getMetadata().getName(), StableIds.entryId("BOOK", s.getSourceId()))) {
            return BLOCKED_GENERIC;
        }
        if (!Boolean.TRUE.equals(s.getInShelf()) || !Boolean.FALSE.equals(s.getSourceSecret())) {
            return BLOCKED_SOURCE_PRIVATE_OR_REMOVED;
        }
        // 走到这里说明剩下的是「隐私核查缺失/过期/时间在未来」。
        return BLOCKED_STALE_OR_GATE_CLOSED;
    }

    private Mono<Boolean> bookVisible(YuejianPublication p, Mono<Boolean> stateFresh) {
        if (!YuejianPublication.STATUS_PUBLISHED.equals(p.getSpec().getStatus())
            || !YuejianPublication.KIND_BOOK.equals(p.getSpec().getKind())
            || p.getSpec().getSnapshot() == null || p.getSpec().getSourceRef() == null) {
            return Mono.just(false);
        }
        // A stale complete shelf or closed restart gate is temporary: hide, but do NOT suspend.
        return freshShelf(stateFresh).flatMap(fresh -> {
            if (!fresh) {
                return Mono.just(false);
            }
            return entries.fetch(p.getSpec().getSourceRef())
                .flatMap(entry -> {
                    if (bookSourceValid(entry)) {
                        return Mono.just(true);
                    }
                    if (privacyAgeExpired(entry)) {
                        return Mono.just(false);
                    }
                    return suspend(p, "SOURCE_PRIVATE_OR_REMOVED").thenReturn(false);
                })
                .switchIfEmpty(Mono.defer(() -> suspend(p, "SOURCE_REMOVED").thenReturn(false)));
        });
    }

    private Mono<Boolean> bookReady(YuejianEntry entry, Mono<Boolean> stateFresh) {
        return freshShelf(stateFresh).map(fresh -> fresh && bookSourceValid(entry));
    }

    private boolean privacyAgeExpired(YuejianEntry entry) {
        var s = entry.getSpec();
        if (s == null || s.getPrivacyCheckedAt() == null
            || !Boolean.TRUE.equals(s.getInShelf()) || !Boolean.FALSE.equals(s.getSourceSecret())) {
            return false; // known private / unknown privacy / removed => explicit suspension
        }
        return s.getPrivacyCheckedAt().isBefore(clock.instant().minus(Duration.ofHours(24)));
    }

    private boolean bookSourceValid(YuejianEntry entry) {
        var s = entry.getSpec();
        if (s == null || entry.getMetadata() == null || !"BOOK".equals(s.getSourceType())
            || s.getSourceId() == null
            || !Objects.equals(entry.getMetadata().getName(), StableIds.entryId("BOOK", s.getSourceId()))
            || !Boolean.TRUE.equals(s.getInShelf()) || !Boolean.FALSE.equals(s.getSourceSecret())
            || s.getPrivacyCheckedAt() == null) {
            return false;
        }
        Instant checked = s.getPrivacyCheckedAt();
        return !checked.isBefore(clock.instant().minus(Duration.ofHours(24)))
            && !checked.isAfter(clock.instant());
    }

    /**
     * 门禁判定：部分是内存开关、部分是库里的状态。
     *
     * <p>内存门禁（{@code gate}）<strong>逐条现查</strong>——一次同步在请求进行中开始时必须立刻隐藏，
     * 缓存它会放过合并中的中间态。库里的状态新鲜度则由调用方预先 {@code cache()} 一次后复用
     * （见 {@link #stateFreshness()}），把「每条记录各读一次 YuejianState」收敛成「每个请求读一次」。
     */
    private Mono<Boolean> freshShelf(Mono<Boolean> stateFresh) {
        if (!gate.isOpen()) {
            return Mono.just(false);
        }
        return stateFresh;
    }

    /** 读一次状态资源，判断最近一次完整书架同步是否在 24 小时内且已就绪。 */
    private Mono<Boolean> stateFreshness() {
        Instant now = clock.instant();
        return states.fetch().map(state -> state.getSpec() != null
            && Boolean.TRUE.equals(state.getSpec().getSourceVisibilityReady())
            && state.getSpec().getLastSuccessfulShelfAt() != null
            && !state.getSpec().getLastSuccessfulShelfAt().isBefore(now.minus(Duration.ofHours(24)))
            && !state.getSpec().getLastSuccessfulShelfAt().isAfter(now))
            .defaultIfEmpty(false);
    }

    private Mono<YuejianPublication> annotationParent(YuejianPublication p,
                                                      Mono<Boolean> stateFresh) {
        if (!YuejianPublication.STATUS_PUBLISHED.equals(p.getSpec().getStatus())
            || p.getSpec().getSnapshot() == null || p.getSpec().getSourceRef() == null
            || p.getSpec().getParentBookPublicationId() == null) {
            return Mono.empty();
        }
        return annotations.fetch(p.getSpec().getSourceRef())
            .switchIfEmpty(Mono.defer(() -> suspend(p, "ANNOTATION_SOURCE_REMOVED")
                .then(Mono.empty())))
            .flatMap(a -> {
                var s = a.getSpec();
                boolean intact = s != null && Boolean.TRUE.equals(s.getSourcePresent())
                    && s.getEntryId() != null && s.getSourceId() != null
                    && ("HIGHLIGHT".equals(s.getSourceKind()) || "THOUGHT".equals(s.getSourceKind()))
                    && Objects.equals(p.getSpec().getSourceHash(), hashAnnotation(annotationSnapshot(a)))
                    && Objects.equals(s.getEntryId(), p.getSpec().getEntryId())
                    && Objects.equals(p.getSpec().getSourceRef(),
                        StableIds.annotationId(s.getSourceKind(), s.getEntryId(), s.getSourceId()))
                    && Objects.equals(p.getSpec().getParentBookPublicationId(),
                        StableIds.publicationId(YuejianPublication.KIND_BOOK, s.getEntryId()));
                return intact ? Mono.just(a) : suspend(p, "ANNOTATION_SOURCE_CHANGED").then(Mono.empty());
            })
            .flatMap(a -> publications.fetch(p.getSpec().getParentBookPublicationId())
                .switchIfEmpty(Mono.defer(() -> suspend(p, "PARENT_BOOK_UNAVAILABLE")
                    .then(Mono.empty()))))
            .flatMap(parent -> {
                if (!YuejianPublication.KIND_BOOK.equals(parent.getSpec().getKind())
                    || !Objects.equals(parent.getSpec().getSourceRef(), p.getSpec().getEntryId())) {
                    return suspend(p, "PARENT_BOOK_UNAVAILABLE").then(Mono.empty());
                }
                return bookVisible(parent, stateFresh).flatMap(visible -> visible ? Mono.just(parent)
                    : YuejianPublication.STATUS_SUSPENDED.equals(parent.getSpec().getStatus())
                        || YuejianPublication.STATUS_WITHDRAWN.equals(parent.getSpec().getStatus())
                        ? suspend(p, "PARENT_BOOK_UNAVAILABLE").then(Mono.empty()) : Mono.empty());
            });
    }

    private Mono<Void> suspend(YuejianPublication p, String reason) {
        if (!YuejianPublication.STATUS_PUBLISHED.equals(p.getSpec().getStatus())) {
            return Mono.empty();
        }
        p.getSpec().setStatus(YuejianPublication.STATUS_SUSPENDED);
        p.getSpec().setSuspendReason(reason);
        p.getSpec().setUpdatedAt(clock.instant());
        // A simultaneous owner withdrawal or re-publish wins; the public request still hides this row.
        return publications.update(p).onErrorResume(Retries::isConflict, e -> Mono.empty()).then();
    }

    /**
     * 公开输出总闸：配置开关 <strong>且</strong> 非安全模式。
     *
     * <p>安全模式让本方法恒为 false，从而四个公开入口一次到位地关掉：
     * 列表（books/annotations/summaries）返回空页、详情（books/{id}）走
     * {@code switchIfEmpty} 变成 404「内容不存在」——与"内容本来就不存在"同形，不向访客泄露插件处于何种模式。
     *
     * <p>注意 {@code publicAnnotations} 的父项校验会先调 {@code publicBook}，所以带 publicationId 的
     * 子路由在公开关闭时一直返回 404——这与本方法引入前"publicEnabled=false + 带父项"的行为完全一致，
     * 没有为本期新增额外分支。
     */
    private Mono<Boolean> publicEnabled() {
        if (safeMode.enabled()) {
            return Mono.just(false);
        }
        return config.load().map(settings -> Boolean.TRUE.equals(settings.getPublicEnabled()));
    }

    private static YuejianPublication.PublicationSnapshot annotationSnapshot(YuejianAnnotation a) {
        var snapshot = new YuejianPublication.PublicationSnapshot();
        snapshot.setSourceKind(a.getSpec().getSourceKind());
        snapshot.setText(a.getSpec().getText());
        snapshot.setAbstractText(a.getSpec().getAbstractText());
        snapshot.setChapterTitle(a.getSpec().getChapterTitle());
        return snapshot;
    }

    private static String hashBook(YuejianPublication.PublicationSnapshot s) {
        return digest(s.getTitle(), s.getAuthor(), s.getCoverUrl(), s.getCategory(),
            s.getIntro(), s.getPublisher(), s.getReadingState(), s.getProgressPercent());
    }

    private static String hashAnnotation(YuejianPublication.PublicationSnapshot s) {
        return digest(s.getSourceKind(), s.getText(), s.getAbstractText(), s.getChapterTitle());
    }

    private static String hashStats(YuejianPublication.PublicationSnapshot s) {
        return digest(s.getMode(), s.getPeriodStart(), s.getPeriodEnd(), s.getTotalReadSeconds(),
            s.getReadDays(), s.getSourceFetchedAt());
    }

    /**
     * 把一组字段拼成稳定指纹。
     *
     * <p>编码是<strong>长度前缀</strong>形式（{@code value:<长度>:<内容>}，null 为 {@code null:0:}），
     * 而不是用分隔符直接拼接：字段边界由长度唯一确定，所以内容本身带冒号、数字，
     * 甚至带 {@code value:} 字面量都不会造成歧义——不同的字段列表拼不出同一个字符串。
     *
     * <p>编码格式与哈希算法属于对外契约（已入库的 {@code spec.sourceHash} 都是这么算出来的），
     * 改动会让存量发布记录的来源哈希对不上，因此<strong>不可随手修改</strong>。
     *
     * <p>包内可见而非 {@code private}：这条「无歧义」性质由
     * {@code PublicationServiceTest#digestEncodingIsUnambiguous} 钉住。
     */
    static String digest(Object... values) {
        StringBuilder b = new StringBuilder();
        for (Object value : values) {
            String text = value == null ? "" : value.toString();
            b.append(value == null ? "null:" : "value:").append(text.length()).append(':').append(text);
        }
        return StableIds.sha256Hex(b.toString());
    }

    private static void requireHash(Candidate candidate, String expected) {
        if (!candidate.sourceHash().equals(expected)) {
            throw new YuejianApiException(ApiErrorCode.SOURCE_CHANGED, "来源已变更，请重新预览");
        }
    }

    /**
     * F01：仍只报同一个错误码 409 {@code PUBLICATION_BLOCKED}，但不同阻断分支给**可操作**的 message。
     *
     * <p>这些文案只出现在主人发布端点（preview/create/update）的错误体里；匿名只读响应体不变。
     * 不新增错误码、不增加机器可判定的 reason 字段（那属契约变更，需另提 CCP）。
     */
    static final String BLOCKED_PARENT_MISSING =
        "父书尚未发布：请先在本页确认并发布父书，然后重新预览并发布这条摘录。";
    static final String BLOCKED_PARENT_NOT_VISIBLE =
        "父书发布当前不可见（已撤回/已挂起，或其书籍记录已不存在）：请重新发布父书（需重新预览确认），再发布这条摘录。";
    static final String BLOCKED_SOURCE_PRIVATE_OR_REMOVED =
        "来源当前为私密或已移出书架：请到书架页确认该书在架且非私密；必要时执行一次「同步书架」后重新预览。";
    static final String BLOCKED_STALE_OR_GATE_CLOSED =
        "隐私核查已过期或完整书架核查未完成（例如插件刚重启）：请到书架页执行「同步书架」，等作业成功后再重新预览发布。";
    static final String BLOCKED_ANNOTATION_INCOMPLETE =
        "标注来源信息不完整（正文或来源哈希缺失）：请先「抓取本书笔记」补齐缓存，再重新预览发布。";
    static final String BLOCKED_STATS_INCOMPLETE =
        "统计周期数据不完整：请先在阅读足迹页同步阅读数据，再重新预览发布。";
    static final String BLOCKED_GENERIC =
        "来源未通过公开核查：请检查来源是否仍在书架、父书是否已发布，以及完整书架核查是否已成功。";

    private static YuejianApiException blocked(String message) {
        return new YuejianApiException(ApiErrorCode.PUBLICATION_BLOCKED, message);
    }

    private static YuejianPublication publication(Candidate c, Instant now) {
        var p = new YuejianPublication();
        var m = new Metadata();
        m.setName(StableIds.publicationId(c.kind(), c.sourceRef()));
        p.setMetadata(m);
        var s = new YuejianPublication.YuejianPublicationSpec();
        s.setKind(c.kind());
        s.setSourceRef(c.sourceRef());
        s.setEntryId(c.entryId());
        s.setParentBookPublicationId(c.parentId());
        s.setSnapshot(c.snapshot());
        s.setSourceHash(c.sourceHash());
        s.setStatus(YuejianPublication.STATUS_PUBLISHED);
        s.setPublishedAt(now);
        s.setUpdatedAt(now);
        p.setSpec(s);
        return p;
    }

    private static Comparator<YuejianPublication> bookOrder(String sort) {
        if ("title".equals(sort)) {
            return Comparator.comparing(p -> Objects.toString(p.getSpec().getSnapshot().getTitle(), ""));
        }
        if ("progress".equals(sort)) {
            return Comparator.comparing((YuejianPublication p) ->
                p.getSpec().getSnapshot().getProgressPercent(), Comparator.nullsLast(Comparator.reverseOrder()));
        }
        return Comparator.comparing((YuejianPublication p) -> p.getSpec().getPublishedAt(),
            Comparator.nullsLast(Comparator.reverseOrder()));
    }

    private static <T> Page<T> slice(List<T> all, int page, int size) {
        int from = (int) Math.min((long) (page - 1) * size, all.size());
        return new Page<>(all.subList(from, Math.min(from + size, all.size())), page, size, all.size());
    }
}
