package xyz.tuchuan.yuejian.weread;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 上游 JSON 的保守读取工具（DEVELOPMENT_PLAN.md §2.4、§7.3）。
 *
 * <p>四个不妥协的语义：
 * <ol>
 *   <li><b>缺失与 0 不同</b>：字段不存在返回 {@code null}，字段是 0 就返回 0。
 *       计划明确要求"没有值与真实 0 要区分"，所以这里不做任何默认值填补。</li>
 *   <li><b>类型不符视为缺失</b>：字符串字段收到数字、整数字段收到小数或字符串，一律返回
 *       {@code null} 并保留原样不转换——猜类型就是在伪造上游契约。</li>
 *   <li><b>不丢弃未知键</b>：对象型字段（如 {@code readTimes} 分桶）整体保留，调用方
 *       既能拿到原始键值，也能按数值键排序出图表数据。</li>
 *   <li>所有方法对 {@code null} 父节点安全，不抛异常；上游结构异常由上层的结构校验负责。</li>
 * </ol>
 */
public final class WereadJson {

    private WereadJson() {
    }

    /** 子节点；不存在或为 JSON null 时返回 null。 */
    public static JsonNode child(JsonNode parent, String field) {
        if (parent == null || field == null) {
            return null;
        }
        JsonNode node = parent.get(field);
        return node == null || node.isNull() ? null : node;
    }

    /** 文本字段；非文本节点返回 null（不把数字/对象转成字符串）。 */
    public static String text(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        return node != null && node.isTextual() ? node.textValue() : null;
    }

    /** 整数字段；非整数节点（浮点、字符串、布尔）返回 null。 */
    public static Integer integer(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        return node != null && node.isIntegralNumber() ? node.intValue() : null;
    }

    /** 长整数字段；规则同 {@link #integer}。 */
    public static Long longValue(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        return node != null && node.isIntegralNumber() ? node.longValue() : null;
    }

    /** 小数字段；只有浮点节点算数（整数不算，避免把计数当比例）。 */
    public static Double decimal(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        return node != null && node.isFloatingPointNumber() ? node.doubleValue() : null;
    }

    /** 字符串列表；非数组返回空列表，数组内的非文本项被跳过。 */
    public static List<String> stringList(JsonNode parent, String field) {
        List<String> values = new ArrayList<>();
        for (JsonNode item : array(parent, field)) {
            if (item.isTextual()) {
                values.add(item.textValue());
            }
        }
        return Collections.unmodifiableList(values);
    }

    /**
     * 游标字段：上游游标既可能是字符串也可能是数字（{@code sort}/{@code searchIdx}/{@code idx}），
     * 这里只在"文本或整数"这两种确定可无损转成字符串的情况下取值，其它类型返回 null。
     */
    public static String textOrNumber(JsonNode parent, String field) {
        return textOrNumberValue(child(parent, field));
    }

    /** 同 {@link #textOrNumber(JsonNode, String)}，但直接作用在节点上（数组元素游标）。 */
    public static String textOrNumberValue(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isTextual()) {
            String text = node.textValue();
            return text == null || text.isBlank() ? null : text;
        }
        if (node.isIntegralNumber()) {
            return String.valueOf(node.longValue());
        }
        return null;
    }

    /** 节点级文本读取（数组元素里取字段）。 */
    public static String textValue(JsonNode node) {
        return node != null && node.isTextual() ? node.textValue() : null;
    }

    /**
     * 上游常用的 1/0 标记位。
     *
     * <p>1/true → {@code TRUE}，0/false → {@code FALSE}，缺失或其它值 → {@code null}。
     * 这样 {@code secret: 0}（明确公开）与没有这个字段（未知）不会被混为一谈。
     */
    public static Boolean flag(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        if (node == null) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            int value = node.intValue();
            if (value == 1) {
                return Boolean.TRUE;
            }
            if (value == 0) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    /** 数组字段；不是数组时返回空列表。 */
    public static List<JsonNode> array(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<JsonNode> items = new ArrayList<>(node.size());
        node.forEach(items::add);
        return Collections.unmodifiableList(items);
    }

    /** 对象字段；不是对象时返回 null。 */
    public static JsonNode object(JsonNode parent, String field) {
        JsonNode node = child(parent, field);
        return node != null && node.isObject() ? node : null;
    }

    /** 对象字段里的键值对；值不是整数的键会被跳过（保留在原始节点里，未被销毁）。 */
    public static Map<String, Long> longMap(JsonNode parent, String field) {
        JsonNode node = object(parent, field);
        if (node == null) {
            return Map.of();
        }
        Map<String, Long> values = new LinkedHashMap<>();
        node.properties().forEach(entry -> {
            JsonNode value = entry.getValue();
            if (value != null && value.isIntegralNumber()) {
                values.put(entry.getKey(), value.longValue());
            }
        });
        return Collections.unmodifiableMap(values);
    }
}
