package xyz.tuchuan.yuejian.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.AnnotationRepository;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.PublicationRepository;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.SourceVisibilityGate;

class PublicationServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");
    private static final String BOOK = StableIds.entryId("BOOK", "synthetic-1");
    private static final String BOOK_PUBLICATION = StableIds.publicationId("BOOK", BOOK);
    private static final String ANNOTATION = StableIds.annotationId("HIGHLIGHT", BOOK, "mark-1");

    private PublicationRepository publications;
    private EntryRepository entries;
    private AnnotationRepository annotations;
    private StatsRepository stats;
    private StateRepository states;
    private SourceVisibilityGate gate;
    private YuejianConfigService config;
    private SafeMode safeMode;
    private PublicationService service;

    @BeforeEach
    void setup() {
        publications = mock(PublicationRepository.class);
        entries = mock(EntryRepository.class);
        annotations = mock(AnnotationRepository.class);
        stats = mock(StatsRepository.class);
        states = mock(StateRepository.class);
        gate = new SourceVisibilityGate();
        config = mock(YuejianConfigService.class);
        when(config.load()).thenAnswer(invocation -> Mono.just(settings(true)));
        when(states.fetch()).thenAnswer(invocation -> Mono.just(state(NOW)));
        when(entries.fetch(BOOK)).thenAnswer(invocation -> Mono.just(book(false, true)));
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(invocation -> Mono.empty());
        // T3 拆分仓储 API 后：create/update/withdraw 属"写前读"，走 fetchIncludingDeleted。
        when(publications.fetchIncludingDeleted(anyString()))
            .thenAnswer(invocation -> Mono.empty());
        when(publications.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        safeMode = mock(SafeMode.class);
        service = new PublicationService(publications, entries, annotations, stats,
            states, gate, config, safeMode, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void bookRequiresFullFreshVerifiedShelfAndNeverLeaksPrivateFields() {
        assertCode(ApiErrorCode.PUBLICATION_BLOCKED,
            () -> service.preview("BOOK", BOOK, false).block());
        gate.open();
        var preview = service.preview("BOOK", BOOK, false).block();
        assertThat(preview).isNotNull();
        assertThat(preview.snapshot()).containsEntry("title", "合成书📚")
            .doesNotContainKeys("sourceRef", "sourceSecret", "readingState", "progressPercent",
                "publicationId", "publishedAt", "privateNote", "ownerUsername");
        assertThat(preview.warning()).contains("私密阅读活动");
        assertCode(ApiErrorCode.SOURCE_CHANGED,
            () -> service.create("BOOK", BOOK, false, "a".repeat(64)).block());
        when(publications.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        var result = service.create("BOOK", BOOK, false, preview.sourceHash()).block();
        assertThat(result).isNotNull();
        assertThat(result.publicationId()).isEqualTo(BOOK_PUBLICATION);
        verify(publications).create(any());
    }

    @Test
    void privateBookAndStaleShelfFailClosedAndRestoreOnlyAfterFreshSync() {
        gate.open();
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(true, true)));
        assertCode(ApiErrorCode.PUBLICATION_BLOCKED,
            () -> service.preview("BOOK", BOOK, false).block());
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(false, true)));
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW.minusSeconds(86401))));
        assertCode(ApiErrorCode.PUBLICATION_BLOCKED,
            () -> service.preview("BOOK", BOOK, false).block());
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW)));
        assertThat(service.preview("BOOK", BOOK, false).block()).isNotNull();
    }

    @Test
    void privateChangePersistsSuspensionButFreshnessTimeoutDoesNot() {
        gate.open();
        var published = bookPublication();
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(inv -> Mono.just(published));
        assertThat(service.publicBook(BOOK_PUBLICATION).block()).containsEntry("title", "合成书📚");
        assertThat(published.getSpec().getStatus()).isEqualTo(YuejianPublication.STATUS_PUBLISHED);
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW.minusSeconds(86401))));
        assertCode(ApiErrorCode.NOT_FOUND, () -> service.publicBook(BOOK_PUBLICATION).block());
        assertThat(published.getSpec().getStatus()).isEqualTo(YuejianPublication.STATUS_PUBLISHED);
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW)));
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(true, true)));
        assertCode(ApiErrorCode.NOT_FOUND, () -> service.publicBook(BOOK_PUBLICATION).block());
        assertThat(published.getSpec().getStatus()).isEqualTo(YuejianPublication.STATUS_SUSPENDED);
        assertThat(published.getSpec().getSuspendReason()).isEqualTo("SOURCE_PRIVATE_OR_REMOVED");
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(false, true)));
        assertCode(ApiErrorCode.NOT_FOUND, () -> service.publicBook(BOOK_PUBLICATION).block());
    }

    @Test
    void forgedNoteAndMissingParentAnnotationCannotPublish() {
        gate.open();
        assertCode(ApiErrorCode.VALIDATION_FAILED,
            () -> service.preview("PRIVATE_NOTE", BOOK, false).block());
        when(annotations.fetch(ANNOTATION)).thenAnswer(inv -> Mono.just(annotation(true, "逐字内容")));
        assertCode(ApiErrorCode.PUBLICATION_BLOCKED,
            () -> service.preview("ANNOTATION", ANNOTATION, false).block());
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(inv -> Mono.just(bookPublication()));
        var preview = service.preview("ANNOTATION", ANNOTATION, false).block();
        assertThat(preview.snapshot()).containsEntry("text", "逐字内容")
            .doesNotContainKeys("sourceRef", "entryId", "ownerUsername");
        when(annotations.fetch(ANNOTATION)).thenAnswer(inv -> Mono.just(annotation(false, "逐字内容")));
        assertCode(ApiErrorCode.PUBLICATION_BLOCKED,
            () -> service.preview("ANNOTATION", ANNOTATION, false).block());
    }

    @Test
    void changedAnnotationTextSuspendsVisitorWithoutMutatingSnapshot() {
        gate.open();
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(inv -> Mono.just(bookPublication()));
        when(annotations.fetch(ANNOTATION)).thenAnswer(inv -> Mono.just(annotation(true, "初始📜")));
        var preview = service.preview("ANNOTATION", ANNOTATION, false).block();
        var published = annotationPublication(preview.sourceHash(), "初始📜");
        when(publications.listFiltered("ANNOTATION", null))
            .thenAnswer(inv -> Flux.just(published));
        assertThat(service.publicAnnotations(null, null, 1, 10).block().total()).isEqualTo(1);
        when(annotations.fetch(ANNOTATION)).thenAnswer(inv -> Mono.just(annotation(true, "上游改变")));
        assertThat(service.publicAnnotations(null, null, 1, 10).block().total()).isZero();
        assertThat(published.getSpec().getStatus()).isEqualTo(YuejianPublication.STATUS_SUSPENDED);
        assertThat(published.getSpec().getSuspendReason()).isEqualTo("ANNOTATION_SOURCE_CHANGED");
        assertThat(published.getSpec().getSnapshot().getText()).isEqualTo("初始📜");
    }

    @Test
    void filterBeforePaginationAndIndependentStatistics() {
        gate.open();
        var visible = bookPublication();
        var hidden = bookPublication();
        hidden.getMetadata().setName("p-" + "b".repeat(64));
        hidden.getSpec().setStatus(YuejianPublication.STATUS_WITHDRAWN);
        when(publications.listFiltered("BOOK", null)).thenAnswer(inv -> Flux.just(hidden, visible));
        assertThat(service.publicBooks(null, null, "published", 1, 1).block().total()).isEqualTo(1);
        assertThat(visible.getSpec().getStatus()).isEqualTo(YuejianPublication.STATUS_PUBLISHED);
        when(config.load()).thenAnswer(inv -> Mono.just(settings(false)));
        assertThat(service.publicBooks(null, null, "published", 1, 1).block().total()).isZero();
        when(config.load()).thenAnswer(inv -> Mono.just(settings(true)));
        gate.close();
        var statsPublication = statsPublication();
        when(publications.listFiltered("STATS", YuejianPublication.STATUS_PUBLISHED))
            .thenAnswer(inv -> Flux.just(statsPublication));
        var result = service.publicStats(1, 10).block();
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items().getFirst()).containsEntry("totalReadSeconds", 4321L)
            .doesNotContainKeys("sourceRef", "entryId", "privateNote", "buckets", "readSummary");
    }

    @Test
    @DisplayName("安全模式：同一份数据在公开端立刻不可见——列表为空、详情 404")
    void safeModeClosesAllPublicOutput() {
        gate.open();
        var published = bookPublication();
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(inv -> Mono.just(published));
        when(publications.listFiltered("BOOK", null)).thenAnswer(inv -> Flux.just(published));

        // 安全模式关闭时：公开可见（说明数据本身是可见的）
        assertThat(service.publicBooks(null, null, "published", 1, 10).block().total()).isEqualTo(1);
        assertThat(service.publicBook(BOOK_PUBLICATION).block()).isNotNull();

        // 打开安全模式：同一份数据立刻关掉，且详情 404 与"内容不存在"同形
        when(safeMode.enabled()).thenReturn(true);
        assertThat(service.publicBooks(null, null, "published", 1, 10).block().total()).isZero();
        assertThat(service.publicAnnotations(null, null, 1, 10).block().total()).isZero();
        assertThat(service.publicStats(1, 10).block().total()).isZero();
        assertCode(ApiErrorCode.NOT_FOUND, () -> service.publicBook(BOOK_PUBLICATION).block());
    }

    @Test
    @DisplayName("F01：同一错误码下按分支给可操作 message（父书/来源/核查/标注）")
    void blockedMessagesAreBranchSpecific() {
        // 1) 插件刚重启（内存门禁关）
        assertBlocked(PublicationService.BLOCKED_STALE_OR_GATE_CLOSED,
            () -> service.preview("BOOK", BOOK, false).block());

        gate.open();
        // 2) 来源私密 / 已移出书架
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(true, true)));
        assertBlocked(PublicationService.BLOCKED_SOURCE_PRIVATE_OR_REMOVED,
            () -> service.preview("BOOK", BOOK, false).block());
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(false, false)));
        assertBlocked(PublicationService.BLOCKED_SOURCE_PRIVATE_OR_REMOVED,
            () -> service.preview("BOOK", BOOK, false).block());

        // 3) 隐私核查过期
        var expired = book(false, true);
        expired.getSpec().setPrivacyCheckedAt(NOW.minusSeconds(25 * 3600));
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(expired));
        assertBlocked(PublicationService.BLOCKED_STALE_OR_GATE_CLOSED,
            () -> service.preview("BOOK", BOOK, false).block());

        // 4) 完整书架核查过期
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(false, true)));
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW.minusSeconds(86401))));
        assertBlocked(PublicationService.BLOCKED_STALE_OR_GATE_CLOSED,
            () -> service.preview("BOOK", BOOK, false).block());
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW)));

        // 5) 标注来源不完整（sourcePresent=false）
        when(annotations.fetch(ANNOTATION)).thenAnswer(inv -> Mono.just(annotation(false, "x")));
        assertBlocked(PublicationService.BLOCKED_ANNOTATION_INCOMPLETE,
            () -> service.preview("ANNOTATION", ANNOTATION, false).block());

        // 6) 父书尚未发布（发布记录不存在）
        when(annotations.fetch(ANNOTATION)).thenAnswer(inv -> Mono.just(annotation(true, "逐字内容")));
        assertBlocked(PublicationService.BLOCKED_PARENT_MISSING,
            () -> service.preview("ANNOTATION", ANNOTATION, false).block());

        // 7) 父书已撤回 / 已挂起
        var withdrawn = bookPublication();
        withdrawn.getSpec().setStatus(YuejianPublication.STATUS_WITHDRAWN);
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(inv -> Mono.just(withdrawn));
        assertBlocked(PublicationService.BLOCKED_PARENT_NOT_VISIBLE,
            () -> service.preview("ANNOTATION", ANNOTATION, false).block());

        // 8) 父书本身仍 PUBLISHED，但它的书籍源已私密：报告来源原因而不是“父书未发布”
        var published = bookPublication();
        when(publications.fetch(BOOK_PUBLICATION)).thenAnswer(inv -> Mono.just(published));
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(book(true, true)));
        assertBlocked(PublicationService.BLOCKED_SOURCE_PRIVATE_OR_REMOVED,
            () -> service.preview("ANNOTATION", ANNOTATION, false).block());

        // 9) 统计周期数据不完整
        var incomplete = new YuejianReadingStats();
        var meta = new Metadata();
        meta.setName(StableIds.statsId("2026-W40"));
        incomplete.setMetadata(meta);
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode(YuejianReadingStats.MODE_WEEKLY);
        spec.setPeriodKey("2026-W40");
        incomplete.setSpec(spec);
        when(stats.fetch(StableIds.statsId("2026-W40"))).thenAnswer(inv -> Mono.just(incomplete));
        assertBlocked(PublicationService.BLOCKED_STATS_INCOMPLETE,
            () -> service.preview("STATS", "2026-W40", false).block());
    }

    @ParameterizedTest
    @MethodSource("genericBlockedEntries")
    @DisplayName("F01：通用兜底阻断（BLOCKED_GENERIC）：sourceType≠BOOK 或 稳定 ID 不符")
    void blockedGenericWhenSourceTypeNotBookOrIdMismatch(YuejianEntry entry) {
        gate.open();
        when(states.fetch()).thenAnswer(inv -> Mono.just(state(NOW)));
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(entry));

        assertBlocked(PublicationService.BLOCKED_GENERIC,
            () -> service.preview("BOOK", BOOK, false).block());
    }

    static java.util.stream.Stream<YuejianEntry> genericBlockedEntries() {
        // 1) sourceType ≠ BOOK (例如 MP 公众号文章)
        var nonBook = book(false, true);
        nonBook.getSpec().setSourceType("MP");

        // 2) 稳定 ID 不符 (name 与 StableIds.entryId("BOOK", sourceId) 不一致)
        var idMismatch = book(false, true);
        idMismatch.getSpec().setSourceId("different-source-id");

        return java.util.stream.Stream.of(nonBook, idMismatch);
    }

    @Test
    @DisplayName("F01：includeProgress 关闭时快照不含进度字段，开启时公开进度")
    void includeProgressControlsPublicSnapshot() {
        gate.open();
        var withProgress = book(false, true);
        withProgress.getSpec().setReadingState("READING");
        withProgress.getSpec().setProgressPercent(42);
        when(entries.fetch(BOOK)).thenAnswer(inv -> Mono.just(withProgress));

        var hidden = service.preview("BOOK", BOOK, false).block();
        assertThat(hidden).isNotNull();
        assertThat(hidden.snapshot()).doesNotContainKeys("readingState", "progressPercent");

        var shown = service.preview("BOOK", BOOK, true).block();
        assertThat(shown).isNotNull();
        assertThat(shown.snapshot()).containsEntry("readingState", "READING")
            .containsEntry("progressPercent", 42);

        // 取消勾选后入库的快照也不含进度：匿名投影同样不会输出这两个字段。
        when(publications.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        service.create("BOOK", BOOK, false, hidden.sourceHash()).block();
        var captor = org.mockito.ArgumentCaptor.forClass(YuejianPublication.class);
        verify(publications).create(captor.capture());
        var stored = captor.getValue().getSpec().getSnapshot();
        assertThat(stored.getReadingState()).isNull();
        assertThat(stored.getProgressPercent()).isNull();
    }

    @Test
    @DisplayName("指纹编码无歧义：字段边界由长度前缀确定，不同字段列表不会撞同一个哈希")
    void digestEncodingIsUnambiguous() {
        // 最容易让「用分隔符拼接」写法撞车的几组：内容里自带冒号、数字，
        // 以及内容本身就是编码前缀字面量。
        assertThat(PublicationService.digest("a", "b:c"))
            .isNotEqualTo(PublicationService.digest("a:b", "c"));
        assertThat(PublicationService.digest("value:1:x"))
            .isNotEqualTo(PublicationService.digest("value:1:", "x"));
        assertThat(PublicationService.digest(null, "1:a"))
            .isNotEqualTo(PublicationService.digest("1:a", null));
        assertThat(PublicationService.digest("1", "2"))
            .isNotEqualTo(PublicationService.digest("12"));
        // 同一组字段必须稳定：这是存量 spec.sourceHash 仍能比对上的前提。
        assertThat(PublicationService.digest("a", null, "b"))
            .isEqualTo(PublicationService.digest("a", null, "b"));
    }

    private static PublicSettings settings(boolean enabled) {
        var s = PublicSettings.defaults();
        s.setPublicEnabled(enabled);
        return s;
    }

    private static YuejianEntry book(boolean secret, boolean inShelf) {
        var e = new YuejianEntry();
        var m = new Metadata();
        m.setName(BOOK);
        e.setMetadata(m);
        var s = new YuejianEntry.YuejianEntrySpec();
        s.setSourceType("BOOK");
        s.setSourceId("synthetic-1");
        s.setTitle("合成书📚");
        s.setAuthor("测试者");
        s.setInShelf(inShelf);
        s.setSourceSecret(secret);
        s.setPrivacyCheckedAt(NOW);
        s.setFetchedAt(NOW);
        e.setSpec(s);
        return e;
    }

    private static YuejianState state(Instant verified) {
        var state = new YuejianState();
        var s = new YuejianState.YuejianStateSpec();
        s.setSourceVisibilityReady(true);
        s.setLastSuccessfulShelfAt(verified);
        state.setSpec(s);
        return state;
    }

    private static YuejianAnnotation annotation(boolean present, String text) {
        var a = new YuejianAnnotation();
        var m = new Metadata();
        m.setName(ANNOTATION);
        a.setMetadata(m);
        var s = new YuejianAnnotation.YuejianAnnotationSpec();
        s.setSourceKind("HIGHLIGHT");
        s.setEntryId(BOOK);
        s.setSourceId("mark-1");
        s.setSourcePresent(present);
        s.setSourceHash(StableIds.sha256Hex(text));
        s.setText(text);
        s.setCreatedAt(NOW);
        a.setSpec(s);
        return a;
    }

    private static YuejianPublication bookPublication() {
        var p = new YuejianPublication();
        var m = new Metadata();
        m.setName(BOOK_PUBLICATION);
        m.setVersion(1L);
        p.setMetadata(m);
        var s = new YuejianPublication.YuejianPublicationSpec();
        s.setKind("BOOK");
        s.setSourceRef(BOOK);
        s.setEntryId(BOOK);
        s.setStatus(YuejianPublication.STATUS_PUBLISHED);
        s.setPublishedAt(NOW);
        var snapshot = new YuejianPublication.PublicationSnapshot();
        snapshot.setTitle("合成书📚");
        s.setSnapshot(snapshot);
        p.setSpec(s);
        return p;
    }

    private static YuejianPublication annotationPublication(String hash, String text) {
        var p = bookPublication();
        p.getMetadata().setName(StableIds.publicationId("ANNOTATION", ANNOTATION));
        var s = p.getSpec();
        s.setKind("ANNOTATION");
        s.setSourceRef(ANNOTATION);
        s.setParentBookPublicationId(BOOK_PUBLICATION);
        s.setSourceHash(hash);
        s.getSnapshot().setText(text);
        s.getSnapshot().setSourceKind("HIGHLIGHT");
        return p;
    }

    private static YuejianPublication statsPublication() {
        var p = bookPublication();
        p.getMetadata().setName(StableIds.publicationId("STATS", "weekly:2026-09-21"));
        p.getSpec().setKind("STATS");
        var snapshot = new YuejianPublication.PublicationSnapshot();
        snapshot.setMode(YuejianReadingStats.MODE_WEEKLY);
        snapshot.setTotalReadSeconds(4321L);
        p.getSpec().setSnapshot(snapshot);
        return p;
    }

    private static void assertCode(ApiErrorCode code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code()).isEqualTo(code);
    }

    /** F01：错误码仍是 409 PUBLICATION_BLOCKED，但 message 必须是对应分支的可操作说明。 */
    private static void assertBlocked(String expectedMessage, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(YuejianApiException.class)
            .satisfies(error -> {
                var api = (YuejianApiException) error;
                assertThat(api.code()).isEqualTo(ApiErrorCode.PUBLICATION_BLOCKED);
                assertThat(api.getMessage()).isEqualTo(expectedMessage);
            });
    }
}
