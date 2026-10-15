package xyz.tuchuan.yuejian.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;

/**
 * {@link BeanFields} 的属性枚举边界（t23 的回归测试）。
 *
 * <p>缺陷来源：真实同步的 NOTEBOOKS 组件报
 * {@code IllegalArgumentException：目标对象缺少可写字段: YuejianEntrySpec.class}。
 * 根因是 {@code readableProperties} 把继承自 {@link Object} 的公共无参方法也算成属性，
 * {@code Object.getClass()} 于是变成了属性名 {@code class}：它能通过 {@link BeanFields#canRead}
 * （有 {@code getClass()}）却过不了 {@link BeanFields#canWrite}（没有 {@code setClass}），
 * 而 {@code EntryRepository.upsertFromSource} 正是把「整份可读属性集」直接交给
 * {@link FieldMerge#merge} —— 于是**每次**笔记导入都必抛。
 *
 * <p>本测试用真实模型的真实调用形状（「可读属性集全量喂给 FieldMerge」）复现该事故，
 * 而不是只断言一个字符串。
 */
class BeanFieldsTest {

    @Test
    @DisplayName("继承自 Object 的公共方法不得被当成属性（class/hashCode/toString）")
    void objectMethodsAreNotProperties() {
        Set<String> readable = BeanFields.readableProperties(YuejianEntry.YuejianEntrySpec.class);
        assertThat(readable)
            .as("readableProperties 不能把 Object.getClass() 当成属性 class")
            .doesNotContain("class");

        assertThat(BeanFields.readableProperties(PlainBean.class))
            .doesNotContain("class", "hashCode", "toString");
        assertThat(BeanFields.writableProperties(PlainBean.class))
            .doesNotContain("class", "hashCode", "toString");

        assertThat(BeanFields.canRead(PlainBean.class, "class")).isFalse();
        assertThat(BeanFields.canWrite(PlainBean.class, "class")).isFalse();
        assertThat(BeanFields.hasProperty(PlainBean.class, "class")).isFalse();
    }

    @Test
    @DisplayName("NOTEBOOKS 事故路径：整份可读属性集直接交给 FieldMerge.merge 不得抛异常")
    void entrySpecUpsertFromSourcePathDoesNotThrow() {
        var target = new YuejianEntry.YuejianEntrySpec();
        var source = new YuejianEntry.YuejianEntrySpec();
        source.setSourceId("b-" + "0".repeat(64));
        source.setTitle("测试书");

        // 与 EntryRepository.upsertFromSource(:144) 完全相同的字段来源
        Set<String> fields =
            new LinkedHashSet<>(BeanFields.readableProperties(YuejianEntry.YuejianEntrySpec.class));

        assertThatCode(() -> FieldMerge.merge(target, source, fields))
            .as("整份可读属性集合并必须成功；报 '缺少可写字段: …class' 说明属性枚举混入了 Object 方法")
            .doesNotThrowAnyException();
        assertThat(target.getSourceId()).isEqualTo("b-" + "0".repeat(64));
        assertThat(target.getTitle()).isEqualTo("测试书");
    }

    @Test
    @DisplayName("笔记条目的同类路径（AnnotationRepository 用的字段集）同样不得抛异常")
    void annotationSpecUpsertPathDoesNotThrow() {
        var target = new YuejianAnnotation.YuejianAnnotationSpec();
        var source = new YuejianAnnotation.YuejianAnnotationSpec();
        source.setSourceId("ann-" + "0".repeat(64));

        Set<String> fields = new LinkedHashSet<>(
            BeanFields.readableProperties(YuejianAnnotation.YuejianAnnotationSpec.class));

        assertThatCode(() -> FieldMerge.mergeNonNull(target, source, fields))
            .doesNotThrowAnyException();
        assertThat(target.getSourceId()).isEqualTo("ann-" + "0".repeat(64));
    }

    @Test
    @DisplayName("可读即应可写：两条被事故路径使用的 spec 不得有「只有 getter」的属性")
    void everyReadablePropertyIsWritable() {
        for (Class<?> type : new Class<?>[] {YuejianEntry.YuejianEntrySpec.class,
            YuejianAnnotation.YuejianAnnotationSpec.class}) {
            for (String property : BeanFields.readableProperties(type)) {
                assertThat(BeanFields.canWrite(type, property))
                    .as("%s.%s 可读却不可写（FieldMerge 会因此抛异常）",
                        type.getSimpleName(), property)
                    .isTrue();
            }
        }
    }

    /** 一个最普通的 Bean：只有 id/name 两个属性 + 继承来的 Object 方法。 */
    public static class PlainBean {

        private String id;

        private String name;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }
}
