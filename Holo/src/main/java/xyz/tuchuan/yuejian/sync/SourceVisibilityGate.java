package xyz.tuchuan.yuejian.sync;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;

/**
 * 来源可见门禁（DEVELOPMENT_PLAN.md §4.3 第 3/5 步、§5.3 公开查询）。
 *
 * <p><strong>插件每次启动都先关闭</strong>：内存里的开关默认 false，只有在一次完整书架同步
 * 全部写入成功之后才打开。合并期间（隐私属性已改、基础字段还没写完）公开查询必须看不到
 * 任何依赖这些条目的内容，因此门禁是"合并前关闭、完整成功后打开"，不是按条目判断。
 *
 * <p>数据库错误、批次失败、部分写入都<strong>不会</strong>打开门禁；持久化字段
 * {@code YuejianState.spec.sourceVisibilityReady} 只是诊断镜像，真实判定以此内存开关为准。
 */
@Component
public class SourceVisibilityGate {

    private final AtomicBoolean open = new AtomicBoolean(false);

    /** 门禁是否已打开（false = 公开书籍/摘录一律不可见）。 */
    public boolean isOpen() {
        return open.get();
    }

    /** 合并开始前关闭（幂等）。 */
    public void close() {
        open.set(false);
    }

    /** 一次完整书架核查成功后打开（幂等）。 */
    public void open() {
        open.set(true);
    }
}
