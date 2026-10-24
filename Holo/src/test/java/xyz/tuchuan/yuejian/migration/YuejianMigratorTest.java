package xyz.tuchuan.yuejian.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.StateRepository;

/**
 * T10-①：schema 迁移状态机（NONE/REQUIRED/COMPLETED/FAILED）与"只增量、幂等、可续跑"。
 *
 * <p>用内存版 {@link StateRepository} 替身（{@code mutate} 真的写同一张 map），
 * 并把每次写库后的 {@code schemaVersion/migrationState} 快照记进 {@code writeLog}，
 * 以便直接断言"哪些状态真的落了库"——尤其是"已最新时零写入"这条幂等性质。
 */
class YuejianMigratorTest {

    private StateRepository states;
    private Map<String, YuejianState> store;
    private List<String> writeLog;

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
            return Mono.just(state);
        });
    }

    @Test
    @DisplayName("全新记录：跑基线步骤并把 schemaVersion 落成当前版本、标记 COMPLETED")
    void freshRecordRunsBaselineAndCompletes() {
        YuejianMigrator migrator = migrator(new BaselineSchemaV1Step(), new SchemaV2Step());

        YuejianState state = migrator.migrate().block();

        assertThat(migrator.targetVersion()).isEqualTo(YuejianConstants.SCHEMA_VERSION);
        assertThat(state.getSpec().getSchemaVersion()).isEqualTo(YuejianConstants.SCHEMA_VERSION);
        assertThat(state.getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
        // REQUIRED 必须在跑步骤之前落库：进程被杀时状态页看得到"迁移进行中"
        assertThat(writeLog).contains("null/REQUIRED");
        assertThat(writeLog).endsWith(YuejianConstants.SCHEMA_VERSION + "/COMPLETED");
    }

    @Test
    @DisplayName("幂等：版本已到且已 COMPLETED 时重复执行零写入")
    void alreadyCompletedWritesNothing() {
        YuejianState.YuejianStateSpec spec = current().getSpec();
        spec.setSchemaVersion(YuejianConstants.SCHEMA_VERSION);
        spec.setMigrationState(YuejianState.MIGRATION_COMPLETED);
        writeLog.clear();

        YuejianMigrator migrator = migrator(new BaselineSchemaV1Step(), new SchemaV2Step());
        YuejianState first = migrator.migrate().block();
        YuejianState second = migrator.migrate().block();

        // 零写入 = 重启后 metadata.version 不变（docs/data-model.md §3.7）
        assertThat(writeLog).isEmpty();
        assertThat(first.getSpec().getSchemaVersion()).isEqualTo(YuejianConstants.SCHEMA_VERSION);
        assertThat(second.getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
    }

    @Test
    @DisplayName("旧代码记录（有 schemaVersion 无 migrationState）：补标一次，之后不再写")
    void legacyRecordGetsMigrationStateCompletedOnce() {
        YuejianState.YuejianStateSpec spec = current().getSpec();
        spec.setSchemaVersion(YuejianConstants.SCHEMA_VERSION);
        spec.setMigrationState(null);
        writeLog.clear();

        YuejianMigrator migrator = migrator(new BaselineSchemaV1Step(), new SchemaV2Step());
        migrator.migrate().block();

        assertThat(current().getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
        assertThat(writeLog).containsExactly(YuejianConstants.SCHEMA_VERSION + "/COMPLETED");

        migrator.migrate().block();
        assertThat(writeLog).hasSize(1);
    }

    @Test
    @DisplayName("按版本升序执行；已记录的版本不重跑；逐步提交各自的 schemaVersion")
    void appliesPendingStepsInOrderAndCommitsEachVersion() {
        YuejianState.YuejianStateSpec spec = current().getSpec();
        spec.setSchemaVersion(1);
        spec.setMigrationState(YuejianState.MIGRATION_NONE);
        writeLog.clear();

        List<Integer> applied = new ArrayList<>();
        // 故意乱序传入，验证迁移器自己按 targetVersion 排序
        YuejianMigrator migrator = migrator(new RecordingStep(3, applied), new RecordingStep(1, applied),
            new RecordingStep(2, applied));

        YuejianState state = migrator.migrate().block();

        assertThat(migrator.targetVersion()).isEqualTo(3);
        assertThat(applied).containsExactly(2, 3);
        assertThat(state.getSpec().getSchemaVersion()).isEqualTo(3);
        assertThat(state.getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
        assertThat(writeLog).containsExactly("1/REQUIRED", "2/REQUIRED", "3/REQUIRED", "3/COMPLETED");
    }

    @Test
    @DisplayName("没有版本号的老记录：从 0 起把所有步骤跑一遍")
    void recordWithoutVersionRunsEveryStep() {
        List<Integer> applied = new ArrayList<>();
        YuejianMigrator migrator = migrator(new RecordingStep(2, applied), new RecordingStep(1, applied));

        migrator.migrate().block();

        assertThat(applied).containsExactly(1, 2);
        assertThat(current().getSpec().getSchemaVersion()).isEqualTo(2);
    }

    @Test
    @DisplayName("步骤抛错：标记 FAILED，只保留已提交版本，业务字段一律不动")
    void failingStepMarksFailedAndKeepsCommittedVersion() {
        YuejianState.YuejianStateSpec spec = current().getSpec();
        spec.setBoundOwnerUsername("yuejian-admin");
        spec.setLastSuccessfulShelfAt(Instant.parse("2026-10-01T00:00:00Z"));
        spec.setSourceVisibilityReady(true);
        spec.setMigrationState(YuejianState.MIGRATION_NONE);
        writeLog.clear();

        List<Integer> applied = new ArrayList<>();
        IllegalStateException boom = new IllegalStateException("步骤 v2 故意失败");
        YuejianMigrator migrator = migrator(new RecordingStep(1, applied), new RecordingStep(2, applied, boom));

        assertThatThrownBy(() -> migrator.migrate().block()).isSameAs(boom);

        // 失败只改 migrationState：v1 已提交，v2 未推进
        assertThat(current().getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_FAILED);
        assertThat(current().getSpec().getSchemaVersion()).isEqualTo(1);
        assertThat(applied).containsExactly(1);
        // 业务数据未被破坏
        assertThat(current().getSpec().getBoundOwnerUsername()).isEqualTo("yuejian-admin");
        assertThat(current().getSpec().getLastSuccessfulShelfAt())
            .isEqualTo(Instant.parse("2026-10-01T00:00:00Z"));
        assertThat(current().getSpec().getSourceVisibilityReady()).isTrue();
    }

    @Test
    @DisplayName("失败后重跑：从未完成的版本继续，已完成步骤不重做")
    void resumeAfterFailureSkipsCompletedSteps() {
        YuejianState.YuejianStateSpec spec = current().getSpec();
        spec.setSchemaVersion(1);
        spec.setMigrationState(YuejianState.MIGRATION_FAILED);
        writeLog.clear();

        List<Integer> applied = new ArrayList<>();
        YuejianMigrator migrator = migrator(new RecordingStep(1, applied), new RecordingStep(2, applied));

        YuejianState state = migrator.migrate().block();

        assertThat(applied).containsExactly(2);
        assertThat(state.getSpec().getSchemaVersion()).isEqualTo(2);
        assertThat(state.getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
    }

    @Test
    @DisplayName("降级：库里的 schema 比插件新时阻塞为 FAILED，且不改动任何数据")
    void downgradeIsBlockedWithoutTouchingData() {
        YuejianState.YuejianStateSpec spec = current().getSpec();
        spec.setSchemaVersion(5);
        spec.setMigrationState(YuejianState.MIGRATION_NONE);
        spec.setBoundOwnerUsername("yuejian-admin");
        writeLog.clear();

        YuejianMigrator migrator = migrator(new BaselineSchemaV1Step(), new SchemaV2Step());

        assertThatThrownBy(() -> migrator.migrate().block())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("降级");

        assertThat(current().getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_FAILED);
        assertThat(current().getSpec().getSchemaVersion()).isEqualTo(5);
        assertThat(current().getSpec().getBoundOwnerUsername()).isEqualTo("yuejian-admin");
        // 降级不做任何迁移，只落一次 FAILED
        assertThat(writeLog).containsExactly("5/FAILED");
    }

    @Test
    @DisplayName("FAILED 状态写不进去时仍然抛原始错误，不假装成功")
    void failedPersistStillPropagatesOriginalError() {
        List<Integer> applied = new ArrayList<>();
        IllegalStateException boom = new IllegalStateException("步骤炸了");
        var calls = new AtomicInteger();

        // 写序：① REQUIRED 成功 → ② 步骤执行时抛 boom → ③ 标记 FAILED 时数据库也不可用
        StateRepository broken = mock(StateRepository.class);
        when(broken.ensureExists()).thenAnswer(invocation -> Mono.just(current()));
        when(broken.mutate(any())).thenAnswer(invocation -> {
            Consumer<YuejianState.YuejianStateSpec> mutator = invocation.getArgument(0);
            YuejianState state = current();
            return switch (calls.incrementAndGet()) {
                case 1 -> {
                    mutator.accept(state.getSpec());
                    yield Mono.just(state);
                }
                case 2 -> Mono.fromRunnable(() -> mutator.accept(state.getSpec())).then(Mono.just(state));
                default -> Mono.error(new IllegalStateException("连 FAILED 都写不进"));
            };
        });

        YuejianMigrator migrator = new YuejianMigrator(broken,
            List.of(new RecordingStep(1, applied, boom)));

        assertThatThrownBy(() -> migrator.migrate().block()).isSameAs(boom);
        assertThat(applied).isEmpty();
    }

    @Test
    @DisplayName("基线步骤只增量：已有值一律保留，缺失值才补默认")
    void baselineStepIsAdditiveAndRepeatable() {
        YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
        spec.setGatewayState(YuejianState.GATEWAY_READY);
        spec.setSourceVisibilityReady(true);
        spec.setMigrationState(null);

        BaselineSchemaV1Step step = new BaselineSchemaV1Step();
        step.applyTo(spec);
        step.applyTo(spec);

        assertThat(spec.getGatewayState()).isEqualTo(YuejianState.GATEWAY_READY);
        assertThat(spec.getSourceVisibilityReady()).isTrue();
        assertThat(spec.getMigrationState()).isEqualTo(YuejianState.MIGRATION_NONE);
    }

    @Test
    @DisplayName("内置步骤必须覆盖到发布版本号，防止改了 SCHEMA_VERSION 却忘了加迁移步骤")
    void builtInStepsCoverCurrentSchemaVersion() {
        // F05-4b：v2 步骤必须存在，且最高步骤版本 = 发布版本号（否则「提了版本却没步骤」会静默丢迁移）
        assertThat(new BaselineSchemaV1Step().targetVersion()).isEqualTo(1);
        assertThat(new SchemaV2Step().targetVersion()).isEqualTo(YuejianConstants.SCHEMA_VERSION);
    }

    private YuejianMigrator migrator(MigrationStep... steps) {
        return new YuejianMigrator(states, List.of(steps));
    }

    /** 内存版单例：不存在则按 {@code StateRepository.newSpec()} 的初值创建。 */
    private YuejianState current() {
        return store.computeIfAbsent(YuejianState.SINGLETON_NAME, name -> {
            YuejianState state = new YuejianState();
            Metadata metadata = new Metadata();
            metadata.setName(name);
            state.setMetadata(metadata);
            YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
            spec.setGatewayState(YuejianState.GATEWAY_UNCONFIGURED);
            spec.setMigrationState(YuejianState.MIGRATION_NONE);
            spec.setSourceVisibilityReady(false);
            state.setSpec(spec);
            return state;
        });
    }

    /** 测试用迁移步骤：记录执行顺序，可选地在执行时抛错。 */
    private static final class RecordingStep implements MigrationStep {

        private final int version;
        private final List<Integer> applied;
        private final RuntimeException failure;

        RecordingStep(int version, List<Integer> applied) {
            this(version, applied, null);
        }

        RecordingStep(int version, List<Integer> applied, RuntimeException failure) {
            this.version = version;
            this.applied = applied;
            this.failure = failure;
        }

        @Override
        public int targetVersion() {
            return version;
        }

        @Override
        public String description() {
            return "测试步骤 v" + version;
        }

        @Override
        public void applyTo(YuejianState.YuejianStateSpec spec) {
            if (failure != null) {
                throw failure;
            }
            applied.add(version);
        }
    }
}
