package xyz.tuchuan.yuejian.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * metadata.version ↔ revision 字符串的转换与「先读后写」版本校验。
 *
 * <p>背景：Halo 的 {@code ReactiveExtensionClient.update()} 用服务端最新对象落库，
 * 客户端传来的 version 不参与比较；因此并发写保护必须靠这里显式比较。
 */
class RevisionsTest {

    @Test
    void ofConvertsNullSafely() {
        assertNull(Revisions.of(null));
        assertEquals("0", Revisions.of(0L));
        assertEquals("12", Revisions.of(12L));
        assertEquals("9223372036854775807", Revisions.of(Long.MAX_VALUE));
    }

    @Test
    void isDecimalOnlyAcceptsCanonicalUnsignedIntegers() {
        assertTrue(Revisions.isDecimal("0"));
        assertTrue(Revisions.isDecimal("7"));
        assertTrue(Revisions.isDecimal("1234567890123456789"));
        assertFalse(Revisions.isDecimal(null));
        assertFalse(Revisions.isDecimal(""));
        assertFalse(Revisions.isDecimal(" "));
        assertFalse(Revisions.isDecimal("00"));
        assertFalse(Revisions.isDecimal("01"));
        assertFalse(Revisions.isDecimal("-1"));
        assertFalse(Revisions.isDecimal("+1"));
        assertFalse(Revisions.isDecimal("1.0"));
        assertFalse(Revisions.isDecimal("1e3"));
        assertFalse(Revisions.isDecimal("12345678901234567890"));
    }

    @Test
    void parseRejectsGarbage() {
        assertEquals(7L, Revisions.parse("7"));
        assertThrows(IllegalArgumentException.class, () -> Revisions.parse("abc"));
        assertThrows(IllegalArgumentException.class, () -> Revisions.parse(""));
    }

    @Test
    void missingRevisionIs428() {
        YuejianApiException missing = assertThrows(YuejianApiException.class,
            () -> Revisions.requireMatches(null, 3L));
        assertEquals(ApiErrorCode.VERSION_REQUIRED, missing.code());
        assertEquals(428, missing.code().status());

        YuejianApiException blank = assertThrows(YuejianApiException.class,
            () -> Revisions.requireMatches("  ", 3L));
        assertEquals(ApiErrorCode.VERSION_REQUIRED, blank.code());
    }

    @Test
    void malformedRevisionIs400() {
        YuejianApiException malformed = assertThrows(YuejianApiException.class,
            () -> Revisions.requireMatches("v3", 3L));
        assertEquals(ApiErrorCode.VALIDATION_FAILED, malformed.code());
    }

    @Test
    void staleRevisionIs409() {
        YuejianApiException conflict = assertThrows(YuejianApiException.class,
            () -> Revisions.requireMatches("2", 3L));
        assertEquals(ApiErrorCode.VERSION_CONFLICT, conflict.code());
        assertEquals(409, conflict.code().status());
        assertTrue(conflict.code().retryable());
    }

    @Test
    void matchingRevisionPasses() {
        Revisions.requireMatches("3", 3L);
        // 新建对象（当前无 version）等价于 "0"
        Revisions.requireMatches("0", null);
        assertThrows(YuejianApiException.class, () -> Revisions.requireMatches("1", null));
    }
}
