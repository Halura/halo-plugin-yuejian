package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.StateRepository;

/**
 * F04-4 定时同步调度器单测：直接调用 {@link ScheduledSyncRunner#tick()}，不等待真实间隔。
 * 覆盖 DEVELOPMENT_PLAN.md §4.5 门禁：开关、首次成功前置、间隔、失败冷却。
 */
class ScheduledSyncRunnerTest {

    private SafeMode safeMode;
    private YuejianConfigService config;
    private StateRepository states;
    private SyncRunService syncRuns;
    private AtomicReference<Instant> now;
    private ScheduledSyncRunner runner;

    @BeforeEach
    void setUp() {
        config = mock(YuejianConfigService.class);
        states = mock(StateRepository.class);
        syncRuns = mock(SyncRunService.class);
        now = new AtomicReference<>(Instant.parse("2026-10-09T06:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        // 包私有测试构造器：不启动长循环（不调 afterPropertiesSet），单测只打 tick()。
        safeMode = mock(SafeMode.class);
        runner = new ScheduledSyncRunner(safeMode, config, states, syncRuns, clock);
    }

    private void settings(boolean enabled, int intervalHours) {
        PublicSettings settings = new PublicSettings();
        settings.setSyncEnabled(enabled);
        settings.setSyncIntervalHours(intervalHours);
        when(config.load()).thenReturn(Mono.just(settings));
    }

    private void stateWithLastSuccess(Instant last) {
        YuejianState state = new YuejianState();
        YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
        spec.setLastSuccessfulShelfAt(last);
        state.setSpec(spec);
        when(states.fetch()).thenReturn(Mono.just(state));
    }

    @Test
    @DisplayName("安全模式：tick 直接不开工，不提交任何同步作业")
    void safeModeSkipsTickEntirely() {
        // 同一份门禁条件下正常模式会开工，唯一区别是安全模式打开
        settings(true, 24);
        stateWithLastSuccess(now.get().minus(Duration.ofHours(100)));
        when(safeMode.enabled()).thenReturn(true);

        assertThat(runner.tick().block()).isFalse();
        verify(syncRuns, never()).start(any());
        assertThat(runner.coolingDown()).isFalse();
    }

    @Test
    @DisplayName("调度循环可停可再启（停用→启用循环），重复 stop 不抛错")
    void loopCanBeRestartedAndStopIsIdempotent() {
        runner.start();
        runner.stop();
        runner.stop();
        runner.start();
        runner.stop();
    }

    @Test
    void disabledSwitchDoesNotStart() {
        settings(false, 24);
        stateWithLastSuccess(now.get().minus(Duration.ofHours(100)));
        assertThat(runner.tick().block()).isFalse();
        verify(syncRuns, never()).start(any());
        assertThat(runner.coolingDown()).isFalse();
    }

    @Test
    void noSuccessfulShelfYetDoesNotStart() {
        settings(true, 24);
        stateWithLastSuccess(null);
        assertThat(runner.tick().block()).isFalse();
        verify(syncRuns, never()).start(any());
    }

    @Test
    void withinIntervalDoesNotStart() {
        settings(true, 24);
        // 距上次成功仅 2 小时 < 24 小时间隔。
        stateWithLastSuccess(now.get().minus(Duration.ofHours(2)));
        assertThat(runner.tick().block()).isFalse();
        verify(syncRuns, never()).start(any());
    }

    @Test
    void dueStartsScheduledLibraryRun() {
        settings(true, 24);
        stateWithLastSuccess(now.get().minus(Duration.ofHours(24)));
        when(syncRuns.start(any())).thenReturn(
            Mono.just(new SyncRunService.Handle("run-sched-1", true)));
        assertThat(runner.tick().block()).isTrue();
        ArgumentCaptor<SyncRunService.Request> captor =
            ArgumentCaptor.forClass(SyncRunService.Request.class);
        verify(syncRuns).start(captor.capture());
        assertThat(captor.getValue().kind()).isEqualTo("LIBRARY");
        assertThat(captor.getValue().trigger()).isEqualTo(YuejianSyncRun.TRIGGER_SCHEDULED);
    }

    @Test
    void startFailureEntersCooldownThenRecovers() {
        settings(true, 24);
        stateWithLastSuccess(now.get().minus(Duration.ofHours(24)));
        when(syncRuns.start(any())).thenReturn(Mono.error(new IllegalStateException("busy")));
        assertThat(runner.tick().block()).isFalse();
        assertThat(runner.coolingDown()).isTrue();

        // 冷却期内即使到点也不再尝试。
        when(syncRuns.start(any())).thenReturn(
            Mono.just(new SyncRunService.Handle("run-sched-2", true)));
        assertThat(runner.tick().block()).isFalse();

        // 冷却过期（30 分钟后）恢复尝试并成功。
        now.set(now.get().plus(ScheduledSyncRunner.COOLDOWN).plusSeconds(1));
        assertThat(runner.tick().block()).isTrue();
    }
}
