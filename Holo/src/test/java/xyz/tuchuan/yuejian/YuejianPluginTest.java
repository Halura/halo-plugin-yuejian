package xyz.tuchuan.yuejian;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.migration.YuejianInitializer;
import xyz.tuchuan.yuejian.model.ModelSchemes;
import xyz.tuchuan.yuejian.model.YuejianState;

/**
 * 生命周期接线：start() 必须先同步注册模型、再跑初始化，且初始化失败不能把插件启动拖垮。
 *
 * <p>这两个行为在真实实例里表现为"端点起来了但模型没注册"或"插件一直卡在 STARTING"，
 * 所以用 Mockito 把顺序与失败隔离都钉住。
 */
class YuejianPluginTest {

    @Test
    void startRegistersSchemesThenInitializes() {
        PluginContext context = mock(PluginContext.class);
        ModelSchemes modelSchemes = mock(ModelSchemes.class);
        YuejianInitializer initializer = mock(YuejianInitializer.class);
        when(initializer.initialize()).thenReturn(Mono.just(new YuejianState()));

        YuejianPlugin plugin = new YuejianPlugin(context, modelSchemes, initializer);
        plugin.start();

        InOrder order = inOrder(modelSchemes, initializer);
        order.verify(modelSchemes).registerAll();
        order.verify(initializer).initialize();
    }

    @Test
    void stopUnregistersSchemes() {
        PluginContext context = mock(PluginContext.class);
        ModelSchemes modelSchemes = mock(ModelSchemes.class);
        YuejianInitializer initializer = mock(YuejianInitializer.class);
        when(initializer.initialize()).thenReturn(Mono.just(new YuejianState()));

        YuejianPlugin plugin = new YuejianPlugin(context, modelSchemes, initializer);
        plugin.start();
        plugin.stop();

        // 停用只注销：业务数据留在 Halo 里，重新启用还要再读回来
        verify(initializer).unregister();
    }

    @Test
    void initializationFailureDoesNotBreakPluginStart() {
        PluginContext context = mock(PluginContext.class);
        ModelSchemes modelSchemes = mock(ModelSchemes.class);
        YuejianInitializer initializer = mock(YuejianInitializer.class);
        when(initializer.initialize())
            .thenReturn(Mono.error(new IllegalStateException("database unavailable")));

        YuejianPlugin plugin = new YuejianPlugin(context, modelSchemes, initializer);

        assertDoesNotThrow(plugin::start);
        verify(modelSchemes).registerAll();
    }
}
