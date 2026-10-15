package xyz.tuchuan.yuejian.sync;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import reactor.core.publisher.Mono;

/**
 * 在途请求合并（DEVELOPMENT_PLAN.md §4.4 最后一行）。
 *
 * <p>同一个键上同时到达的多次订阅只触发一次出站请求，其余订阅者复用同一次结果；
 * 请求终止（成功/失败/取消）后立即从 Map 移除，不会无限占用。
 */
public final class RequestCoalescer {

    private final ConcurrentMap<String, Mono<?>> inFlight = new ConcurrentHashMap<>();

    /** 合并同一键上的在途请求。 */
    @SuppressWarnings("unchecked")
    public <T> Mono<T> coalesce(String key, Supplier<Mono<T>> loader) {
        Mono<?> existing = inFlight.get(key);
        if (existing != null) {
            return (Mono<T>) existing;
        }
        // doFinally 放在 cache() 之前：只在上游真正终止时执行一次，而不是每个订阅者各执行一次
        Mono<T> created = Mono.defer(loader)
            .doFinally(signal -> inFlight.remove(key))
            .cache();
        Mono<?> raced = inFlight.putIfAbsent(key, created);
        if (raced != null) {
            return (Mono<T>) raced;
        }
        return created;
    }

    /** 当前在途的键数量（诊断用）。 */
    public int inFlightCount() {
        return inFlight.size();
    }
}
