package xyz.tuchuan.yuejian.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.model.YuejianEntry;

/**
 * 字段级合并：只写调用方点名的字段，未点名的字段一个都不碰。
 *
 * <p>这是"不整份盲写"的核心保证——`book/info` 之类的上游接口拿不到隐私字段，
 * 一旦按对象整体覆盖就会把 inShelf/sourceSecret 抹成 null。
 */
class FieldMergeTest {

    @Test
    void mergeNonNullSkipsNullsAndReportsWrittenFields() {
        YuejianEntry.YuejianEntrySpec target = new YuejianEntry.YuejianEntrySpec();
        target.setTitle("旧标题");
        target.setAuthor("旧作者");
        target.setInShelf(Boolean.FALSE);

        YuejianEntry.YuejianEntrySpec source = new YuejianEntry.YuejianEntrySpec();
        source.setTitle("新标题");
        source.setAuthor(null);
        source.setInShelf(Boolean.TRUE);

        Set<String> written = FieldMerge.mergeNonNull(target, source,
            List.of("title", "author", "inShelf"));

        assertEquals(Set.of("title", "inShelf"), written);
        assertEquals("新标题", target.getTitle());
        assertEquals("旧作者", target.getAuthor());
        assertEquals(Boolean.TRUE, target.getInShelf());
    }

    @Test
    void mergeWritesNullsWhenExplicitlyRequested() {
        YuejianEntry.YuejianEntrySpec target = new YuejianEntry.YuejianEntrySpec();
        target.setAuthor("旧作者");

        YuejianEntry.YuejianEntrySpec source = new YuejianEntry.YuejianEntrySpec();
        source.setAuthor(null);

        Set<String> written = FieldMerge.merge(target, source, List.of("author"));

        assertEquals(Set.of("author"), written);
        assertNull(target.getAuthor());
    }

    @Test
    void fieldsNotListedAreNeverTouched() {
        YuejianEntry.YuejianEntrySpec target = new YuejianEntry.YuejianEntrySpec();
        target.setSourceSecret(true);
        target.setPrivacyCheckedAt(java.time.Instant.parse("2026-01-01T00:00:00Z"));

        YuejianEntry.YuejianEntrySpec source = new YuejianEntry.YuejianEntrySpec();
        source.setSourceSecret(false);
        source.setPrivacyCheckedAt(null);
        source.setTitle("只有标题该被写");

        Set<String> written = FieldMerge.mergeNonNull(target, source, List.of("title"));

        assertEquals(Set.of("title"), written);
        assertEquals("只有标题该被写", target.getTitle());
        assertEquals(Boolean.TRUE, target.getSourceSecret());
        assertEquals(java.time.Instant.parse("2026-01-01T00:00:00Z"),
            target.getPrivacyCheckedAt());
    }

    @Test
    void unknownFieldIsRejectedLoudly() {
        YuejianEntry.YuejianEntrySpec target = new YuejianEntry.YuejianEntrySpec();
        YuejianEntry.YuejianEntrySpec source = new YuejianEntry.YuejianEntrySpec();
        assertThrows(IllegalArgumentException.class,
            () -> FieldMerge.merge(target, source, List.of("noSuchField")));
        assertThrows(IllegalArgumentException.class,
            () -> FieldMerge.mergeNonNull(target, source, List.of("noSuchField")));
    }

    @Test
    void emptyFieldListIsANoOp() {
        YuejianEntry.YuejianEntrySpec target = new YuejianEntry.YuejianEntrySpec();
        target.setTitle("保持不变");
        YuejianEntry.YuejianEntrySpec source = new YuejianEntry.YuejianEntrySpec();
        source.setTitle("不该写入");

        Set<String> written = FieldMerge.mergeNonNull(target, source, List.of());

        assertTrue(written.isEmpty(), written.toString());
        assertEquals("保持不变", target.getTitle());
    }
}
