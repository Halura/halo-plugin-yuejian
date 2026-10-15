package xyz.tuchuan.yuejian.support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 白名单投影：只把源对象的指定属性复制到输出 DTO。
 *
 * <p>DEVELOPMENT_PLAN.md §5.3/§5.4 要求所有对外响应只输出白名单 DTO，禁止把模型对象
 * 直接序列化给前端（模型里含 sourceSecret、ownerUsername、原始上游字段等）。
 * 这里按 <em>目标 DTO 的字段名</em> 反向取源对象同名字段：DTO 里没写的字段绝不会出现在响应里。
 */
public final class WhitelistMapper {

    private WhitelistMapper() {
    }

    /** 用 {@code factory} 造一个目标对象，并复制所有同名字段。 */
    public static <T> T map(Object source, Supplier<T> factory) {
        T target = factory.get();
        for (String property : BeanFields.writableProperties(target.getClass())) {
            if (BeanFields.canRead(source.getClass(), property)) {
                BeanFields.write(target, property, BeanFields.read(source, property));
            }
        }
        return target;
    }

    public static <T> List<T> mapAll(Collection<?> sources, Supplier<T> factory) {
        List<T> result = new ArrayList<>(sources == null ? 0 : sources.size());
        if (sources == null) {
            return result;
        }
        for (Object source : sources) {
            result.add(source == null ? null : map(source, factory));
        }
        return result;
    }

    /** 源类型与目标类型同名的字段名集合；供文档与测试核对白名单覆盖度。 */
    public static Set<String> sharedProperties(Class<?> sourceType, Class<?> targetType) {
        Set<String> shared = new LinkedHashSet<>(BeanFields.writableProperties(targetType));
        shared.retainAll(BeanFields.readableProperties(sourceType));
        return shared;
    }
}
