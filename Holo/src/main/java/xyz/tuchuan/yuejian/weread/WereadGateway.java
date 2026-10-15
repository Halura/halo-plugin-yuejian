package xyz.tuchuan.yuejian.weread;

import java.time.Duration;

/**
 * 微信读书网关的固定契约与限额（DEVELOPMENT_PLAN.md §7.1、§4.4）。
 *
 * <p>这里的值只来自两处：计划的明文规定，以及与计划配套的 Skill 快照
 * （{@code references/weread/}，版本 1.0.5）。<strong>任何没有资料依据的值都不放进来</strong>：
 * 上游未验证的限额、错误码、分页上限一律记为 UNKNOWN，见 {@code docs/weread-contract.md}。
 */
public final class WereadGateway {

    private WereadGateway() {
    }

    /**
     * 唯一允许的出站目标。
     *
     * <p>业务参数平铺在请求体顶层；不得包进 {@code params}/{@code body}/{@code data}，
     * 否则参数不会被转发（技能文档里的常见故障）。
     */
    public static final String GATEWAY_URL = "https://i.weread.qq.com/api/agent/gateway";

    /** 技能协议版本，代码固定值；绝不配置成"最新版"。 */
    public static final String SKILL_VERSION = "1.0.5";

    /** 认证头名。值形如 {@code Bearer <API Key>}，Key 只从 Halo Secret 读。 */
    public static final String HEADER_AUTHORIZATION = "Authorization";

    public static final String BEARER_PREFIX = "Bearer ";

    /** 请求体里的接口名字段。 */
    public static final String FIELD_API_NAME = "api_name";

    /** 请求体里的协议版本字段。 */
    public static final String FIELD_SKILL_VERSION = "skill_version";

    /** 上游响应里的业务错误码字段（数值含义未验证，不建猜测性映射表）。 */
    public static final String FIELD_ERRCODE = "errcode";

    /** 上游响应里要求升级技能协议的字段。 */
    public static final String FIELD_UPGRADE_INFO = "upgrade_info";

    // ---- 十一个必需接口（MVP 不调用 /review/list、热门划线、评论接口）----

    public static final String API_SHELF_SYNC = "/shelf/sync";
    public static final String API_BOOK_INFO = "/book/info";
    public static final String API_CHAPTER_INFO = "/book/chapterinfo";
    public static final String API_BOOK_PROGRESS = "/book/getprogress";
    public static final String API_NOTEBOOKS = "/user/notebooks";
    public static final String API_BOOKMARK_LIST = "/book/bookmarklist";
    public static final String API_REVIEWS_MINE = "/review/list/mine";
    public static final String API_READ_DATA = "/readdata/detail";
    public static final String API_STORE_SEARCH = "/store/search";
    public static final String API_BOOK_RECOMMEND = "/book/recommend";
    public static final String API_BOOK_SIMILAR = "/book/similar";

    // ---- 超时、重试与响应体上限（§4.4）----

    /** 连接超时 5 秒。 */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    /** 单次响应超时 15 秒。 */
    public static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(15);

    /** 单次操作（含重试）总预算 40 秒；预算不足立即结束，不排队等待。 */
    public static final Duration OPERATION_BUDGET = Duration.ofSeconds(40);

    /** 响应体上限 8 MiB；超出不假装成功。 */
    public static final long MAX_RESPONSE_BYTES = 8L * 1024 * 1024;

    /** 网络错误与 5xx 最多重试次数（不含第一次）。 */
    public static final int MAX_RETRIES = 2;

    /** 第一次重试前等待 1 秒。 */
    public static final Duration RETRY_BACKOFF_FIRST = Duration.ofSeconds(1);

    /** 第二次重试前等待 3 秒。 */
    public static final Duration RETRY_BACKOFF_SECOND = Duration.ofSeconds(3);

    /** 重试退避的随机抖动比例（±20%），避免多实例同时重打上游。 */
    public static final double RETRY_JITTER_RATIO = 0.2;

    /** 429 未给出有效 Retry-After 时的默认冷却时间。 */
    public static final Duration DEFAULT_RATE_LIMIT_COOLDOWN = Duration.ofSeconds(60);

    // ---- 分页默认值（只用于"没特别指定时"的调用）----

    /** 笔记概览每页条数。 */
    public static final int NOTEBOOKS_PAGE_SIZE = 50;

    /** 我的想法每页条数。 */
    public static final int REVIEWS_PAGE_SIZE = 50;

    /** 推荐每页条数。 */
    public static final int RECOMMEND_PAGE_SIZE = 12;

    /** 相似推荐每页条数（必须显式传，不能用上游默认）。 */
    public static final int SIMILAR_PAGE_SIZE = 12;

    /** 搜索默认 scope=10（电子书）。 */
    public static final int SEARCH_SCOPE_EBOOK = 10;

    /**
     * 搜索回包里电子书分组实际出现的 scope 值。
     *
     * <p>上游回包的 {@code scope} 不保证等于请求的 scope=10，电子书常见为 17；
     * 因此解析时<strong>不按 scope 过滤</strong>，这个常量只用于夹具与断言说明。
     */
    public static final int SEARCH_RESULT_SCOPE_EBOOK = 17;

    /** 搜索/推荐/相似推荐的首页游标。 */
    public static final int FIRST_PAGE_CURSOR = 0;

    /** 阅读统计的四种模式（默认 monthly）。 */
    public static final String READ_MODE_WEEKLY = "weekly";
    public static final String READ_MODE_MONTHLY = "monthly";
    public static final String READ_MODE_ANNUALLY = "annually";
    public static final String READ_MODE_OVERALL = "overall";
    public static final String READ_MODE_DEFAULT = READ_MODE_MONTHLY;
}
