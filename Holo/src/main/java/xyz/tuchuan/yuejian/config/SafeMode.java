package xyz.tuchuan.yuejian.config;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 安全模式开关（DEVELOPMENT_PLAN.md §10.3）。
 *
 * <p>安全模式<strong>只覆盖公开与出站两件事</strong>：
 * <ul>
 *   <li>一切出站（微信读书网关调用、同步作业）fail-closed，返回 503 {@code SAFE_MODE}；</li>
 *   <li>公开输出关闭：公开列表为空、公开详情 404。</li>
 * </ul>
 * 本地私人笔记的查询与保存、以及配置修复<strong>照常可用</strong>——安全模式是"断网并闭站"，
 * 不是"只读整个插件"。特别是 {@code PUT C/settings} 必须保留可用，否则主人无法先关掉
 * {@code syncEnabled}/{@code publicEnabled} 再移除本开关。
 *
 * <h2>如何开启</h2>
 * 用 JVM 参数 {@code -Dyuejian.safe-mode=true}（或等价的 Spring 配置项）。
 * 取的是 {@link Environment} 属性，因此系统属性与外部化配置两条路都生效；
 * 只在本进程内生效，<strong>不写入、也不读取持久化配置</strong>——所以它不会在重启后残留，
 * 也不会被误当成业务配置同步到别处。
 *
 * <h2>取值口径：认不出的值按"开启"处理</h2>
 * 只把明确的假值（{@code false/off/no/0}）当关闭，明确的真值（{@code true/on/yes/1}）当开启；
 * <strong>其它任何值一律当开启</strong>并记一条警告。理由：这是恢复演练用的安全闸，
 * 拼错一个字母时应该"冻住"而不是静默失效；也避免 Spring 的布尔转换因无法识别而抛异常，
 * 把每次出站与状态查询都炸成 500。
 *
 * <p>计划指定的用法是"隔离实例恢复演练"：恢复完先用本开关把实例冻在无出站、无公开的状态，
 * 核验完再移除参数（移除前先确认持久化的 {@code syncEnabled}/{@code publicEnabled} 已关闭）。
 * 正常生产部署不需要它。
 */
@Component
public class SafeMode {

    /** 开关属性名。 */
    public static final String PROPERTY = "yuejian.safe-mode";

    private static final Logger log = LoggerFactory.getLogger(SafeMode.class);

    private final Environment environment;

    public SafeMode(Environment environment) {
        this.environment = environment;
    }

    /** 是否处于安全模式；属性未设置时为 false（正常生产即如此）。 */
    public boolean enabled() {
        String raw = environment.getProperty(PROPERTY);
        if (raw == null || raw.isBlank()) {
            return false;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "false", "off", "no", "0" -> false;
            case "true", "on", "yes", "1" -> true;
            default -> {
                log.warn("属性 {} 的值无法识别（{}），按最保守方式处理：视作开启安全模式",
                    PROPERTY, raw);
                yield true;
            }
        };
    }
}
