package xyz.tuchuan.yuejian.support;

import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 极小的 JavaBean 反射读写工具。
 *
 * <p>本插件不引入 Lombok，也不希望依赖运行期的属性拷贝框架：模型与 DTO 的字段合并、
 * 白名单投影都靠这里的显式反射完成，缺失属性直接抛异常而不是静默跳过——静默跳过正是
 * "整份盲写/字段丢失"事故的来源。
 */
public final class BeanFields {

    private BeanFields() {
    }

    /** 目标类型所有可读属性名（getX / isX）。 */
    public static Set<String> readableProperties(Class<?> type) {
        Set<String> names = new LinkedHashSet<>();
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || method.isSynthetic()) {
                continue;
            }
            String name = propertyNameOfGetter(method);
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    /** 目标类型所有可写属性名（setX，单参数）。 */
    public static Set<String> writableProperties(Class<?> type) {
        Set<String> names = new LinkedHashSet<>();
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 1 || method.isSynthetic()) {
                continue;
            }
            String name = propertyNameOfSetter(method);
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    public static boolean canRead(Class<?> type, String property) {
        return findGetter(type, property) != null;
    }

    public static boolean canWrite(Class<?> type, String property) {
        return findSetter(type, property) != null;
    }

    public static boolean hasProperty(Class<?> type, String property) {
        return canRead(type, property) && canWrite(type, property);
    }

    /** 读取属性；缺失或访问失败都抛 {@link IllegalArgumentException}。 */
    public static Object read(Object bean, String property) {
        Method getter = findGetter(bean.getClass(), property);
        if (getter == null) {
            throw new IllegalArgumentException(
                "属性不可读: " + bean.getClass().getSimpleName() + "." + property);
        }
        try {
            return getter.invoke(bean);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(
                "读取属性失败: " + bean.getClass().getSimpleName() + "." + property, e);
        }
    }

    /** 写入属性；缺失或访问失败都抛 {@link IllegalArgumentException}。 */
    public static void write(Object bean, String property, Object value) {
        Method setter = findSetter(bean.getClass(), property);
        if (setter == null) {
            throw new IllegalArgumentException(
                "属性不可写: " + bean.getClass().getSimpleName() + "." + property);
        }
        Class<?> paramType = setter.getParameterTypes()[0];
        if (value != null && !isAssignable(paramType, value.getClass())) {
            throw new IllegalArgumentException(
                "属性类型不匹配: " + bean.getClass().getSimpleName() + "." + property
                    + " 期望 " + paramType.getSimpleName() + "，实际 " + value.getClass().getSimpleName());
        }
        try {
            setter.invoke(bean, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(
                "写入属性失败: " + bean.getClass().getSimpleName() + "." + property, e);
        }
    }

    private static boolean isAssignable(Class<?> declared, Class<?> actual) {
        if (declared.isAssignableFrom(actual)) {
            return true;
        }
        // 允许原生类型的包装类
        return (declared == int.class && actual == Integer.class)
            || (declared == long.class && actual == Long.class)
            || (declared == boolean.class && actual == Boolean.class);
    }

    private static Method findGetter(Class<?> type, String property) {
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || method.isSynthetic()) {
                continue;
            }
            if (Objects.equals(property, propertyNameOfGetter(method))) {
                return method;
            }
        }
        return null;
    }

    private static Method findSetter(Class<?> type, String property) {
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 1 || method.isSynthetic()) {
                continue;
            }
            if (Objects.equals(property, propertyNameOfSetter(method))) {
                return method;
            }
        }
        return null;
    }

    private static String propertyNameOfGetter(Method method) {
        String name = method.getName();
        Class<?> returnType = method.getReturnType();
        if (returnType == void.class) {
            return null;
        }
        if (name.startsWith("get") && name.length() > 3) {
            return decapitalize(name.substring(3));
        }
        if (name.startsWith("is") && name.length() > 2
            && (returnType == boolean.class || returnType == Boolean.class)) {
            return decapitalize(name.substring(2));
        }
        return null;
    }

    private static String propertyNameOfSetter(Method method) {
        String name = method.getName();
        if (name.startsWith("set") && name.length() > 3) {
            return decapitalize(name.substring(3));
        }
        return null;
    }

    private static String decapitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        if (name.length() > 1 && Character.isUpperCase(name.charAt(1))) {
            // 形如 getISBN -> ISBN，保持原样
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
