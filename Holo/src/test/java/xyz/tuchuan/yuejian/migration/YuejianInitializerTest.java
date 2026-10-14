package xyz.tuchuan.yuejian.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.ModelSchemes;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.repository.SyncRunRepository;

/**
 * T10-①接线：初始化顺序必须是「注册模型 → 标记中断的同步记录 → 跑迁移状态机」，
 * 且迁移失败要向上抛（调用方不得当作初始化成功）。
 */
class YuejianInitializerTest {

    private final ModelSchemes schemes = mock(ModelSchemes.class);
    private final StateRepository states = mock(StateRepository.class);
    private final SyncRunRepository runs = mock(SyncRunRepository.class);
    private final YuejianMigrator migrator = mock(YuejianMigrator.class);

    private final YuejianInitializer initializer =
        new YuejianInitializer(schemes, states, runs, migrator);

    @Test
    @DisplayName("initialize 依次注册模型、标记中断记录、再交给迁移状态机")
    void initializeRegistersThenMigrates() {
        YuejianState state = new YuejianState();
        state.setSpec(new YuejianState.YuejianStateSpec());
        when(states.ensureExists()).thenReturn(Mono.just(state));
        when(runs.markUnfinishedInterrupted()).thenReturn(Mono.just(2));
        when(migrator.migrate()).thenReturn(Mono.just(state));

        YuejianState result = initializer.initialize().block();

        InOrder order = inOrder(schemes, states, runs, migrator);
        order.verify(schemes).registerAll();
        order.verify(states).ensureExists();
        order.verify(runs).markUnfinishedInterrupted();
        order.verify(migrator).migrate();
        assertThat(result).isSameAs(state);
    }

    @Test
    @DisplayName("迁移失败必须向上抛，不能吞掉当作初始化成功")
    void migrationFailurePropagates() {
        YuejianState state = new YuejianState();
        state.setSpec(new YuejianState.YuejianStateSpec());
        IllegalStateException boom = new IllegalStateException("迁移失败");
        when(states.ensureExists()).thenReturn(Mono.just(state));
        when(runs.markUnfinishedInterrupted()).thenReturn(Mono.just(0));
        when(migrator.migrate()).thenReturn(Mono.error(boom));

        assertThatThrownBy(() -> initializer.initialize().block()).isSameAs(boom);
    }
}
