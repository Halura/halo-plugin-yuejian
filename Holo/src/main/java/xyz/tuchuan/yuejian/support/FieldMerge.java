package xyz.tuchuan.yuejian.support;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 按字段白名单合并写入。
 *
 * <p>DEVELOPMENT_PLAN.md §4.1 要求"按字段合并 + 版本检查，不整份盲写"：
 * 同步流程拿到的对象只允许写入它负责的字段，其余字段必须保持库里已有的值。
 * 这里用显式字段清单做合并，字段名写错（拼错、类型不存在）会直接抛异常。
 */
public final class FieldMerge {

    private FieldMerge() {
    }

    /**
     * 把 {@code source} 中列出的字段复制到 {@code target}，允许写入 null。
     *
     * @return 实际合并的字段名（保持入参顺序）
     */
    public static Set<String> merge(Object target, Object source, Collection<String> fields) {
        return merge(target, source, fields, true);
    }

    /**
     * 把 {@code source} 中列出的非空字段复制到 {@code target}；null 值跳过（不覆盖已有值）。
     *
     * @return 实际合并的字段名
     */
    public static Set<String> mergeNonNull(Object target, Object source, Collection<String> fields) {
        return merge(target, source, fields, false);
    }

    private static Set<String> merge(Object target, Object source, Collection<String> fields,
        boolean includeNull) {
        Objects.requireNonNull(target, "target 不能为空");
        Objects.requireNonNull(source, "source 不能为空");
        Objects.requireNonNull(fields, "fields 不能为空");

        Set<String> merged = new LinkedHashSet<>();
        for (String field : fields) {
            if (field == null || field.isBlank()) {
                throw new IllegalArgumentException("合并字段名不能为空");
            }
            if (!BeanFields.canRead(source.getClass(), field)) {
                throw new IllegalArgumentException(
                    "源对象缺少字段: " + source.getClass().getSimpleName() + "." + field);
            }
            if (!BeanFields.canWrite(target.getClass(), field)) {
                throw new IllegalArgumentException(
                    "目标对象缺少可写字段: " + target.getClass().getSimpleName() + "." + field);
            }
            Object value = BeanFields.read(source, field);
            if (value == null && !includeNull) {
                continue;
            }
            BeanFields.write(target, field, value);
            merged.add(field);
        }
        return merged;
    }
}
