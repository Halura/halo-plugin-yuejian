package xyz.tuchuan.yuejian.support;

/**
 * 业务错误异常：只承载对外可说的信息。
 *
 * <p>错误消息不得包含认证头、完整上游响应体、Secret 值、私人正文或数据库路径；
 * 需要保留的排查信息写服务端日志，不进响应体。
 */
public class YuejianApiException extends RuntimeException {

    private final ApiErrorCode code;

    public YuejianApiException(ApiErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public YuejianApiException(ApiErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ApiErrorCode code() {
        return code;
    }

    public static YuejianApiException loginRequired() {
        return new YuejianApiException(ApiErrorCode.LOGIN_REQUIRED, "需要先登录");
    }

    public static YuejianApiException ownerRequired(String message) {
        return new YuejianApiException(ApiErrorCode.OWNER_REQUIRED, message);
    }

    public static YuejianApiException csrfRejected(String message) {
        return new YuejianApiException(ApiErrorCode.CSRF_REJECTED, message);
    }

    public static YuejianApiException validationFailed(String message) {
        return new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, message);
    }

    public static YuejianApiException notFound(String message) {
        return new YuejianApiException(ApiErrorCode.NOT_FOUND, message);
    }

    public static YuejianApiException versionConflict(String message) {
        return new YuejianApiException(ApiErrorCode.VERSION_CONFLICT, message);
    }

    public static YuejianApiException versionRequired(String message) {
        return new YuejianApiException(ApiErrorCode.VERSION_REQUIRED, message);
    }

    /** 已有同类同步作业在运行时触发新作业（§5.3：不同作业忙碌 409）。 */
    public static YuejianApiException syncBusy(String message) {
        return new YuejianApiException(ApiErrorCode.SYNC_BUSY, message);
    }

    /**
     * 安全模式（§10.3）：出站与公开被强制关闭时拒绝操作。
     *
     * <p>与 {@code ConfigOriginPolicy} 里"站点外部地址未知"那条是<strong>两个原因、同一个错误码</strong>：
     * 都表示"现在不该有出站或写入"，调用方只按 503 {@code SAFE_MODE} 处理即可。
     */
    public static YuejianApiException safeMode(String message) {
        return new YuejianApiException(ApiErrorCode.SAFE_MODE, message);
    }

    public static YuejianApiException internal(String message, Throwable cause) {
        return new YuejianApiException(ApiErrorCode.INTERNAL_ERROR, message, cause);
    }
}
