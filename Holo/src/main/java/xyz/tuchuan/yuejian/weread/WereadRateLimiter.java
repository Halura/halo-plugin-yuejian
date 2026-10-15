package xyz.tuchuan.yuejian.weread;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * 全局限速器（DEVELOPMENT_PLAN.md §4.4）。
 *
 * <p>429 的处理方式不是在当前请求里长等，而是记录一个<b>全局</b>冷却截止时间：
 * 在截止时间之前，所有新的出站请求都要等（而不是各自打上游），组件返回这段时间
 * 供界面显示 {@code retryAfterSeconds}。上游没给有效 Retry-After 时用默认 60 秒。
 *
 * <p>冷却只延长不缩短：并发到达的多个 429 不会把对方的冷却期改短。
 */
@Component
public class WereadRateLimiter {

    private final Clock clock;

    private final Scheduler scheduler;

    private final AtomicReference<Instant> pausedUntil = new AtomicReference<>(Instant.EPOCH);

    public WereadRateLimiter() {
        this(Clock.systemUTC(), Schedulers.parallel());
    }

    WereadRateLimiter(Clock clock, Scheduler scheduler) {
        this.clock = clock;
        this.scheduler = scheduler;
    }

    /** 记录一次限速；retryAfter 为空或非正数时用默认冷却时间。 */
    public void pauseFor(Duration retryAfter) {
        Duration effective = retryAfter != null && !retryAfter.isNegative() && !retryAfter.isZero()
            ? retryAfter : WereadGateway.DEFAULT_RATE_LIMIT_COOLDOWN;
        Instant target = clock.instant().plus(effective);
        pausedUntil.updateAndGet(current -> current.isAfter(target) ? current : target);
    }

    /** 距离冷却结束还有多久；已过则为 {@link Duration#ZERO}。 */
    public Duration remaining() {
        Duration left = Duration.between(clock.instant(), pausedUntil.get());
        return left.isNegative() ? Duration.ZERO : left;
    }

    public Instant pausedUntil() {
        return pausedUntil.get();
    }

    /** 冷却时等待，否则立即放行。 */
    public Mono<Void> acquire() {
        return Mono.defer(() -> {
            Duration left = remaining();
            if (left.isZero()) {
                return Mono.empty();
            }
            return Mono.delay(left, scheduler).then();
        });
    }

    /** 仅用于"真实成功后恢复"与测试：清空冷却。 */
    public void reset() {
        pausedUntil.set(Instant.EPOCH);
    }
}
