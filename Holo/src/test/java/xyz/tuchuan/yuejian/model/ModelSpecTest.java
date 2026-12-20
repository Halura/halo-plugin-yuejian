package xyz.tuchuan.yuejian.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import run.halo.app.extension.Extension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.BeanFields;

/**
 * 八个模型的形状约束。
 *
 * <p>Halo 通过反射反序列化扩展对象，spec 字段漏写 getter/setter 只会在真实实例里炸；
 * 这里用反射把"每个字段都可读写"变成可重跑的检查，而不是靠人眼。嵌套值对象
 * （如发布快照）同样递归检查，避免"外层测过了、里层字段名写错"的漏网。
 */
class ModelSpecTest {

    /** 递归深度上限，防止值对象自引用导致无限递归。 */
    private static final int MAX_VALUE_OBJECT_DEPTH = 3;

    private static final List<Class<? extends Extension>> MODELS = List.of(
        YuejianEntry.class,
        YuejianPrivateNote.class,
        YuejianMedia.class,
        YuejianAnnotation.class,
        YuejianReadingStats.class,
        YuejianPublication.class,
        YuejianSyncRun.class,
        YuejianState.class);

    @Test
    void everyModelDeclaresGvkAndKindConstants() throws Exception {
        for (Class<? extends Extension> model : MODELS) {
            GVK gvk = model.getAnnotation(GVK.class);
            assertNotNull(gvk, model.getName() + " 缺少 @GVK");
            assertEquals(YuejianConstants.API_GROUP, gvk.group(), model.getSimpleName());
            assertEquals(YuejianConstants.API_VERSION, gvk.version(), model.getSimpleName());
            assertEquals(model.getSimpleName(), gvk.kind(), model.getSimpleName());
            assertEquals(constant(model, "KIND"), gvk.kind(), model.getSimpleName());
            assertEquals(constant(model, "PLURAL"), gvk.plural(), model.getSimpleName());
            String plural = gvk.plural();
            assertTrue(plural.equals(plural.toLowerCase()) && !plural.isBlank(),
                model.getSimpleName() + " 的 plural 必须是小写非空：" + plural);
        }
    }

    @Test
    void modelsAreDistinctAndInstantiable() throws Exception {
        Set<Class<?>> specs = new LinkedHashSet<>();
        for (Class<? extends Extension> model : MODELS) {
            Constructor<?> constructor = model.getDeclaredConstructor();
            assertTrue(Modifier.isPublic(constructor.getModifiers()),
                model.getSimpleName() + " 需要公开无参构造器（Halo 反序列化依赖）");
            Extension instance = (Extension) constructor.newInstance();
            Class<?> specClass = specClassOf(model);
            Object assigned = specClass.getDeclaredConstructor().newInstance();
            BeanFields.write(instance, "spec", assigned);
            assertEquals(assigned, BeanFields.read(instance, "spec"),
                model.getSimpleName() + " 的 spec 读写不一致");
            assertTrue(specs.add(specClass),
                "spec 类型被多个模型复用，字段合并会互相污染：" + specClass.getName());
        }
        assertEquals(MODELS.size(), specs.size());
    }

    @Test
    void specPropertiesRoundTripThroughBeanFields() throws Exception {
        for (Class<? extends Extension> model : MODELS) {
            Class<?> specClass = specClassOf(model);
            assertPropertiesRoundTrip(model.getSimpleName(), specClass, MAX_VALUE_OBJECT_DEPTH);
        }
    }

    private static void assertPropertiesRoundTrip(String label, Class<?> type, int depth)
        throws Exception {
        Object instance = type.getDeclaredConstructor().newInstance();
        Set<String> readable = BeanFields.readableProperties(type);
        assertTrue(readable.size() > 1, label + " 没有字段");
        // t23：以前这里用 if ("class".equals(property)) continue; —— 那是在迁就缺陷
        // （属性枚举把 Object.getClass() 当成了属性 class）。现在正面断言它不出现。
        assertFalse(readable.contains("class"),
            label + " 的属性集混入了 Object 的方法（class）；属性枚举不应包含 Object 自带方法");
        for (String property : readable) {
            assertTrue(BeanFields.canWrite(type, property), label + "." + property + " 缺 setter");
            Class<?> propertyType = propertyTypeOf(label, type, property);
            Object sample = sampleOf(label, property, propertyType, depth);
            if (sample == null) {
                fail(label + "." + property + " 的类型不受支持：" + propertyType.getName()
                    + "（spec 只允许 String/Boolean/Integer/Long/Instant/Java 集合/枚举/"
                    + "插件内的无参值对象）");
            }
            BeanFields.write(instance, property, sample);
            assertEquals(sample, BeanFields.read(instance, property),
                label + "." + property + " 往返不一致");
        }
    }

    private static Object sampleOf(String label, String property, Class<?> type, int depth)
        throws Exception {
        Optional<Object> simple = sampleValue(type);
        if (simple.isPresent()) {
            return simple.get();
        }
        if (depth <= 0 || type.isPrimitive() || type.getName().startsWith("java.")) {
            return null;
        }
        Constructor<?> constructor;
        try {
            constructor = type.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            return null;
        }
        if (!Modifier.isPublic(constructor.getModifiers())) {
            return null;
        }
        // 嵌套值对象：递归确认它自己的字段也都可读写，再作为样本写回外层
        assertPropertiesRoundTrip(label + "." + property, type, depth - 1);
        return constructor.newInstance();
    }

    private static String constant(Class<?> model, String name) throws Exception {
        return (String) model.getField(name).get(null);
    }

    private static Class<?> specClassOf(Class<?> model) {
        try {
            return model.getMethod("getSpec").getReturnType();
        } catch (NoSuchMethodException e) {
            throw new AssertionError(model.getSimpleName() + " 缺少 getSpec()", e);
        }
    }

    private static Class<?> propertyTypeOf(String label, Class<?> type, String property) {
        String suffix = Character.toUpperCase(property.charAt(0)) + property.substring(1);
        for (String prefix : List.of("get", "is")) {
            try {
                return type.getMethod(prefix + suffix).getReturnType();
            } catch (NoSuchMethodException ignored) {
                // 布尔原始类型用 isXxx，其余用 getXxx，两种都试一遍
            }
        }
        throw new AssertionError(label + " 的属性 " + property + " 找不到 getter");
    }

    private static Optional<Object> sampleValue(Class<?> type) {
        if (type == String.class) {
            return Optional.of("sample");
        }
        if (type == Boolean.class || type == boolean.class) {
            return Optional.of(Boolean.TRUE);
        }
        if (type == Integer.class || type == int.class) {
            return Optional.of(7);
        }
        if (type == Long.class || type == long.class) {
            return Optional.of(7L);
        }
        if (type == Instant.class) {
            return Optional.of(Instant.parse("2026-01-01T00:00:00Z"));
        }
        if (type == List.class) {
            return Optional.of(new ArrayList<>(List.of("x")));
        }
        if (type == Set.class) {
            return Optional.of(new LinkedHashSet<>(Set.of("x")));
        }
        if (type == Map.class) {
            return Optional.of(new LinkedHashMap<>(Map.of("k", "v")));
        }
        if (type.isEnum()) {
            Object[] values = type.getEnumConstants();
            return values.length == 0 ? Optional.empty() : Optional.of(values[0]);
        }
        return Optional.empty();
    }
}
