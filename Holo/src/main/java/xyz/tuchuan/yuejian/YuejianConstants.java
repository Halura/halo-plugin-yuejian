package xyz.tuchuan.yuejian;

import java.time.Duration;

/**
 * 阅间插件的固定常量。
 *
 * <p>这里只放跨模块共享、且对外契约（API group、字段名、限额）相关的值；
 * 具体取值与理由记录在 {@code docs/data-model.md} 与 {@code docs/openapi.yaml}。
 */
public final class YuejianConstants {

    private YuejianConstants() {
    }

    /** 插件 metadata.name，也是角色模板名称前缀。 */
    public static final String PLUGIN_NAME = "plugin-yuejian";

    /** 业务模型所属的 group（原始 CRUD，永不聚合给 anonymous/authenticated）。 */
    public static final String API_GROUP = "yuejian.tuchuan.xyz";

    /** 业务模型版本。 */
    public static final String API_VERSION = "v1alpha1";

    /** 公开读取 API group（P）。 */
    public static final String PUBLIC_API_GROUP = "api." + API_GROUP;

    /** 主人 API group（O）。 */
    public static final String OWNER_API_GROUP = "uc.api." + API_GROUP;

    /** Console API group（C）。 */
    public static final String CONSOLE_API_GROUP = "console.api." + API_GROUP;

    /** 写请求必须携带的局部 CSRF 头。 */
    public static final String CSRF_HEADER = "X-Yuejian-CSRF";

    /** CSRF token 在 WebSession 中的属性名。 */
    public static final String CSRF_SESSION_ATTRIBUTE = "yuejian.csrf-token";

    /** Halo 超级管理员权限（run.halo.app.security.authorization.AuthorityUtils#SUPER_ROLE_NAME + ROLE_ 前缀）。 */
    public static final String SUPER_ADMIN_AUTHORITY = "ROLE_super-role";

    /** 插件 Setting 资源名，与 plugin.yaml 的 spec.settingName 一致。 */
    public static final String SETTING_NAME = "plugin-yuejian-settings";

    /** 插件配置 ConfigMap 名，与 plugin.yaml 的 spec.configMapName 一致。 */
    public static final String CONFIG_MAP_NAME = "plugin-yuejian-config";

    /** Setting 表单分组名。 */
    public static final String SETTING_GROUP_BASIC = "basic";

    /** Secret 名必须以此前缀开头，避免引用其他插件的 Secret。 */
    public static final String SECRET_NAME_PREFIX = "yuejian-";

    /** Secret 中约定的 API Key 字段名。 */
    public static final String SECRET_API_KEY_FIELD = "apiKey";

    /** YuejianState 单例名。 */
    public static final String STATE_NAME = "main";

    /** 数据 schema 版本，首次成功初始化后写入 YuejianState。 */
    /**
     * 库结构版本（F05-4b：1 → 2）。
     *
     * <p>v2 的实质变化是「笔记正文由 Markdown 改为 HTML」：状态步骤本身是空转，
     * 真正的数据迁移由 {@code migration/NoteHtmlMigration} 承担，并且**必须在把版本推进到 2 之前跑完**
     * （见 {@code YuejianMigrator} 的执行顺序）。这样「版本=2」就等价于「数据已迁移且核对通过」。
     */
    public static final int SCHEMA_VERSION = 2;

    /** 标题上限（字符）。 */
    public static final int TITLE_MAX = 512;

    /** 作者上限（字符）。 */
    public static final int AUTHOR_MAX = 512;

    /** 书籍简介上限（字节）。 */
    public static final int INTRO_MAX_BYTES = 32 * 1024;

    /** 私人笔记标题上限（字符）。 */
    public static final int NOTE_TITLE_MAX = 120;

    /** 私人笔记正文上限（字节）。 */
    public static final int NOTE_MARKDOWN_MAX_BYTES = 128 * 1024;

    /**
     * 私人笔记 HTML 正文上限（字节），F05 之后生效。
     *
     * <p>为什么不是 128 KiB：HTML 真身带标签与属性，同样内容通常放大 1.2–3 倍
     * （列表/表格/代码块最明显），沿用 Markdown 上限会把 F05 之前完全合法的笔记拒之门外。
     * 取 {@code 4 × NOTE_MARKDOWN_MAX_BYTES}：覆盖实测放大区间并留余量，同时仍把单条正文
     * 约束在 512 KiB —— 编辑器交互、响应体与数据库行大小都可接受。超限沿用
     * {@code 413 CONTENT_TOO_LARGE}（与 Markdown 上限同一错误码，用户要求 ③）。
     */
    public static final int NOTE_HTML_MAX_BYTES = 4 * NOTE_MARKDOWN_MAX_BYTES;

    /** 私人笔记本地上传图片的单张大小上限（5 MiB，按实际读取字节数限制，不信任 Content-Length）。 */
    public static final int NOTE_IMAGE_MAX_BYTES = 5 * 1024 * 1024;

    /** 本地上传图片每边最大像素数。 */
    public static final int NOTE_IMAGE_MAX_DIMENSION = 4096;

    /** 本地上传图片总像素上限（宽 × 高）。 */
    public static final long NOTE_IMAGE_MAX_PIXELS = 16_000_000L;

    /** 本地上传图片允许的真实格式（服务端按文件内容判定，不信任客户端声明）。 */
    public static final String NOTE_IMAGE_TYPE_PNG = "image/png";
    public static final String NOTE_IMAGE_TYPE_JPEG = "image/jpeg";

    /** 划线与想法正文上限（字节）。 */
    public static final int ANNOTATION_TEXT_MAX_BYTES = 64 * 1024;

    /** 每本书章节缓存条数上限。 */
    public static final int CHAPTER_CACHE_MAX_ITEMS_PER_BOOK = 10_000;

    /** 章节缓存总预算（字节）。 */
    public static final long CHAPTER_CACHE_MAX_BYTES_TOTAL = 16L * 1024 * 1024;

    /** 每种统计模式保留的最近份数。 */
    public static final int READING_STATS_KEEP_PER_MODE = 24;

    /** 同步记录保留条数。 */
    public static final int SYNC_RUN_KEEP = 30;

    /** 自动同步间隔允许范围（小时）。 */
    public static final int SYNC_INTERVAL_HOURS_MIN = 1;

    /** 自动同步间隔允许范围（小时）。 */
    public static final int SYNC_INTERVAL_HOURS_MAX = 168;

    /** 默认自动同步间隔（小时）。 */
    public static final int DEFAULT_SYNC_INTERVAL_HOURS = 6;

    /** 全量书架同步总预算（DEVELOPMENT_PLAN.md §4.3 第 9 步：60 分钟）。 */
    public static final Duration LIBRARY_SYNC_BUDGET = Duration.ofMinutes(60);

    /** 默认时区。 */
    public static final String DEFAULT_TIME_ZONE = "Asia/Shanghai";
}
