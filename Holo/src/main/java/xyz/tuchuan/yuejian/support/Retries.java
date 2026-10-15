package xyz.tuchuan.yuejian.support;

import java.time.Duration;
import java.util.ConcurrentModificationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

/**
 * 并发冲突重试。
 *
 * <p>DEVELOPMENT_PLAN.md §4.3：<em>元数据</em>更新冲突最多重新读取重试 3 次；
 * 笔记与发布正文的版本冲突必须交给用户，不自动重试覆盖——所以本工具只允许
 * 用在元数据仓库上，禁止用在 {@code NoteRepository}/{@code PublicationRepository}。
 *
 * <p>Halo 的 {@code update()} 会自己取最新对象落库，只有数据库层的乐观锁
 * （JPA {@code @Version}）才会抛出下面这些异常，因此它们是"重试一次重新读取"的信号。
 */
public final class Retries {

    /** 元数据更新的默认尝试次数（含第一次）。 */
    public static final int DEFAULT_CONFLICT_ATTEMPTS = 3;

    /** 重试前的最小退避，避免冲突时立刻重打数据库。 */
    private static final Duration MIN_BACKOFF = Duration.ofMillis(50);

    private Retries() {
    }

    public static <T> Mono<T> onConflict(Mono<T> source) {
        return onConflict(source, DEFAULT_CONFLICT_ATTEMPTS);
    }

    /** 最多尝试 attempts 次；仅在并发冲突异常上重试，且带指数退避。 */
    public static <T> Mono<T> onConflict(Mono<T> source, int attempts) {
        if (attempts <= 1) {
            return source;
        }
        // 重试耗尽时不要抛 Reactor 的 RetryExhaustedException 包装：那是实现细节，
        // 调用方要看到真正的冲突异常，否则错误码会被误判成 500。
        return source.retryWhen(Retry.backoff(attempts - 1L, MIN_BACKOFF)
            .filter(Retries::isConflict)
            .onRetryExhaustedThrow((spec, signal) -> signal.failure()));
    }

    /** 是否是并发冲突类异常（可安全重试）。 */
    public static boolean isConflict(Throwable throwable) {
        return throwable instanceof OptimisticLockingFailureException
            || throwable instanceof DuplicateKeyException
            || throwable instanceof ConcurrentModificationException;
    }
}
