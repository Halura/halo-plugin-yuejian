package xyz.tuchuan.yuejian.sync;

import java.util.List;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;

/**
 * 一次批次的执行结果（§4.3 第 9 步的状态机）。
 *
 * <p>全部组件成功 → SUCCEEDED；有成功也有失败/跳过 → PARTIAL；一个都没成功 → FAILED。
 * 中断由 {@code YuejianInitializer} 在下次启动时把 RUNNING 批次标 INTERRUPTED。
 */
public record RunResult(String state, List<ComponentOutcome> components, String message) {

    public static RunResult of(List<ComponentOutcome> components, String message) {
        return new RunResult(overallState(components), List.copyOf(components), message);
    }

    /** 总体状态：只在所有组件都成功时才算成功，绝不把部分成功说成全量成功。 */
    public static String overallState(List<ComponentOutcome> components) {
        if (components.isEmpty()) {
            return YuejianSyncRun.STATE_FAILED;
        }
        long succeeded = components.stream().filter(ComponentOutcome::succeededState).count();
        if (succeeded == components.size()) {
            return YuejianSyncRun.STATE_SUCCEEDED;
        }
        return succeeded > 0 ? YuejianSyncRun.STATE_PARTIAL : YuejianSyncRun.STATE_FAILED;
    }

    public List<YuejianSyncRun.Component> toComponents() {
        return components.stream().map(ComponentOutcome::toComponent).toList();
    }

    /** 第一条失败/跳过的说明，用作批次 message。 */
    public String firstProblem() {
        if (message != null && !message.isBlank()) {
            return message;
        }
        return components.stream()
            .filter(component -> !component.succeededState())
            .map(component -> component.name() + "：" + component.message())
            .findFirst()
            .orElse(null);
    }
}
