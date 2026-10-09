package xyz.tuchuan.yuejian.weread;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.weread.dto.BookDetail;
import xyz.tuchuan.yuejian.weread.dto.BookProgress;
import xyz.tuchuan.yuejian.weread.dto.BookmarkList;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;
import xyz.tuchuan.yuejian.weread.dto.MyReviews;
import xyz.tuchuan.yuejian.weread.dto.NotebookOverview;
import xyz.tuchuan.yuejian.weread.dto.ReadingStats;
import xyz.tuchuan.yuejian.weread.dto.Recommendations;
import xyz.tuchuan.yuejian.weread.dto.SearchResults;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;
import xyz.tuchuan.yuejian.weread.dto.SimilarBooks;

/**
 * 十一个接口的类型化入口（DEVELOPMENT_PLAN.md §7.2）。
 *
 * <p>这一层只做三件事，且只做这三件事：
 * <ol>
 *   <li><b>参数拼装</b>：参数名与取值完全按技能快照——注意 {@code /review/list/mine} 的参数名是
 *       小写 {@code bookid}，{@code /store/search} 不传 {@code count}（用上游默认），
 *       {@code /book/similar} 的 {@code count}/{@code maxIdx} 必须显式传；</li>
 *   <li><b>本地参数校验</b>：明显非法的入参在出站之前就失败（空白 bookId 等），
 *       不把错误参数发给上游浪费额度；</li>
 *   <li><b>DTO 映射</b>：{@code JsonNode} → 类型化 record，单位换算在 {@link Units}/{@code dto} 里。</li>
 * </ol>
 *
 * <p>本层<b>不做</b>缓存、不做重试、不写状态——重试/限速在 {@link WereadGatewayClient}，
 * 缓存与状态在 T04/T06。{@code raw} 只给连接自检这类"只读安全"场景用。
 */
@Component
public class WereadApi {

    /** 阅读统计允许的模式（其余值在出站前拒绝）。 */
    private static final Set<String> READ_MODES =
        Set.of(WereadGateway.READ_MODE_WEEKLY, WereadGateway.READ_MODE_MONTHLY,
            WereadGateway.READ_MODE_ANNUALLY, WereadGateway.READ_MODE_OVERALL);

    private final WereadGatewayClient client;

    public WereadApi(WereadGatewayClient client) {
        this.client = client;
    }

    // ---- 1. 书架 ----

    /** {@code /shelf/sync}：无业务参数。 */
    public Mono<ShelfSnapshot> shelfSync() {
        return call(WereadGateway.API_SHELF_SYNC, Map.of(), ShelfSnapshot::fromJson);
    }

    // ---- 2. 书籍详情 ----

    /** {@code /book/info}。 */
    public Mono<BookDetail> bookInfo(String bookId) {
        if (isBlank(bookId)) {
            return Mono.error(WereadException.invalidInput("bookId 不能为空"));
        }
        return call(WereadGateway.API_BOOK_INFO, params("bookId", bookId), BookDetail::fromJson);
    }

    // ---- 3. 目录 ----

    /** {@code /book/chapterinfo}。 */
    public Mono<ChapterCatalog> chapterInfo(String bookId) {
        if (isBlank(bookId)) {
            return Mono.error(WereadException.invalidInput("bookId 不能为空"));
        }
        return call(WereadGateway.API_CHAPTER_INFO, params("bookId", bookId),
            ChapterCatalog::fromJson);
    }

    // ---- 4. 阅读进度 ----

    /** {@code /book/getprogress}。 */
    public Mono<BookProgress> bookProgress(String bookId) {
        if (isBlank(bookId)) {
            return Mono.error(WereadException.invalidInput("bookId 不能为空"));
        }
        return call(WereadGateway.API_BOOK_PROGRESS, params("bookId", bookId),
            BookProgress::fromJson);
    }

    // ---- 5. 笔记本概览 ----

