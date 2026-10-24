package xyz.tuchuan.yuejian.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.StateRepository;

/**
 * F05-4b：**数据迁移与版本推进的顺序契约**。
 *
 * <p>要点：`schemaVersion=2` 必须等价于「笔记已迁移且核对干净」。所以：
 * <ul>
 *   <li>迁移报告不干净（未迁移 &gt; 0）→ 版本**不推进**、状态置 FAILED、下次重启可重试；</li>
 *   <li>迁移报告干净 → 版本推进到 2，且**数据迁移发生在 v2 状态步骤之前**；</li>
 *   <li>已迁移过的库（fromVersion=2）→ 不再跑数据迁移。</li>
 * </ul>
 */
@DisplayName("F05-4b 迁移器：数据迁移先于版本推进")
class MigratorDataMigrationTest {

    private StateRepository states;
    private Map<String, YuejianState> store;
    private List<String> writeLog;
    private final List<String> order = new ArrayList<>();

    @BeforeEach
    void setUp() {
        states = mock(StateRepository.class);
        store = new ConcurrentHashMap<>();
        writeLog = new ArrayList<>();
        when(states.ensureExists()).thenAnswer(invocation -> Mono.just(current()));
        when(states.mutate(any())).thenAnswer(invocation -> {
            Consumer<YuejianState.YuejianStateSpec> mutator = invocation.getArgument(0);
            YuejianState state = current();
            mutator.accept(state.getSpec());
            writeLog.add(state.getSpec().getSchemaVersion() + "/" + state.getSpec().getMigrationState());
            order.add("state-v" + state.getSpec().getSchemaVersion());
            return Mono.just(state);
        });
    }

    private YuejianState current() {
        return store.computeIfAbsent("main", name -> {
            YuejianState state = new YuejianState();
            Metadata metadata = new Metadata();
            metadata.setName(name);
            state.setMetadata(metadata);
            YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
            state.setSpec(spec);
            return state;
        });
    }

    /** 数据迁移替身：返回固定报告，并记录自己被调用的时机。 */
    private NoteHtmlMigration dataMigration(NoteHtmlMigration.Report report) {
        ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
        when(client.listAll(eq(YuejianPrivateNote.class), any(), any()))
            .thenAnswer(invocation -> Flux.fromIterable(notes));
        when(client.fetch(eq(YuejianPrivateNote.class), anyString())).thenReturn(Mono.empty());
        when(client.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        return new NoteHtmlMigration(client) {
            @Override
            public Mono<Report> migrate() {
                order.add("data-migration");
                return Mono.just(report);
            }
        };
    }

    private final List<YuejianPrivateNote> notes = new ArrayList<>();

    private static NoteHtmlMigration.Report report(int total, int migrated, int failed) {
        int unmigrated = total - migrated;
        return new NoteHtmlMigration.Report(total, migrated, 0, 0, 0, List.of(),
            failed, failed > 0 ? List.of("entryId=e-x reason=verify_mismatch") : List.of(),
            1024, 1.5d);
    }

    @Test
    @DisplayName("报告干净：先跑数据迁移，再把版本推到 2 并标记 COMPLETED")
    void cleanReportAdvancesVersion() {
        YuejianMigrator migrator = new YuejianMigrator(states,
            List.of(new SchemaV2Step()), dataMigration(report(3, 3, 0)));

        YuejianState state = migrator.migrate().block();

        assertThat(state).isNotNull();
        assertThat(state.getSpec().getSchemaVersion()).isEqualTo(2);
        assertThat(state.getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
        assertThat(YuejianConstants.SCHEMA_VERSION).isEqualTo(2);
        assertThat(order)
            .describedAs("数据迁移必须发生在把版本推到 2 之前")
            .containsSubsequence("data-migration", "state-v2");
    }

    @Test
    @DisplayName("报告不干净（未迁移 > 0）：版本不推进、状态 FAILED、抛错，便于重启重试")
    void uncleanReportBlocksVersionBump() {
        YuejianMigrator migrator = new YuejianMigrator(states,
            List.of(new SchemaV2Step()), dataMigration(report(3, 2, 1)));

        assertThatThrownBy(() -> migrator.migrate().block())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("笔记 HTML 迁移未完成");

        YuejianState state = current();
        assertThat(state.getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_FAILED);
        assertThat(writeLog)
            .describedAs("数据没迁移干净时，任何一次落库都不得把 schemaVersion 写成 2")
            .noneMatch(entry -> entry.startsWith("2/"));
    }

    @Test
    @DisplayName("已到 v2 的库：不再重复跑数据迁移")
    void alreadyMigratedSkipsDataMigration() {
        YuejianState state = current();
        state.getSpec().setSchemaVersion(2);
        state.getSpec().setMigrationState(YuejianState.MIGRATION_COMPLETED);
        AtomicInteger calls = new AtomicInteger();

        YuejianMigrator migrator = new YuejianMigrator(states, List.of(new SchemaV2Step()),
            dataMigration(report(3, 3, 0))) {
        };
        var ignored = migrator.migrate().block();

        assertThat(order).doesNotContain("data-migration");
        assertThat(state.getSpec().getSchemaVersion()).isEqualTo(2);
    }
}
