package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * 有声专辑的精简标识（{@code albumInfo.{albumId, name, authorName, cover}}）。
 *
 * <p>注意：专辑的 {@code finish}/{@code finishStatus} 表示<b>内容是否完结</b>，
 * 不是"主人是否听完"（§2.2），因此这里不带任何"已听/未听"语义的字段。
 */
public record AlbumBrief(String albumId, String name, String authorName, String cover) {

    public static AlbumBrief fromJson(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new AlbumBrief(WereadJson.text(node, "albumId"), WereadJson.text(node, "name"),
            WereadJson.text(node, "authorName"), WereadJson.text(node, "cover"));
    }
}
