package xyz.tuchuan.yuejian.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 稳定 ID 规则是已入库对象的对外契约（改名＝数据丢失），所以这里逐条钉住：
 * 前缀、哈希输入的拼接方式、完整哈希长度与大小写。
 */
class StableIdsTest {

    @Test
    void sha256MatchesKnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            StableIds.sha256Hex("abc"));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            StableIds.sha256Hex(""));
        assertThrows(IllegalArgumentException.class, () -> StableIds.sha256Hex(null));
    }

    @Test
    void entryIdIsStableAndUsesCollectiveSourceId() {
        String id = StableIds.entryId("weread", "collection");
        assertEquals("e-", id.substring(0, 2));
        assertEquals(66, id.length());
        // 同一输入必须永远得到同一结果（重启/重装后仍能按名读取）
        assertEquals(id, StableIds.entryId("weread", "collection"));
        // 分隔符参与哈希：避免 ("ab","c") 与 ("a","bc") 撞成同一个名字
        assertNotEquals(StableIds.entryId("ab", "c"), StableIds.entryId("a", "bc"));
        assertTrue(StableIds.isValidName(id));
    }

    @Test
    void annotationIdBindsKindAndEntry() {
        String entryId = StableIds.entryId("weread", "collection");
        String highlight = StableIds.annotationId("HIGHLIGHT", entryId, "m1");
        String thought = StableIds.annotationId("THOUGHT", entryId, "m1");
        assertEquals("a-", highlight.substring(0, 2));
        assertEquals(66, highlight.length());
        assertNotEquals(highlight, thought);
        assertEquals(highlight, StableIds.annotationId("HIGHLIGHT", entryId, "m1"));
    }

    @Test
    void statsAndPublicationIds() {
        assertEquals("s-", StableIds.statsId("weekly2026-09-28").substring(0, 2));
        assertEquals("s-" + StableIds.sha256Hex("overall-current"),
            StableIds.statsId("overall-current"));
        assertEquals("p-", StableIds.publicationId("entry", "e-abc").substring(0, 2));
        assertNotEquals(StableIds.publicationId("entry", "x"),
            StableIds.publicationId("note", "x"));
    }

    @Test
    void isValidNameRejectsNonResourceNames() {
        assertTrue(StableIds.isValidName("a"));
        assertTrue(StableIds.isValidName("e-" + "0".repeat(64)));
        assertFalse(StableIds.isValidName(null));
        assertFalse(StableIds.isValidName(""));
        assertFalse(StableIds.isValidName("  "));
        assertFalse(StableIds.isValidName("Upper"));
        assertFalse(StableIds.isValidName("-lead"));
        assertFalse(StableIds.isValidName("trail-"));
        assertFalse(StableIds.isValidName("under_score"));
        assertFalse(StableIds.isValidName("dot.name"));
        assertFalse(StableIds.isValidName("a".repeat(StableIds.NAME_MAX_LENGTH + 1)));
        assertTrue(StableIds.isValidName("a".repeat(StableIds.NAME_MAX_LENGTH)));
    }

    @Test
    void idsFitHaloNameLimit() {
        // 66 字符的常态 ID 必须远小于 253 的上限，避免实测时才失败
        assertTrue(StableIds.entryId("weread", "collection").length()
            < StableIds.NAME_MAX_LENGTH);
    }
}
