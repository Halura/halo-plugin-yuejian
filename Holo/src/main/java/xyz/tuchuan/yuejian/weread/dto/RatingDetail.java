package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * 评分标签（如 {@code {"title":"神作","count":12}}）。
 *
 * <p>上游在不同端点给出的 {@code newRatingDetail} 结构并不一致（{@code /book/info} 的内层
 * 字段未在技能快照中被证实），所以这里只提取已证实存在的两个字段，其余内层键<b>不猜</b>，
 * 记录为 UNKNOWN。
 */
public record RatingDetail(String title, Integer count) {

    public static RatingDetail fromJson(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new RatingDetail(WereadJson.text(node, "title"), WereadJson.integer(node, "count"));
    }
}
