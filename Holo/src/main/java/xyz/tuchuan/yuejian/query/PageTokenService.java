package xyz.tuchuan.yuejian.query;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.security.InvalidKeyException;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 发现列表的不透明分页 token（DEVELOPMENT_PLAN.md §5.3「发现游标」）。
 *
 * <p>token 形如 {@code Base64URL(payload).Base64URL(HMAC-SHA256)}，payload 是紧凑 JSON：
 * 主人、查询种类、参数指纹、上游游标、过期时间。服务端<strong>不</strong>把 token 当上游 URL，
 * 篡改、跨查询、跨主人、过期一律 {@code PAGE_TOKEN_INVALID}，调用方从第一页重试。
 *
 * <p>有效期 10 分钟、携带的上游游标不超过 128 字符（防滥用，超长即判无效）。
 * 签名密钥是进程内 SecureRandom 随机生成（Halo Metadata 无稳定 uid 可派生），
 * 因此 token 只在当前进程有效——插件重启后旧 token 一律失效，
 * 调用方从第一页重试（fail-closed，符合 §5.3「过期从第一页重试」）。
 */
@Component
public class PageTokenService {

    /** 有效期：§5.3 固定 10 分钟。 */
    public static final Duration TTL = Duration.ofMinutes(10);

    /** 上游游标最大长度。 */
    static final int MAX_CURSOR = 128;

    private static final String HMAC_ALGO = "HmacSHA256";

    private final byte[] key;
    private final Clock clock;

    /** 生产构造：进程内随机密钥，重启即全部旧 token 失效（fail-closed）。 */
    @Autowired
    public PageTokenService() {
        this(Clock.systemUTC());
    }

    /** 测试构造：固定时钟。 */
    PageTokenService(Clock clock) {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.key = random;
        this.clock = clock;
    }

    /**
     * 签发 token。
     *
     * @param owner 主人用户名（token 绑定主人）
     * @param kind 查询种类（SEARCH / RECOMMEND / SIMILAR），绑定查询类型
     * @param paramsHash 查询参数指纹（同参数不同 token、不同参数 token 必不同）
     * @param upstreamCursor 上游游标（首页为 null/空 → mint 不适用，首页不发 token）
     */
    public String mint(String owner, String kind, String paramsHash, String upstreamCursor) {
        return mint(owner, kind, paramsHash, upstreamCursor, null);
    }

    /**
     * 签发 token（带附加状态，如 /book/similar 的 sessionId）。
     *
     * @param extraState 需要在下一页原样带回的状态（可为 null）
     */
    public String mint(String owner, String kind, String paramsHash, String upstreamCursor,
                       String extraState) {
        String cursor = upstreamCursor == null ? "" : upstreamCursor;
        if (cursor.length() > MAX_CURSOR) {
            throw YuejianApiException.validationFailed("上游游标过长，停止翻页");
        }
        if (extraState != null && extraState.length() > MAX_CURSOR) {
            throw YuejianApiException.validationFailed("翻页附加状态过长，停止翻页");
        }
        long expiry = clock.instant().plus(TTL).toEpochMilli();
        String payload = "{\"o\":\"" + esc(owner) + "\",\"k\":\""
            + esc(kind) + "\",\"p\":\"" + esc(paramsHash) + "\",\"c\":\""
            + esc(cursor) + "\",\"s\":\"" + esc(extraState == null ? "" : extraState)
            + "\",\"x\":" + expiry + "}";
        String encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return encoded + "." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(hmac(encoded));
    }