    /**
     * {@code /user/notebooks}：{@code count} 固定 50，翻页游标是上一页最后一项的 {@code sort}。
     *
     * @param lastSort 上一页最后一项的 {@code sort}；第一页传 null 或 {@code "0"}
     */
    public Mono<NotebookOverview> notebooks(String lastSort) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("count", WereadGateway.NOTEBOOKS_PAGE_SIZE);
        if (lastSort != null && !lastSort.isBlank()) {
            params.put("lastSort", numericCursor(lastSort));
        }
        return call(WereadGateway.API_NOTEBOOKS, params, NotebookOverview::fromJson);
    }

    // ---- 6. 划线（接口名含 bookmark，返回的是划线）----

    /** {@code /book/bookmarklist}。 */
    public Mono<BookmarkList> bookmarkList(String bookId) {
        if (isBlank(bookId)) {
            return Mono.error(WereadException.invalidInput("bookId 不能为空"));
        }
        return call(WereadGateway.API_BOOKMARK_LIST, params("bookId", bookId),
            BookmarkList::fromJson);
    }

    // ---- 7. 我的想法/点评 ----

    /**
     * {@code /review/list/mine}。
     *
     * <p>参数名是<b>小写 {@code bookid}</b>；{@code synckey} 首页传 {@code "0"}，
     * 之后用回包的 {@code synckey}。
     */
    public Mono<MyReviews> myReviews(String bookid, String synckey) {
        if (isBlank(bookid)) {
            return Mono.error(WereadException.invalidInput("bookid 不能为空"));
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("bookid", bookid);
        params.put("synckey", numericCursor(synckey));
        params.put("count", WereadGateway.REVIEWS_PAGE_SIZE);
        return call(WereadGateway.API_REVIEWS_MINE, params, MyReviews::fromJson);
    }

    // ---- 8. 阅读统计 ----

    /**
     * {@code /readdata/detail}。
     *
     * @param mode 四选一；null/空白用默认 monthly
     * @param baseTime 0 = 当前周期（上游会归一化到周一/月初/年初）；overall 固定 0
     */
    public Mono<ReadingStats> readData(String mode, Long baseTime) {
        String effective = isBlank(mode) ? WereadGateway.READ_MODE_DEFAULT : mode.trim();
        if (!READ_MODES.contains(effective)) {
            return Mono.error(WereadException.invalidInput(
                "mode 只支持 weekly/monthly/annually/overall"));
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mode", effective);
        params.put("baseTime", baseTime == null ? 0L : baseTime);
        return call(WereadGateway.API_READ_DATA, params, ReadingStats::fromJson);
    }

    // ---- 9. 搜索（电子书）----

    /**
     * {@code /store/search}，固定 {@code scope=10}（电子书）。
     *
     * <p><b>不传 {@code count}</b>：技能快照明确"用户没指定就别传"。
     * 解析时不按回包 scope 过滤（回包常见 17）。
     *
     * @param maxIdx 首页 0，之后用上一页最后一条的 {@code searchIdx}
     */
    public Mono<SearchResults> searchEbooks(String keyword, String maxIdx) {
        if (isBlank(keyword)) {
            return Mono.error(WereadException.invalidInput("keyword 不能为空"));
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("keyword", keyword.trim());
        params.put("scope", WereadGateway.SEARCH_SCOPE_EBOOK);
        params.put("maxIdx", numericCursor(maxIdx));
        return call(WereadGateway.API_STORE_SEARCH, params, SearchResults::fromJson);
    }

    // ---- 10. 推荐 ----

    /** {@code /book/recommend}：{@code count} 固定 12，游标用上一页最后一条 {@code searchIdx}。 */
    public Mono<Recommendations> recommend(String maxIdx) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("count", WereadGateway.RECOMMEND_PAGE_SIZE);
        params.put("maxIdx", numericCursor(maxIdx));
        return call(WereadGateway.API_BOOK_RECOMMEND, params, Recommendations::fromJson);
    }

    // ---- 11. 相似推荐 ----

    /**
     * {@code /book/similar}：{@code count}/{@code maxIdx} <b>必须显式传</b>。
     *
     * @param maxIdx 首页 0，之后用上一页最后一条的 {@code idx}
     * @param sessionId 首页 null，之后用上一页回包的 {@code booksimilar.sessionId}
     */
    public Mono<SimilarBooks> similar(String bookId, String maxIdx, String sessionId) {
        if (isBlank(bookId)) {
            return Mono.error(WereadException.invalidInput("bookId 不能为空"));
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("bookId", bookId);
        params.put("count", WereadGateway.SIMILAR_PAGE_SIZE);
        params.put("maxIdx", numericCursor(maxIdx));
        if (sessionId != null && !sessionId.isBlank()) {
            params.put("sessionId", sessionId.trim());
        }
        return call(WereadGateway.API_BOOK_SIMILAR, params, SimilarBooks::fromJson);
    }

    // ---- 通用入口（只读自检用：T04 的连接诊断按当前 Secret 调 /shelf/sync）----

    /**
     * 原样调用一个 {@code api_name}，返回上游 JSON。
     *
     * <p>仅供已实现接口与只读自检使用；不要在业务代码里用字符串随便拼 {@code api_name}。
     */
    public Mono<ObjectNode> raw(String apiName,
        Map<String, Object> params) {
        return client.call(apiName, params);
    }

    /** 上游要求升级协议的提示（不可信文本，已清洗）。 */
    public Mono<String> upgradeMessage() {
        return Mono.justOrEmpty(client.upgradeMessage());
    }

    /** 是否处于升级暂停（true 时不再发起任何出站请求）。 */
    public boolean upgradeRequired() {
        return client.upgradeRequired();
    }

    /** 只在"按新文档完成适配并回归"之后调用。 */
    public void clearUpgrade() {
        client.clearUpgrade();
    }

    /** 诊断信息（不含凭据）。 */
    public Map<String, Object> diagnostics() {
        return client.diagnostics();
    }

    // ---- 内部 ----

    private <T> Mono<T> call(String apiName, Map<String, Object> params,
        Function<ObjectNode, T> mapper) {
        return client.call(apiName, params).map(root -> {
            T mapped = mapper.apply(root);
            if (mapped == null) {
                throw WereadException.badResponse("响应缺少必需的对象结构");
            }
            return mapped;
        });
    }

    private static Map<String, Object> params(String key, Object value) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(key, value);
        return map;
    }

    /**
     * 数字型游标归一化（{@code maxIdx}/{@code lastSort}/{@code synckey} 上游都声明为 int）。
     *
     * <p>空值 → 首页数字游标 {@code 0}（过期游标重开第一页的能力在这里）；
     * 纯十进制文本 → 发成 JSON 数字；其它取值（上游偶尔回字符串游标）原样透传，
     * 不擅自丢掉调用方给的值。
     */
    private static Object numericCursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return WereadGateway.FIRST_PAGE_CURSOR;
        }
        String trimmed = raw.trim();
        if (trimmed.chars().allMatch(Character::isDigit)) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException tooLarge) {
                return trimmed;
            }
        }
        return trimmed;
    }

    /**
     * 本地校验一律用错误信号，不用同步抛异常：调用方按 {@code api.xxx().flatMap(...)}
     * 组装链路时，同步抛出会绕过 onErrorResume，错误处理会漏。
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
