package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T10-⑤/DEC-006：插件停用只清理运行期状态。
 *
 * <p>这个类<strong>结构上就拿不到任何业务仓库</strong>——它只有调度器、同步运行期与缓存三个协作者，
 * 所以"停用不删数据"不是靠自觉，而是没有可用的删除途径。下面的断言把"只动这三样"钉死。
 */
class SyncRuntimeTest {

    private ScheduledSyncRunner scheduler;
    private SyncRunService syncRuns;
    private ChapterCache chapterCache;
    private SyncRuntime runtime;

    @BeforeEach
    void setUp() {
        scheduler = mock(ScheduledSyncRunner.class);
        syncRuns = mock(SyncRunService.class);
        chapterCache = mock(ChapterCache.class);
        runtime = new SyncRuntime(scheduler, syncRuns, chapterCache);
    }

    @Test
    @DisplayName("start 只启动调度循环")
    void startOnlyStartsScheduler() {
        runtime.start();

        verify(scheduler).start();
        verifyNoMoreInteractions(scheduler);
    }

    @Test
    @DisplayName("stop 只停调度、取消在途作业、清缓存——不做任何别的事")
    void stopOnlyCleansRuntimeState() {
        runtime.stop();

        verify(scheduler).stop();
        verify(syncRuns).cancelInFlight();
        verify(chapterCache).clear();
        verifyNoMoreInteractions(scheduler, syncRuns, chapterCache);
    }

    @Test
    @DisplayName("start/stop 可反复调用（停用→启用循环）")
    void startStopAreRepeatable() {
        runtime.start();
        runtime.stop();
        runtime.start();

        assertThat(true).isTrue();
        verify(scheduler, org.mockito.Mockito.times(2)).start();
        verify(scheduler, org.mockito.Mockito.times(1)).stop();
    }
}
