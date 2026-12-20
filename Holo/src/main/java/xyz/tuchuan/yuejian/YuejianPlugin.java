package xyz.tuchuan.yuejian;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.gc.StartupTombstoneSweeper;
import xyz.tuchuan.yuejian.migration.YuejianInitializer;
import xyz.tuchuan.yuejian.model.ModelSchemes;
import xyz.tuchuan.yuejian.sync.SyncRuntime;

/**
 * 阅间插件入口。
 *
 * <p>DEVELOPMENT_PLAN.md §4.5：启动时<strong>同步注册</strong>自定义模型 Scheme
 * （保证 {@code start()} 返回后扩展 API 立即可用），随后在弹性线程上执行幂等初始化。
 *
 * <h2>停止语义（DEC-006：注销 ≠ 删除）</h2>
 * {@link #stop()} 只做"清理运行期 + 注销注册"两件事，顺序有意为之：
 * <ol>
 *   <li>{@link SyncRuntime#stop()}：停定时循环 → 取消在途同步作业并释放互斥 → 清内存缓存；</li>
 *   <li>{@link YuejianInitializer#unregister()}：注销八个 Scheme 与其索引声明。</li>
 * </ol>
 * 先停运行期再注销 Scheme，是为了不让在途作业撞上已注销的 Scheme。
 *
 * <p><strong>本方法不包含任何删除或更新业务记录的调用</strong>——八类动态模型的数据
 * （Entry / PrivateNote / Annotation / ReadingStats / Publication / SyncRun / State / Media）全部留在 Halo 里，
 * 重新启用后原样读回。停用期间也不会改写 SyncRun 终态：遗留的 QUEUED/RUNNING 记录由下次启动的
 * {@code markUnfinishedInterrupted()} 收敛。
 *
 * <p>为什么必须显式调用而不是依赖 Bean 的 {@code destroy()}：插件"停用"不保证销毁插件上下文，
 * 只靠 {@code DisposableBean} 会留下还在跑的定时循环与被占用的互斥锁（表现为：停用后仍在出站、
 * 重新启用后所有同步都 409）。
 */
@Component
public class YuejianPlugin extends BasePlugin {

    private static final Logger log = LoggerFactory.getLogger(YuejianPlugin.class);

    private final ModelSchemes modelSchemes;
    private final YuejianInitializer initializer;
    private final SyncRuntime syncRuntime;
    private final StartupTombstoneSweeper tombstoneSweeper;

    public YuejianPlugin(PluginContext pluginContext, ModelSchemes modelSchemes,
        YuejianInitializer initializer, SyncRuntime syncRuntime,
        StartupTombstoneSweeper tombstoneSweeper) {
        super(pluginContext);
        this.modelSchemes = modelSchemes;
        this.initializer = initializer;
        this.syncRuntime = syncRuntime;
        this.tombstoneSweeper = tombstoneSweeper;
    }

    @Override
    public void start() {
        modelSchemes.registerAll();
        syncRuntime.start();
        initializer.initialize()
            .subscribeOn(Schedulers.boundedElastic())
            .subscribe(
                state -> {
                    // 初始化成功；日志由 YuejianInitializer 输出
                },
                throwable -> log.error("阅间插件初始化失败，插件仍可启动但数据未就绪", throwable));
        // T4.5：启动后延迟异步清扫本插件残留墓碑（T2 证明 Halo 的重启补扫会因索引未就绪而漏掉）。
        // 不阻塞启动、异常只记日志；判定与实现细节见 StartupTombstoneSweeper。
        tombstoneSweeper.scheduleAfterStartup();
    }

    @Override
    public void stop() {
        syncRuntime.stop();
        initializer.unregister();
    }
}
