package xyz.tuchuan.yuejian.config;

import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 插件时区的唯一解析入口（FOLLOWUP_PLAN T6）。
 *
 * <p>背景：修复前写入侧（{@code LibrarySyncService.zone()}）读插件设置，读取侧
 * （{@code StatsQueryService}、{@code MarkdownExport}）却硬编码 {@code Asia/Shanghai}。
 * 一旦主人把时区设成别的值，同一时刻在写入侧与读取侧会算出**不同的 periodKey**，
 * 表现为"同步成功了但主人接口查不到"。本类把解析收敛到一处。
 *
 * <p>规则（与修复前写入侧的行为保持一致）：
 * <ul>
 *   <li>设置为空 / 只有空白 → 回退 {@link YuejianConstants#DEFAULT_TIME_ZONE}；</li>
 *   <li>设置非法（{@code ZoneId.of} 抛异常）→ 回退默认时区，并打 WARN。
 *       <strong>同一个非法值只提示一次</strong>，避免每个请求刷日志；</li>
 *   <li>设置合法 → 用它；生效时区发生变化时打一条 INFO；</li>
 *   <li>读取配置本身失败 → 回退默认时区（与修复前的 try/catch 语义一致）。</li>
 * </ul>
 *
 * <p>注意：设置写入侧有 {@code PublicSettings.validated()} 的 400 校验，所以正常路径不会出现
 * 非法值；这里兜的是"历史配置直接改 ConfigMap"之类的旁路。
 */
@Component
public class YuejianZoneResolver {

    private static final Logger log = LoggerFactory.getLogger(YuejianZoneResolver.class);

    private final YuejianConfigService config;

    /** 上一次警告过的非法值（同一个值只 WARN 一次）。 */
    private final AtomicReference<String> warnedInvalidValue = new AtomicReference<>();

    /** 上一次生效的时区（变化时打 INFO）。 */
    private final AtomicReference<String> effectiveZone = new AtomicReference<>();

    /** 因非法值打过的 WARN 次数（测试用；正常路径不会增长）。 */
    private final java.util.concurrent.atomic.AtomicInteger invalidWarnCount =
        new java.util.concurrent.atomic.AtomicInteger();

    public YuejianZoneResolver(YuejianConfigService config) {
        this.config = config;
    }

    /** 解析当前生效时区；任何异常路径都回退默认时区，不会让调用方失败。 */
    public Mono<ZoneId> resolve() {
        return config.load()
            .map(settings -> toZone(settings == null ? null : settings.getTimeZone(),
                "插件设置"))
            .switchIfEmpty(Mono.fromSupplier(() -> noteEffective(YuejianConstants.DEFAULT_TIME_ZONE,
                "配置为空")))
            .onErrorResume(RuntimeException.class, error -> {
                log.warn("读取插件时区失败，回退默认时区 {}：{}", YuejianConstants.DEFAULT_TIME_ZONE,
                    error.toString());
                return Mono.just(noteEffective(YuejianConstants.DEFAULT_TIME_ZONE, "读取配置失败"));
            });
    }

    /** 上一次因非法值打 WARN 的字符串（没有则为 null）。 */
    String lastWarnedInvalidValue() {
        return warnedInvalidValue.get();
    }

    /** 因非法值打 WARN 的累计次数（同一个值只 +1 一次）。 */
    int warnCount() {
        return invalidWarnCount.get();
    }

    /** 默认时区（{@code Asia/Shanghai}），供不方便走响应式链的地方使用。 */
    public static ZoneId defaultZone() {
        return ZoneId.of(YuejianConstants.DEFAULT_TIME_ZONE);
    }

    private ZoneId toZone(String rawTimeZone, String source) {
        String value = rawTimeZone == null ? "" : rawTimeZone.trim();
        if (value.isEmpty()) {
            return noteEffective(YuejianConstants.DEFAULT_TIME_ZONE, source + "未配置");
        }
        try {
            ZoneId zone = ZoneId.of(value);
            return noteEffective(zone.getId(), source);
        } catch (RuntimeException error) {
            String previous = warnedInvalidValue.get();
            if (!value.equals(previous) && warnedInvalidValue.compareAndSet(previous, value)) {
                invalidWarnCount.incrementAndGet();
                log.warn("插件时区设置非法（{}），已回退默认时区 {}；同一个非法值只提示一次",
                    value, YuejianConstants.DEFAULT_TIME_ZONE);
            }
            return noteEffective(YuejianConstants.DEFAULT_TIME_ZONE, source + "非法");
        }
    }

    private ZoneId noteEffective(String zoneId, String source) {
        String previous = effectiveZone.getAndSet(zoneId);
        if (!zoneId.equals(previous)) {
            log.info("统计周期时区生效为 {}（{}；原值 {}）", zoneId, source,
                previous == null ? "首次解析" : previous);
        }
        return ZoneId.of(zoneId);
    }
}
