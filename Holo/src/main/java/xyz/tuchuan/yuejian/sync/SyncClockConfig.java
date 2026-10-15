package xyz.tuchuan.yuejian.sync;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 提供 {@link Clock} Bean（T04 修复）。
 *
 * <p>sync 包的 {@link LibrarySyncService}/{@link SyncRunService}/{@link ScheduledSyncRunner}
 * 均构造注入 Clock 用于可测试的时间推进；此前全工程没有任何 Bean 定义，插件真实启动会因缺 Bean 失败。
 * 与 weread 包「默认 {@code Clock.systemUTC()}」的语义一致：UTC 是防时区歧义的内部口径，
 * 展示层（LibrariesService.zone()）再按主人配置转本地时区。
 */
@Configuration
public class SyncClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
