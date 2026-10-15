package xyz.tuchuan.yuejian.support;

/**
 * 统一错误码表（DEVELOPMENT_PLAN.md §5.5）。
 *
 * <p>{@code INTERNAL_ERROR} 是计划表格之外新增的兜底码：计划的错误表覆盖业务错误，
 * 但未预期异常也必须走统一错误体，否则会漏出 Halo 默认响应或堆栈。
 */
public enum ApiErrorCode {

    VALIDATION_FAILED(400, false),
    PAGE_TOKEN_INVALID(400, false),
    LOGIN_REQUIRED(401, false),
    OWNER_REQUIRED(403, false),
    CSRF_REJECTED(403, false),
    NOT_FOUND(404, false),
    VERSION_CONFLICT(409, true),
    SYNC_BUSY(409, true),
    SOURCE_CHANGED(409, true),
    PUBLICATION_BLOCKED(409, false),
    CONTENT_TOO_LARGE(413, false),
    CAPABILITY_UNAVAILABLE(422, false),
    DATA_LIMIT_EXCEEDED(422, false),
    VERSION_REQUIRED(428, false),
    RATE_LIMITED(429, true),
    INTERNAL_ERROR(500, false),
    // 502 的两个码名来自 DEVELOPMENT_PLAN.md §5.5：坏响应（结构/JSON 不可用，重试无用）
    // 与上游失败（网络/5xx，可稍后重试）。T03 的 weread 错误映射表直接用这两个码，
    // 不再使用 T02 初稿里自造的 UPSTREAM_ERROR。
    UPSTREAM_BAD_RESPONSE(502, false),
    UPSTREAM_FAILED(502, true),
    NOT_CONFIGURED(503, false),
    UPSTREAM_AUTH_REQUIRED(503, false),
    SKILL_UPGRADE_REQUIRED(503, false),
    MIGRATION_REQUIRED(503, false),
    SAFE_MODE(503, false),
    UPSTREAM_TIMEOUT(504, true);

    private final int status;
    private final boolean retryable;

    ApiErrorCode(int status, boolean retryable) {
        this.status = status;
        this.retryable = retryable;
    }

    /** HTTP 状态码。 */
    public int status() {
        return status;
    }

    /** 调用方是否可以在稍后原样重试。 */
    public boolean retryable() {
        return retryable;
    }
}
