package xyz.tuchuan.yuejian.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * 稳定 ID 生成规则。
 *
 * <p>规则取自 DEVELOPMENT_PLAN.md §4.1/§4.2，哈希输入的分隔符与编码在此固定，
 * 并与 {@code docs/data-model.md} 一一对应。任何改动都会改变已入库对象的名称，
 * 因此这里的字符串拼接属于对外契约，不能随手调整。
 *
 * <ul>
 *   <li>书目：{@code e-} + sha256({@code sourceType + ":" + sourceId})</li>
 *   <li>划线/想法：{@code a-} + sha256({@code sourceKind + ":" + entryId + ":" + sourceId})</li>
 *   <li>统计：{@code s-} + sha256({@code periodKey})</li>
 *   <li>公开快照：{@code p-} + sha256({@code kind + ":" + sourceRef})</li>
 * </ul>
 *
 * <p>哈希一律取 UTF-8 编码后的完整 64 位小写十六进制（不截断、不改大小写）。
 */
public final class StableIds {

    /** 微信读书书架的固定 sourceId（整架同步使用）。 */
    public static final String MP_COLLECTION_SOURCE_ID = "collection";

    /** Halo 自定义模型 metadata.name 的最大长度。 */
    public static final int NAME_MAX_LENGTH = 253;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** metadata.name 规则：小写字母数字与 '-'，且首尾必须是字母数字。 */
    private static final Pattern NAME_PATTERN = Pattern.compile("[a-z0-9]([-a-z0-9]*[a-z0-9])?");

    private StableIds() {
    }

    /** 书目 ID：{@code e-<sha256(sourceType:sourceId)>}。 */
    public static String entryId(String sourceType, String sourceId) {
        return "e-" + sha256Hex(join(sourceType, sourceId));
    }

    /** 划线/想法 ID：{@code a-<sha256(sourceKind:entryId:sourceId)>}。 */
    public static String annotationId(String sourceKind, String entryId, String sourceId) {
        return "a-" + sha256Hex(join(sourceKind, entryId, sourceId));
    }

    /** 统计 ID：{@code s-<sha256(periodKey)>}。 */
    public static String statsId(String periodKey) {
        return "s-" + sha256Hex(periodKey);
    }

    /** 公开快照 ID：{@code p-<sha256(kind:sourceRef)>}。 */
    public static String publicationId(String kind, String sourceRef) {
        return "p-" + sha256Hex(join(kind, sourceRef));
    }

    /** 完整 SHA-256 小写十六进制；输入用 UTF-8 编码。 */
    public static String sha256Hex(String input) {
        if (input == null) {
            throw new IllegalArgumentException("hash input must not be null");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) {
                builder.append(HEX[(b >> 4) & 0xf]).append(HEX[b & 0xf]);
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK but was not found", e);
        }
    }

    /** 是否是合法的 Halo 对象名（用于把库外输入挡在写入之前）。 */
    public static boolean isValidName(String name) {
        return name != null
            && !name.isBlank()
            && name.length() <= NAME_MAX_LENGTH
            && NAME_PATTERN.matcher(name).matches();
    }

    private static String join(String... parts) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null) {
                throw new IllegalArgumentException("hash input part must not be null");
            }
            if (i > 0) {
                builder.append(':');
            }
            builder.append(parts[i]);
        }
        return builder.toString();
    }
}
