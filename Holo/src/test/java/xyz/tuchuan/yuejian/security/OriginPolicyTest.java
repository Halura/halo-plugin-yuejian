package xyz.tuchuan.yuejian.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * Origin 归一化是写请求防线的基准：必须只认 scheme://host[:port]，且不放过路径、
 * 查询串、非 http(s) 协议与各种"看起来像"的伪造值（含字面量 "null"）。
 */
class OriginPolicyTest {

    @Test
    void normalizesSchemeHostPort() {
        assertEquals("https://blog.example.com", OriginPolicy.normalize("https://blog.example.com"));
        assertEquals("https://blog.example.com", OriginPolicy.normalize("https://Blog.Example.COM"));
        assertEquals("https://blog.example.com", OriginPolicy.normalize("https://blog.example.com/"));
        assertEquals("https://blog.example.com", OriginPolicy.normalize("  https://blog.example.com  "));
        // 默认端口省略
        assertEquals("https://blog.example.com", OriginPolicy.normalize("https://blog.example.com:443"));
        assertEquals("http://blog.example.com", OriginPolicy.normalize("http://blog.example.com:80"));
        // 非默认端口保留
        assertEquals("http://127.0.0.1:18090", OriginPolicy.normalize("http://127.0.0.1:18090"));
        assertEquals("https://blog.example.com:8443", OriginPolicy.normalize("https://blog.example.com:8443"));
    }

    @Test
    void rejectsAnythingButBareOrigin() {
        assertRejected(null);
        assertRejected("");
        assertRejected("   ");
        assertRejected("null");
        assertRejected("Null");
        assertRejected("blog.example.com");
        assertRejected("//blog.example.com");
        assertRejected("ftp://blog.example.com");
        assertRejected("javascript:alert(1)");
        assertRejected("data:text/html,x");
        assertRejected("https://blog.example.com/console");
        assertRejected("https://blog.example.com?x=1");
        assertRejected("https://blog.example.com#frag");
        assertRejected("https://");
        assertRejected("https:///path");
        assertRejected("https://user:pass@blog.example.com");
    }

    @Test
    void distinguishesSubdomains() {
        // 同站不同子域必须被视为不同 Origin（计划 §5.6 第 ⑤ 条）
        assertEquals("https://evil.example.com", OriginPolicy.normalize("https://evil.example.com"));
        assertNotEquals(OriginPolicy.normalize("https://blog.example.com"),
            OriginPolicy.normalize("https://evil.example.com"));
    }

    private static void assertRejected(String raw) {
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> OriginPolicy.normalize(raw), "应当拒绝: " + raw);
        assertEquals(ApiErrorCode.VALIDATION_FAILED, error.code());
    }
}
