package xyz.tuchuan.yuejian;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.migration.YuejianInitializer;
import xyz.tuchuan.yuejian.model.ModelSchemes;

/**
 * 阅间插件入口。
 *
 * <p>DEVELOPMENT_PLAN.md §4.5：启动时<strong>同步注册</strong>自定义模型 Scheme
 * （保证 {@code start()} 返回后扩展 API 立即可用），随后在弹性线程上执行幂等初始化；
 * 停止时注销 Scheme（注销不等于删除数据）。
 */
@Component
public class YuejianPlugin extends BasePlugin {

    private static final Logger log = LoggerFactory.getLogger(YuejianPlugin.class);

    private final ModelSchemes modelSchemes;
    private final YuejianInitializer initializer;

    public YuejianPlugin(PluginContext pluginContext, ModelSchemes modelSchemes,
        YuejianInitializer initializer) {
        super(pluginContext);
        this.modelSchemes = modelSchemes;
        this.initializer = initializer;
    }

    @Override
    public void start() {
        modelSchemes.registerAll();
        initializer.initialize()
            .subscribeOn(Schedulers.boundedElastic())
            .subscribe(
                state -> {
                    // 初始化成功；日志由 YuejianInitializer 输出
                },
                throwable -> log.error("阅间插件初始化失败，插件仍可启动但数据未就绪", throwable));
    }

    @Override
    public void stop() {
        initializer.unregister();
    }
}
