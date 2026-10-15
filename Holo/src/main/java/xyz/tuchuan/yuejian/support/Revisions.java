package xyz.tuchuan.yuejian.support;

import java.util.regex.Pattern;

/**
 * metadata.version 与对外 revision 字符串的转换。
 *
 * <p>DEVELOPMENT_PLAN.md §4.1 要求：含 revision 的 DTO 一律把 {@code metadata.version}
 * 转成十进制字符串，避免前端把 Long 当浮点或双精度处理而丢精度。
 */
public final class Revisions {

    private static final Pattern DECIMAL = Pattern.compile("0|[1-9][0-9]{0,18}");

    private Revisions() {
    }

    /** Long 版本 → 十进制字符串；null 保持 null（表示"还没有版本"）。 */
    public static String of(Long version) {
        return version == null ? null : Long.toString(version);
    }

    /** 是否是合法的十进制版本字符串（不接受符号、前导 0、非数字）。 */
    public static boolean isDecimal(String revision) {
        return revision != null && DECIMAL.matcher(revision).matches();
    }

    /**
     * 十进制字符串 → Long 版本。
     *
     * @throws IllegalArgumentException 非法格式
     */
    public static Long parse(String revision) {
        if (!isDecimal(revision)) {
            throw new IllegalArgumentException("revision must be a decimal string");
        }
        return Long.parseLong(revision);
    }

    /**
     * 校验客户端携带的 revision 是否等于当前版本（乐观锁的实际实现点）。
     *
     * <p>为什么必须自己做：Halo 的 {@code ReactiveExtensionClient.update()} 会用服务端
     * 最新对象的 version 落库，客户端带来的 version 不参与比较，所以"整份盲写"不会被框架拦住。
     *
     * @param expected 客户端携带的 revision；null/空白 → 428
     * @param currentVersion 当前对象的 metadata.version；null 表示对象还不存在（视为 "0"）
     */
    public static void requireMatches(String expected, Long currentVersion) {
        if (expected == null || expected.isBlank()) {
            throw new YuejianApiException(ApiErrorCode.VERSION_REQUIRED,
                "缺少 revision，请先读取当前数据再提交");
        }
        if (!isDecimal(expected)) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                "revision 必须是十进制字符串");
        }
        String current = of(currentVersion);
        if (current == null) {
            current = "0";
        }
        if (!current.equals(expected)) {
            throw new YuejianApiException(ApiErrorCode.VERSION_CONFLICT,
                "数据已被其它请求更新，请重新读取后再提交");
        }
    }
}
