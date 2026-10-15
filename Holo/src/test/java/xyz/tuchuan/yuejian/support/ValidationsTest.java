package xyz.tuchuan.yuejian.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 字段校验工具：合法值放行、非法值一律 400，且错误消息不回显字段值。
 */
class ValidationsTest {

    @Test
    void requireThrowsValidationFailed() {
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> Validations.require(false, "参数不合法"));
        assertEquals(ApiErrorCode.VALIDATION_FAILED, error.code());
        assertEquals(400, error.code().status());
        Validations.require(true, "不会抛出");
    }

    @Test
    void requireNonBlank() {
        Validations.requireNonBlank("x", "title");
        assertThrows(YuejianApiException.class, () -> Validations.requireNonBlank(null, "title"));
        assertThrows(YuejianApiException.class, () -> Validations.requireNonBlank("   ", "title"));
    }

    @Test
    void requireLengthCountsChars() {
        Validations.requireLength("abc", "title", 3);
        Validations.requireLength(null, "title", 3);
        assertThrows(YuejianApiException.class,
            () -> Validations.requireLength("abcd", "title", 3));
    }

    @Test
    void requireUtf8BytesCountsBytesNotChars() {
        // "中" 是 3 字节：2 个字满足 6 字节，但不满足 5 字节
        Validations.requireUtf8Bytes("中中", "markdown", 6);
        assertThrows(YuejianApiException.class,
            () -> Validations.requireUtf8Bytes("中中", "markdown", 5));
        Validations.requireUtf8Bytes(null, "markdown", 1);
    }

    @Test
    void requireEnumAndRange() {
        Validations.requireEnum("HIGHLIGHT", "sourceKind", List.of("HIGHLIGHT", "THOUGHT"));
        assertThrows(YuejianApiException.class,
            () -> Validations.requireEnum("OTHER", "sourceKind", List.of("HIGHLIGHT")));
        assertThrows(YuejianApiException.class,
            () -> Validations.requireEnum(null, "sourceKind", List.of("HIGHLIGHT")));

        Validations.requireRange(1, "interval", 1, 168);
        Validations.requireRange(168, "interval", 1, 168);
        Validations.requireRange((Integer) null, "interval", 1, 168);
        assertThrows(YuejianApiException.class,
            () -> Validations.requireRange(0, "interval", 1, 168));
        assertThrows(YuejianApiException.class,
            () -> Validations.requireRange(169L, "interval", 1L, 168L));
    }

    @Test
    void requireName() {
        Validations.requireName("plugin-yuejian-role-owner", "name");
        Validations.requireName("a".repeat(StableIds.NAME_MAX_LENGTH), "name");
        assertThrows(YuejianApiException.class, () -> Validations.requireName("HasUpper", "name"));
        assertThrows(YuejianApiException.class,
            () -> Validations.requireName("a".repeat(StableIds.NAME_MAX_LENGTH + 1), "name"));
        assertThrows(YuejianApiException.class, () -> Validations.requireName("  ", "name"));
    }

    @Test
    void errorMessageDoesNotEchoValue() {
        String secret = "极秘-内容-不该出现在错误里";
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> Validations.requireUtf8Bytes(secret + secret, "markdown", 4));
        assertEquals(false, error.getMessage().contains("极秘"));
    }
}
