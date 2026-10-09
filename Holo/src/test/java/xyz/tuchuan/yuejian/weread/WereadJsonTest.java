package xyz.tuchuan.yuejian.weread;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 上游 JSON 读取语义（§2.4："没有值与真实 0 要区分"）。
 */
class WereadJsonTest {

    private static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (Exception invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    @Test
    @DisplayName("缺失返回 null，真实 0 返回 0")
    void missingIsNotZero() {
        JsonNode node = json("{\"zero\":0,\"emptyText\":\"\",\"nullValue\":null}");

        assertThat(WereadJson.integer(node, "zero")).isZero();
        assertThat(WereadJson.integer(node, "missing")).isNull();
        assertThat(WereadJson.integer(node, "nullValue")).isNull();
        assertThat(WereadJson.text(node, "emptyText")).isEmpty();
        assertThat(WereadJson.text(node, "missing")).isNull();
    }

    @Test
    @DisplayName("类型不符视为缺失，不做隐式转换")
    void typeMismatchIsMissing() {
        JsonNode node = json(
            "{\"textAsNumber\":\"12\",\"numberAsText\":12,\"floatAsInt\":1.5,\"boolAsInt\":true}");

        assertThat(WereadJson.integer(node, "textAsNumber")).isNull();
        assertThat(WereadJson.text(node, "numberAsText")).isNull();
        assertThat(WereadJson.integer(node, "floatAsInt")).isNull();
        assertThat(WereadJson.integer(node, "boolAsInt")).isNull();
        // 数字节点读成 long 是合法的；读成文本才是不做隐式转换。
        assertThat(WereadJson.longValue(node, "numberAsText")).isEqualTo(12L);
    }

    @Test
    @DisplayName("标记位只认 1/0 与 true/false，其它值算未知")
    void flags() {
        JsonNode node = json(
            "{\"one\":1,\"zero\":0,\"yes\":true,\"no\":false,\"two\":2,\"text\":\"1\"}");

        assertThat(WereadJson.flag(node, "one")).isTrue();
        assertThat(WereadJson.flag(node, "zero")).isFalse();
        assertThat(WereadJson.flag(node, "yes")).isTrue();
        assertThat(WereadJson.flag(node, "no")).isFalse();
        assertThat(WereadJson.flag(node, "two")).isNull();
        assertThat(WereadJson.flag(node, "text")).isNull();
        assertThat(WereadJson.flag(node, "missing")).isNull();
    }

    @Test
    @DisplayName("非数组返回空列表；数组元素按原顺序取出")
    void arrays() {
        JsonNode node = json("{\"list\":[1,2,3],\"object\":{},\"text\":\"abc\"}");

        assertThat(WereadJson.array(node, "list")).hasSize(3);
        assertThat(WereadJson.array(node, "object")).isEmpty();
        assertThat(WereadJson.array(node, "text")).isEmpty();
        assertThat(WereadJson.array(node, "missing")).isEmpty();
        assertThat(WereadJson.textValue(WereadJson.array(node, "list").get(0))).isNull();
    }

    @Test
    @DisplayName("分桶保留原始键值，非整数键值被跳过而不销毁原数据")
    void longMap() {
        JsonNode node = json("{\"times\":{\"1700000000\":3600,\"1700086400\":1800,"
            + "\"odd\":\"x\",\"float\":1.5}}");

        Map<String, Long> times = WereadJson.longMap(node, "times");
        assertThat(times).containsEntry("1700000000", 3600L).containsEntry("1700086400", 1800L);
        assertThat(times).doesNotContainKeys("odd", "float");
        assertThat(WereadJson.longMap(node, "missing")).isEmpty();
    }

    @Test
    @DisplayName("游标字段支持字符串与整数两种上游写法")
    void cursorValues() {
        JsonNode node = json("{\"textCursor\":\"abc\",\"numberCursor\":1700001000,"
            + "\"floatCursor\":1.5,\"boolCursor\":true,\"blank\":\"  \"}");

        assertThat(WereadJson.textOrNumber(node, "textCursor")).isEqualTo("abc");
        assertThat(WereadJson.textOrNumber(node, "numberCursor")).isEqualTo("1700001000");
        assertThat(WereadJson.textOrNumber(node, "floatCursor")).isNull();
        assertThat(WereadJson.textOrNumber(node, "boolCursor")).isNull();
        assertThat(WereadJson.textOrNumber(node, "blank")).isNull();
        assertThat(WereadJson.textOrNumber(node, "missing")).isNull();
    }

    @Test
    @DisplayName("小数字段只认浮点，整数不算比例")
    void decimals() {
        JsonNode node = json("{\"ratio\":0.2,\"whole\":1}");

        assertThat(WereadJson.decimal(node, "ratio")).isEqualTo(0.2d);
        assertThat(WereadJson.decimal(node, "whole")).isNull();
        assertThat(WereadJson.decimal(node, "missing")).isNull();
    }

    @Test
    @DisplayName("字符串列表跳过非文本项")
    void stringLists() {
        JsonNode node = json("{\"tags\":[\"笔记最多\",1,\"单日阅读最久\"]}");

        assertThat(WereadJson.stringList(node, "tags")).containsExactly("笔记最多", "单日阅读最久");
        assertThat(WereadJson.stringList(node, "missing")).isEmpty();
    }
}
