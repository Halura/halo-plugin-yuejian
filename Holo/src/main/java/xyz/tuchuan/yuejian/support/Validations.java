package xyz.tuchuan.yuejian.support;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Objects;

/**
 * 写接口的字段校验工具（长度/枚举/范围/字节数）。
 *
 * <p>为什么不用 Bean Validation 自动校验：Halo 的函数式端点不会自动触发校验，
 * 官方文档要求自己拿 {@code Validator} 显式调用；而"显式调用一个反射校验器"与
 * "显式调用这些方法"的可审计性相同，后者还没有额外运行期依赖。校验失败一律抛
 * {@link YuejianApiException}（400 VALIDATION_FAILED），错误信息只含字段名与规则，
 * <strong>不回显字段值</strong>，避免把私人正文带进错误响应或日志。
 */
public final class Validations {

    private Validations() {
    }

    public static void require(boolean condition, String message) {
        if (!condition) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, message);
        }
    }

    public static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, label + " 不能为空");
        }
        return value;
    }

    public static String requireLength(String value, String label, int maxChars) {
        if (value != null && value.length() > maxChars) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                label + " 超过长度上限 " + maxChars);
        }
        return value;
    }

    public static String requireUtf8Bytes(String value, String label, int maxBytes) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                label + " 超过字节上限 " + maxBytes);
        }
        return value;
    }

    public static String requireEnum(String value, String label, Collection<String> allowed) {
        if (value == null || !allowed.contains(value)) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                label + " 取值不合法，允许值: " + String.join(", ", allowed));
        }
        return value;
    }

    public static Integer requireRange(Integer value, String label, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                label + " 超出范围 [" + min + ", " + max + "]");
        }
        return value;
    }

    public static Long requireRange(Long value, String label, long min, long max) {
        if (value != null && (value < min || value > max)) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                label + " 超出范围 [" + min + ", " + max + "]");
        }
        return value;
    }

    /** 校验对象名称（metadata.name / 资源名）。 */
    public static String requireName(String name, String label) {
        Objects.requireNonNull(label, "label");
        requireNonBlank(name, label);
        if (!StableIds.isValidName(name)) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                label + " 不是合法资源名（小写字母数字与 -，首尾必须是字母数字，长度 ≤ "
                    + StableIds.NAME_MAX_LENGTH + "）");
        }
        return name;
    }
}
