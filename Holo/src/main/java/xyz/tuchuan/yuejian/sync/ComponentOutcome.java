package xyz.tuchuan.yuejian.sync;

import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.weread.WereadException;

/** 一个同步组件的执行结果（写进 {@code YuejianSyncRun.spec.components[]}）。 */
public record ComponentOutcome(String name, String state, Integer itemCount, String message) {

    public static ComponentOutcome succeeded(String name, int itemCount, String message) {
        return new ComponentOutcome(name, SyncComponent.COMPONENT_SUCCEEDED, itemCount, message);
    }

    public static ComponentOutcome failed(String name, int itemCount, String message) {
        return new ComponentOutcome(name, SyncComponent.COMPONENT_FAILED, itemCount, message);
    }

    /** 上游异常转成组件失败；消息经 {@link WereadException#sanitize} 清洗。 */
    public static ComponentOutcome failed(String name, Throwable throwable) {
        return failed(name, 0, describe(throwable));
    }

    public static ComponentOutcome skipped(String name, String message) {
        return new ComponentOutcome(name, SyncComponent.COMPONENT_SKIPPED, 0, message);
    }

    /** 脱敏描述：只保留可诊断信息，不含 Key、认证头或上游正文。 */
    public static String describe(Throwable throwable) {
        if (throwable instanceof WereadException weread) {
            String detail = weread.getMessage();
            return WereadException.sanitize(weread.kind().name()
                + (detail == null || detail.isBlank() ? "" : "：" + detail), "上游调用失败");
        }
        return WereadException.sanitize(throwable.getClass().getSimpleName()
            + (throwable.getMessage() == null ? "" : "：" + throwable.getMessage()), "内部错误");
    }

    public boolean succeededState() {
        return SyncComponent.COMPONENT_SUCCEEDED.equals(state);
    }

    public YuejianSyncRun.Component toComponent() {
        YuejianSyncRun.Component component = new YuejianSyncRun.Component();
        component.setName(name);
        component.setState(state);
        component.setItemCount(itemCount);
        component.setMessage(message);
        return component;
    }
}
