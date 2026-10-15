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
 *
 * <p>属性枚举的边界：**只认类自己（含父类/接口）声明的 getter/setter**，不含
 * {@link Object} 自带的公共方法（见 {@link #fromObject}）——{@code getClass()} 不是业务属性。
 */
public final class BeanFields {

    private BeanFields() {
    }

    /** 目标类型所有可读属性名（getX / isX）。 */
    public static Set<String> readableProperties(Class<?> type) {
        Set<String> names = new LinkedHashSet<>();
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || method.isSynthetic() || fromObject(method)) {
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
            if (method.getParameterCount() != 1 || method.isSynthetic() || fromObject(method)) {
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

    /**
     * 是否是 {@link Object} 自己声明的公共方法。
     *
     * <p>{@code getMethods()} 会把继承来的公共方法一起返回，其中 {@code Object.getClass()} 形状上
     * 完全像一个 getter，会被 {@link #propertyNameOfGetter} 推成属性名 {@code class}；它能通过
     * {@link #canRead} 却没有对应的 setter，于是把「整份可读属性集」交给 {@link FieldMerge}
     * 的调用点（笔记导入路径）每次都抛「目标对象缺少可写字段」。
     *
     * <p>这里按方法的<b>声明类</b>排除，而不是在 {@code FieldMerge} 里静默忽略 {@code class}：
     * 属性枚举本身就不该把 {@code Object} 的方法算成业务属性（{@code class}/{@code hashCode}/
     * {@code toString} 都不是）。
     */
    private static boolean fromObject(Method method) {
        return method.getDeclaringClass() == Object.class;
    }

    private static Method findGetter(Class<?> type, String property) {
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || method.isSynthetic() || fromObject(method)) {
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
            if (method.getParameterCount() != 1 || method.isSynthetic() || fromObject(method)) {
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
