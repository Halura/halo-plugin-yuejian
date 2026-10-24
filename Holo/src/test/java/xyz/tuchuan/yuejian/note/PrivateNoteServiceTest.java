package xyz.tuchuan.yuejian.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.note.PrivateNoteService.NoteDetail;
import xyz.tuchuan.yuejian.note.PrivateNoteService.NoteListPage;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.NoteRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * PrivateNoteService 单元测试：未创建骨架、未知条目 404、HTML 拒绝、
 * 已离开书架仍可编辑（§4.1）、导出逐字、列表过滤/排序/分页。
 */
class PrivateNoteServiceTest {

    private static final String ENTRY_ID = "e-" + "a".repeat(64);

    private NoteRepository notes;
    private EntryRepository entries;
    private PrivateNoteService service;

    @BeforeEach
    void setUp() {
        notes = mock(NoteRepository.class);
        entries = mock(EntryRepository.class);
        var config = mock(xyz.tuchuan.yuejian.config.YuejianConfigService.class);
        when(config.load()).thenReturn(Mono.just(
            xyz.tuchuan.yuejian.config.PublicSettings.defaults()));
        service = new PrivateNoteService(notes, entries,
            new xyz.tuchuan.yuejian.config.YuejianZoneResolver(config));
    }

    private static YuejianEntry entry(String name, String sourceId, String title, String author,
        Boolean inShelf) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType("BOOK");
        spec.setSourceId(sourceId);
        spec.setTitle(title);
        spec.setAuthor(author);
        spec.setInShelf(inShelf);
        e.setMetadata(metadata);
        e.setSpec(spec);
        return e;
    }

    private static YuejianPrivateNote note(String name, long version, String title,
        String markdown, Instant updatedAt) {
        YuejianPrivateNote n = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        metadata.setVersion(version);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec =
            new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(name);
        spec.setOwnerUsername("owner");
        spec.setTitle(title);
        spec.setBodyHtml(markdown);
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setUpdatedAt(updatedAt);
        n.setMetadata(metadata);
        n.setSpec(spec);
        return n;
    }

    private void stubEntryExists() {
        when(entries.require(ENTRY_ID))
            .thenReturn(Mono.just(entry(ENTRY_ID, "wb-1", "三体", "刘慈欣", true)));
    }

    private void stubEntryMissing() {
        when(entries.require(ENTRY_ID)).thenReturn(
            Mono.error(new YuejianApiException(ApiErrorCode.NOT_FOUND, "条目不存在")));
    }

    @Test
    void detailUnknownEntryReturns404() {
        stubEntryMissing();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.detail(ENTRY_ID).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.NOT_FOUND);
    }

    @Test
    void detailWithoutNoteReturnsEmptySkeleton() {
        stubEntryExists();
        when(notes.fetch(ENTRY_ID)).thenReturn(Mono.empty());

        NoteDetail detail = service.detail(ENTRY_ID).block();

        assertThat(detail).isNotNull();
        assertThat(detail.exists()).isFalse();
        assertThat(detail.revision()).isNull();
        assertThat(detail.title()).isEmpty();
        assertThat(detail.bodyHtml()).isEmpty();
        assertThat(detail.bodyFormat()).isEqualTo("HTML");
    }

    @Test
    void detailWithNoteReturnsDecimalRevisionAndFields() {
        stubEntryExists();
        when(notes.fetch(ENTRY_ID))
            .thenReturn(Mono.just(note(ENTRY_ID, 7, "摘记", "正文内容", Instant.now())));

        NoteDetail detail = service.detail(ENTRY_ID).block();

        assertThat(detail).isNotNull();
        assertThat(detail.exists()).isTrue();
        assertThat(detail.revision()).isEqualTo("7");
        assertThat(detail.title()).isEqualTo("摘记");
        assertThat(detail.bodyHtml()).isEqualTo("正文内容");
    }

    @Test
    void saveDelegatesToPutHtml() {
        // F05-5a：正文改为 HTML，净化与 413 由 NoteRepository.putHtml 负责（见 NoteRepositoryHtmlTest），
        // 服务层只负责条目存在性/能力校验与转交，这里钉住「转交的是 putHtml 而不是旧 put」。
        stubEntryExists();
        YuejianPrivateNote saved = note(ENTRY_ID, 1, "标题", "<p>正文</p>", Instant.now());
        when(notes.putHtml(ENTRY_ID, "owner", "标题", "<script>alert(1)</script>", null))
            .thenReturn(Mono.just(saved));

        NoteDetail detail = service.save(ENTRY_ID, "owner", "标题", "<script>alert(1)</script>", null).block();

        assertThat(detail).isNotNull();
        verify(notes).putHtml(ENTRY_ID, "owner", "标题", "<script>alert(1)</script>", null);
        verify(notes, never()).put(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void saveRejectsUnknownEntry() {
        stubEntryMissing();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.save(ENTRY_ID, "owner", "标题", "正文", null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.NOT_FOUND);
        verify(notes, never()).putHtml(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void saveAllowsEditingAfterLeavingShelf() {
        // §4.1：编辑不依赖 inShelf——已离开书架的已知条目仍可写笔记
        when(entries.require(ENTRY_ID))
            .thenReturn(Mono.just(entry(ENTRY_ID, "wb-1", "三体", "刘慈欣", false)));
        YuejianPrivateNote saved = note(ENTRY_ID, 1, "标题", "正文", Instant.now());
        when(notes.putHtml(ENTRY_ID, "owner", "标题", "正文", null)).thenReturn(Mono.just(saved));

        NoteDetail detail = service.save(ENTRY_ID, "owner", "标题", "正文", null).block();

        assertThat(detail).isNotNull();
        assertThat(detail.exists()).isTrue();
        assertThat(detail.revision()).isEqualTo("1");
        verify(notes).putHtml(ENTRY_ID, "owner", "标题", "正文", null);
    }

    @Test
    void deleteUnknownEntryReturns404WithoutTouchingNotes() {
        stubEntryMissing();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.delete(ENTRY_ID, "1").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.NOT_FOUND);
        verify(notes, never()).delete(anyString(), anyString());
    }

    @Test
    void deleteDelegatesRevisionToRepository() {
        stubEntryExists();
        when(notes.delete(ENTRY_ID, "5")).thenReturn(Mono.just(note(ENTRY_ID, 5, "t", "m", null)));

        service.delete(ENTRY_ID, "5").block();

        verify(notes).delete(ENTRY_ID, "5");
    }

    @Test
    void exportWithoutSavedNoteReturns404() {
        stubEntryExists();
        when(notes.fetch(ENTRY_ID)).thenReturn(Mono.empty());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.export(ENTRY_ID).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.NOT_FOUND);
    }

    @Test
    void exportWithNoteCopiesBodyVerbatim() {
        stubEntryExists();
        String markdown = "逐字\n\n- 列表\n🎉 emoji\n```\ncode\n```";
        when(notes.fetch(ENTRY_ID))
            .thenReturn(Mono.just(note(ENTRY_ID, 3, "笔记", markdown,
                Instant.parse("2026-10-09T00:00:00Z"))));

        HtmlExport.ExportFile file = service.export(ENTRY_ID).block();

        assertThat(file).isNotNull();
        assertThat(file.content()).contains("</article>", "🎉 emoji", "逐字");
    }

    @Test
    void listFiltersByTitleOrBookTitleCaseInsensitive() {
        YuejianEntry bookA = entry("e-a", "wb-a", "三体", "刘慈欣", true);
        YuejianEntry bookB = entry("e-b", "wb-b", "Java 编程思想", "Bruce Eckel", true);
        when(notes.listAll()).thenReturn(Flux.just(
            note("e-a", 1, "摘抄", "m", Instant.parse("2026-10-08T00:00:00Z")),
            note("e-b", 1, "学习笔记", "m", Instant.parse("2026-10-07T00:00:00Z"))));
        when(entries.listAll()).thenReturn(Flux.just(bookA, bookB));

        NoteListPage byBook = service.list("三体", 1, 20).block();
        assertThat(byBook).isNotNull();
        assertThat(byBook.total()).isEqualTo(1);
        assertThat(byBook.items()).hasSize(1);
        assertThat(byBook.items().get(0).entryId()).isEqualTo("e-a");
        assertThat(byBook.items().get(0).bookTitle()).isEqualTo("三体");

        NoteListPage byTitle = service.list("学习笔记", 1, 20).block();
        assertThat(byTitle).isNotNull();
        assertThat(byTitle.items()).extracting(PrivateNoteService.NoteSummary::entryId)
            .containsExactly("e-b");

        NoteListPage all = service.list(null, 1, 20).block();
        assertThat(all).isNotNull();
        assertThat(all.total()).isEqualTo(2);
    }

    @Test
    void listSortsByUpdatedAtDescAndPaginates() {
        when(notes.listAll()).thenReturn(Flux.just(
            note("e-old", 1, "旧", "m", Instant.parse("2026-10-01T00:00:00Z")),
            note("e-new", 2, "新", "m", Instant.parse("2026-10-09T00:00:00Z")),
            note("e-mid", 3, "中", "m", Instant.parse("2026-10-05T00:00:00Z"))));
        when(entries.listAll()).thenReturn(Flux.empty()); // 条目缺失仍列出（书籍信息 null）

        NoteListPage page1 = service.list(null, 1, 2).block();
        assertThat(page1).isNotNull();
        assertThat(page1.total()).isEqualTo(3);
        assertThat(page1.items()).extracting(PrivateNoteService.NoteSummary::entryId)
            .containsExactly("e-new", "e-mid"); // updatedAt 倒序
        assertThat(page1.items().get(0).bookTitle()).isNull(); // 无条目 → null 不抛错

        NoteListPage page2 = service.list(null, 2, 2).block();
        assertThat(page2).isNotNull();
        assertThat(page2.items()).extracting(PrivateNoteService.NoteSummary::entryId)
            .containsExactly("e-old");
    }

    @Test
    void listBeyondLastPageIsEmpty() {
        when(notes.listAll()).thenReturn(Flux.just(note("e-a", 1, "t", "m", Instant.now())));
        when(entries.listAll()).thenReturn(Flux.empty());

        NoteListPage page = service.list(null, 5, 20).block();
        assertThat(page).isNotNull();
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).isEmpty();
    }
}
