package xyz.tuchuan.yuejian.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 条目仓库的书架隐私字段写权边界（DEVELOPMENT_PLAN.md §4.1/§4.2；reviewer1 的 T02-R2-F02）。
 *
 * <p>规则：只有**完整书架同步**能写 {@code inShelf}/{@code sourceSecret}/{@code privacyCheckedAt}；
 * book/info、发现、笔记概览等来源路径带这三个字段时必须被拒绝且不落库。
 */
class EntryRepositoryTest {

    /** 66 字符稳定 ID：`e-` + 64 位小写十六进制（§4.1）。 */
    private static final String ENTRY_ID = "e-"
        + "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private ReactiveExtensionClient client;

    private EntryRepository repository;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        repository = new EntryRepository(client, new TombstoneAwareWriter(client));
    }

    // ---- 非书架来源：必须拒绝隐私字段 ----

    @Test
    @DisplayName("非书架来源带 sourceSecret/inShelf/privacyCheckedAt 一律拒绝且不写库")
    void sourceComponentRejectsEveryPrivacyField() {
        for (String field : EntryRepository.SHELF_PRIVACY_FIELDS) {
            when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.just(existing()));
            YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
            writePrivacy(patch, field);

            YuejianApiException error = expectValidationError(
                repository.mergeFromSource(ENTRY_ID, patch, Set.of(field)));

            assertThat(error.code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(error.getMessage()).contains(field);
        }
        verify(client, never()).update(any());
        verify(client, never()).create(any());
    }

    @Test
    @DisplayName("非书架来源即使混写普通字段也整单拒绝（不部分落库）")
    void sourceComponentRejectsMixedPatch() {
        when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.just(existing()));
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setTitle("新书名");
        patch.setSourceSecret(true);

        expectValidationError(repository.mergeFromSource(ENTRY_ID, patch,
            List.of("title", "sourceSecret")));

        verify(client, never()).update(any());
    }

    @Test
    @DisplayName("非书架来源写普通字段正常落库，且返回值只含真正写入的字段")
    void sourceComponentWritesNormalFields() {
        YuejianEntry entry = existing();
        when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.just(entry));
        when(client.update(any(YuejianEntry.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setTitle("新书名");
        patch.setAuthor("新作者");

        Collection<String> written = repository.mergeFromSource(ENTRY_ID, patch,
            List.of("title", "author")).block();

        assertThat(written).containsExactly("title", "author");
        assertThat(entry.getSpec().getTitle()).isEqualTo("新书名");
        verify(client).update(any(YuejianEntry.class));
    }

    @Test
    @DisplayName("非书架来源全部字段为 null 时不写库（缺省不覆盖）")
    void sourceComponentSkipsWhenNothingToWrite() {
        YuejianEntry entry = existing();
        entry.getSpec().setSourceSecret(true);
        entry.getSpec().setPrivacyCheckedAt(java.time.Instant.parse("2026-01-01T00:00:00Z"));
        when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.just(entry));
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();

        Collection<String> written = repository.mergeFromSource(ENTRY_ID, patch, List.of("title")).block();

        assertThat(written).isEmpty();
        verify(client, never()).update(any());
        assertThat(entry.getSpec().getSourceSecret()).isTrue();
    }

    // ---- 完整书架同步：允许写隐私字段 ----

    @Test
    @DisplayName("完整书架同步可以写三个隐私字段")
    void shelfSyncMayWritePrivacyFields() {
        YuejianEntry entry = existing();
        when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.just(entry));
        when(client.update(any(YuejianEntry.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setInShelf(true);
        patch.setSourceSecret(false);
        patch.setPrivacyCheckedAt(java.time.Instant.parse("2026-10-08T00:00:00Z"));

        Collection<String> written = repository.mergeFromShelfSync(ENTRY_ID, patch,
            List.of("inShelf", "sourceSecret", "privacyCheckedAt")).block();

        assertThat(written).containsExactly("inShelf", "sourceSecret", "privacyCheckedAt");
        assertThat(entry.getSpec().getInShelf()).isTrue();
        assertThat(entry.getSpec().getSourceSecret()).isFalse();
        assertThat(entry.getSpec().getPrivacyCheckedAt())
            .isEqualTo(java.time.Instant.parse("2026-10-08T00:00:00Z"));
    }

    @Test
    @DisplayName("完整书架同步可以创建缺失条目并写入隐私字段")
    void shelfSyncCreatesMissingEntry() {
        when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.empty());
        when(client.create(any(YuejianEntry.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setTitle("书架新书");
        patch.setSourceSecret(true);

        Collection<String> written = repository.mergeFromShelfSync(ENTRY_ID, patch,
            List.of("title", "sourceSecret")).block();

        assertThat(written).containsExactly("title", "sourceSecret");
        verify(client).create(any(YuejianEntry.class));
    }

    @Test
    @DisplayName("完整书架同步的 Consumer 形式（upsertFromShelfSync）可以改隐私字段")
    void shelfSyncUpsertConsumerMayTouchPrivacy() {
        YuejianEntry entry = existing();
        when(client.fetch(eq(YuejianEntry.class), anyString())).thenReturn(Mono.just(entry));
        when(client.update(any(YuejianEntry.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        YuejianEntry saved = repository.upsertFromShelfSync(ENTRY_ID, spec ->
            spec.setPrivacyCheckedAt(java.time.Instant.parse("2026-10-08T01:00:00Z"))).block();

        assertThat(saved.getSpec().getPrivacyCheckedAt())
            .isEqualTo(java.time.Instant.parse("2026-10-08T01:00:00Z"));
        verify(client).update(any(YuejianEntry.class));
    }

    // ---- 版本冲突重试仍然保留 ----

    @Test
    @DisplayName("书架同步保留并发冲突重试（先冲突后成功）")
    void shelfSyncKeepsConflictRetry() {
        YuejianEntry first = existing();
        YuejianEntry second = existing();
        when(client.fetch(eq(YuejianEntry.class), anyString()))
            .thenReturn(Mono.just(first), Mono.just(second));
        when(client.update(any(YuejianEntry.class)))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("conflict")))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setInShelf(true);
        Collection<String> written = repository.mergeFromShelfSync(ENTRY_ID, patch,
            List.of("inShelf")).block();

        assertThat(written).containsExactly("inShelf");
        verify(client, times(2)).update(any(YuejianEntry.class));
    }

    // ---- 工具 ----

    private static YuejianEntry existing() {
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(ENTRY_ID);
        metadata.setVersion(1L);
        entry.setMetadata(metadata);
        entry.setSpec(new YuejianEntry.YuejianEntrySpec());
        return entry;
    }

    private static void writePrivacy(YuejianEntry.YuejianEntrySpec spec, String field) {
        switch (field) {
            case "inShelf" -> spec.setInShelf(true);
            case "sourceSecret" -> spec.setSourceSecret(true);
            case "privacyCheckedAt" -> spec.setPrivacyCheckedAt(
                java.time.Instant.parse("2026-10-08T00:00:00Z"));
            default -> throw new IllegalArgumentException("未知隐私字段 " + field);
        }
    }

    private static YuejianApiException expectValidationError(Mono<?> mono) {
        try {
            Object value = mono.block();
            throw new AssertionError("期望被拒绝，但成功返回：" + value);
        } catch (YuejianApiException error) {
            return error;
        }
    }

}