    /**
     * 校验并解出 token；篡改/过期/跨查询/跨主人/超长游标一律 {@code PAGE_TOKEN_INVALID}。
     *
     * @return 上游游标（可能为空字符串，表示"从当前位置继续"）
     */
    public Mono<PageToken> parse(String token, String owner, String kind,
                                 String paramsHash) {
        if (token == null || token.isBlank()) {
            return Mono.error(invalid());
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            return Mono.error(invalid());
        }
        String encoded = token.substring(0, dot);
        String signature = token.substring(dot + 1);
        byte[] expected;
        try {
            expected = hmac(encoded);
        } catch (RuntimeException broken) {
            return Mono.error(invalid());
        }
        byte[] given;
        try {
            given = Base64.getUrlDecoder().decode(signature);
        } catch (IllegalArgumentException malformed) {
            return Mono.error(invalid());
        }
        if (!MessageDigest.isEqual(expected, given)) {
            return Mono.error(invalid());
        }
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return Mono.error(invalid());
        }
        Parsed parsed = Parsed.fromJson(payload);
        if (parsed == null) {
            return Mono.error(invalid());
        }
        if (!Objects.equals(parsed.owner(), owner) || !Objects.equals(parsed.kind(), kind)
            || !Objects.equals(parsed.paramsHash(), paramsHash)) {
            return Mono.error(invalid());
        }
        if (parsed.cursor().length() > MAX_CURSOR) {
            return Mono.error(invalid());
        }
        if (Instant.ofEpochMilli(parsed.expiry()).isBefore(clock.instant())) {
            return Mono.error(invalid());
        }
        return Mono.just(new PageToken(parsed.cursor(), parsed.state()));
    }

    /** 解出的 token 内容：上游游标 + 附加状态（如 sessionId）。 */
    public record PageToken(String cursor, String state) {
    }

    /** 稳定的查询参数指纹：把参数拼成规范化串后 SHA-256。 */
    public static String paramsHash(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                digest.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0x1f);
            }
            return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(digest.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static YuejianApiException invalid() {
        return new YuejianApiException(ApiErrorCode.PAGE_TOKEN_INVALID,
            "分页 token 无效或已过期，请从第一页重新开始");
    }

    private byte[] hmac(String encoded) {
        Mac mac;
        try {
            mac = Mac.getInstance(HMAC_ALGO);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(HMAC_ALGO + " unavailable", impossible);
        }
        try {
            mac.init(new SecretKeySpec(key, HMAC_ALGO));
        } catch (InvalidKeyException broken) {
            throw new IllegalStateException("HMAC key rejected", broken);
        }
        return mac.doFinal(encoded.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmacKey(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(("yuejian-page-token:" + secret).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    /** 最小 JSON 转义（owner/kind/hash/cursor 都来自受控输入，仍防御引号与反斜杠）。 */
    private static String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\r", "").replace("\n", "");
    }

    /** 手写最小解析（payload 是本服务自己生成的固定字段结构）。 */
    private record Parsed(String owner, String kind, String paramsHash, String cursor,
                          String state, long expiry) {

        static Parsed fromJson(String json) {
            try {
                String owner = stringValue(json, "o");
                String kind = stringValue(json, "k");
                String hash = stringValue(json, "p");
                String cursor = stringValue(json, "c");
                String state = stringValue(json, "s");
                Long expiry = longValue(json, "x");
                if (owner == null || kind == null || hash == null || expiry == null) {
                    return null;
                }
                return new Parsed(owner, kind, hash, cursor == null ? "" : cursor,
                    state == null ? "" : state, expiry);
            } catch (RuntimeException malformed) {
                return null;
            }
        }

        private static String stringValue(String json, String key) {
            int at = json.indexOf("\"" + key + "\":\"");
            if (at < 0) {
                return null;
            }
            int start = at + key.length() + 4;
            StringBuilder out = new StringBuilder();
            for (int i = start; i < json.length(); i++) {
                char c = json.charAt(i);
                if (c == '\\' && i + 1 < json.length()) {
                    out.append(json.charAt(++i));
                    continue;
                }
                if (c == '"') {
                    return out.toString();
                }
                out.append(c);
            }
            return null;
        }

        private static Long longValue(String json, String key) {
            int at = json.indexOf("\"" + key + "\":");
            if (at < 0) {
                return null;
            }
            int start = at + key.length() + 3;
            int end = start;
            while (end < json.length() && (Character.isDigit(json.charAt(end))
                || (end == start && json.charAt(end) == '-'))) {
                end++;
            }
            if (end == start) {
                return null;
            }
            try {
                return Long.parseLong(json.substring(start, end));
            } catch (NumberFormatException overflow) {
                return null;
            }
        }
    }
}
