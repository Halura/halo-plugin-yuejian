package xyz.tuchuan.yuejian.support;

import java.util.List;

/**
 * 对外响应结构（DEVELOPMENT_PLAN.md §5.1）。
 *
 * <p>成功：{@code {"data": ..., "meta": {"requestId","fetchedAt","stale"}}}；
 * 失败：{@code {"error": {"code","message","retryable","requestId"}}}；
 * 列表：{@code data = {items, page, size, total}}。
 *
 * <p>时间一律用 ISO-8601 UTC 字符串，避免不同 Jackson 版本对 Instant 的默认序列化差异。
 */
public final class ApiEnvelope {

    private ApiEnvelope() {
    }

    /** 成功响应体。 */
    public record Ok<T>(T data, Meta meta) {
    }

    /** 列表响应体。 */
    public record OkList<T>(ListData<T> data, Meta meta) {
    }

    /** 分页数据。 */
    public record ListData<T>(List<T> items, int page, int size, long total) {
    }

    /** 响应元信息。 */
    public record Meta(String requestId, String fetchedAt, boolean stale) {
    }

    /** 失败响应体。 */
    public record Failure(ErrorBody error) {
    }

    /** 错误体，不含任何服务端内部细节。 */
    public record ErrorBody(String code, String message, boolean retryable, String requestId) {
    }
}
