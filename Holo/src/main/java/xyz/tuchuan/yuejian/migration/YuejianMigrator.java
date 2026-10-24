package xyz.tuchuan.yuejian.migration;

import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.StateRepository;

/**
 * schema 迁移状态机（DEVELOPMENT_PLAN.md §4.5、T10-①）。
 *
 * <p>状态迁移（字段 {@code YuejianState.spec.migrationState}）：
 * <pre>
 *   NONE（初值：尚未判定）
 *     ├─ 有步骤待执行 → REQUIRED ─(每步各自提交)→ COMPLETED
 *     ├─ 无步骤待执行（版本已到） → COMPLETED
 *     └─ 步骤抛错 / 检测到降级 → FAILED（不推进版本，业务数据不动）
 * </pre>
 *
 * <p>三条硬性质：
 * <ol>
 *   <li><strong>只增量</strong>：步骤只允许「缺失才补」（见 {@link MigrationStep} 的只增量契约），
 *       因此不删字段、不覆盖已有值。</li>
 *   <li><strong>逐版本提交</strong>：每步成功即把 {@code schemaVersion} 落成该步版本，
 *       所以中断后重跑从未完成处继续，已完成步骤不重做——「迁移中断可继续」。</li>
 *   <li><strong>幂等</strong>：{@code schemaVersion} 已达目标且状态已是 {@code COMPLETED} 时<strong>零写入</strong>，
 *       重启后 {@code metadata.version} 不变（docs/data-model.md §3.7）。</li>
 * </ol>
 *
 * <p>失败语义：只把 {@code migrationState} 置 {@code FAILED} 并向上抛错，<strong>不推进 {@code schemaVersion}</strong>、
 * 不改动任何业务记录。调用方（{@code YuejianInitializer}）不得把它当成初始化成功——按 T10-②，
 * 此时公开内容与写入应保持关闭。
 *
 * <p>目标版本 = 已注册步骤的最高 {@code targetVersion()}（步骤是运行时的唯一事实源）；
 * 它与 {@link YuejianConstants#SCHEMA_VERSION} 的一致性由单测 {@code YuejianMigratorTest} 钉住。
 */
@Component
public class YuejianMigrator {

    private static final Logger log = LoggerFactory.getLogger(YuejianMigrator.class);

    /** 数据迁移落地的版本号（与 {@link NoteHtmlMigration#targetVersion()} 一致）。 */
    private static final int DATA_MIGRATION_TARGET_VERSION = NoteHtmlMigration.TARGET_VERSION;

    private final StateRepository stateRepository;
    private final List<MigrationStep> steps;

    private final NoteHtmlMigration noteHtmlMigration;

    /** 测试用：不带数据迁移（等价于「本版本没有数据迁移」）。 */
    public YuejianMigrator(StateRepository stateRepository, List<MigrationStep> steps) {
        this(stateRepository, steps, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public YuejianMigrator(StateRepository stateRepository, List<MigrationStep> steps,
        NoteHtmlMigration noteHtmlMigration) {
        this.stateRepository = stateRepository;
        this.steps = steps.stream()
            .sorted(Comparator.comparingInt(MigrationStep::targetVersion))
            .toList();
        this.noteHtmlMigration = noteHtmlMigration;
    }

    /** 目标 schema 版本（= 最高步骤版本；没有步骤时退回发布版本号）。 */
    public int targetVersion() {
        return steps.stream()
            .mapToInt(MigrationStep::targetVersion)
            .max()
            .orElse(YuejianConstants.SCHEMA_VERSION);
    }

    /** 执行（或跳过）迁移，返回迁移后的单例状态。 */
    public Mono<YuejianState> migrate() {
        return Mono.defer(() -> stateRepository.ensureExists().flatMap(this::evaluate));
    }

    /** 状态机判定：先看是否需要动作，再决定是否落库。 */
    private Mono<YuejianState> evaluate(YuejianState state) {
        Integer recorded = recordedVersion(state);
        int target = targetVersion();

        if (recorded != null && recorded > target) {
            // 库里的 schema 比当前插件新（换了旧 JAR）。绝不改动数据，只标记 FAILED 并阻塞。
            return markFailed(new IllegalStateException(
                "检测到 schema 降级：库中 schemaVersion=v" + recorded + "，当前插件只支持到 v" + target
                    + "；已进入迁移阻塞，请用对应版本插件或隔离副本恢复"));
        }

        if (recorded != null && recorded == target
            && YuejianState.MIGRATION_COMPLETED.equals(migrationStateOf(state))) {
            // 幂等关键路径：已是最新且已标记完成 → 零写入，重启不改 metadata.version。
            return Mono.just(state);
        }

        return runPendingSteps(recorded == null ? 0 : recorded);
    }

    /** 执行所有版本高于已记录版本的步骤。 */
    private Mono<YuejianState> runPendingSteps(int fromVersion) {
        List<MigrationStep> pending = steps.stream()
            .filter(step -> step.targetVersion() > fromVersion)
            .toList();

        if (pending.isEmpty()) {
            // 例如：版本号已到、只是 migrationState 还没标 COMPLETED 的历史记录。
            return complete();
        }

        int dataVersion = DATA_MIGRATION_TARGET_VERSION;
        List<MigrationStep> beforeData = pending.stream()
            .filter(step -> step.targetVersion() < dataVersion).toList();
        List<MigrationStep> afterData = pending.stream()
            .filter(step -> step.targetVersion() >= dataVersion).toList();

        return stateRepository.mutate(spec -> spec.setMigrationState(YuejianState.MIGRATION_REQUIRED))
            .doOnNext(state -> log.info("检测到待执行的 schema 迁移：from=v{} to=v{}，共 {} 步",
                fromVersion, targetVersion(), pending.size()))
            .thenMany(Flux.fromIterable(beforeData).concatMap(this::applyStep))
            // 数据迁移必须在把版本推到 2 之前完成（用户约束：未迁移 0 条才算成功）
            .then(Mono.defer(() -> runDataMigration(fromVersion)))
            .thenMany(Flux.fromIterable(afterData).concatMap(this::applyStep))
            .then(Mono.defer(this::complete))
            .onErrorResume(this::markFailed);
    }

    /**
     * 数据迁移（v2 的笔记 Markdown→HTML）：**必须在版本推进到 2 之前跑完并核对干净**。
     *
     * <p>不干净（未迁移 > 0 或失败 > 0）就抛错：迁移器会把状态置 FAILED、**不推进版本**，
     * 重启后会重试——绝不带着半迁移的数据把版本标成 2。
     */
    private Mono<Void> runDataMigration(int fromVersion) {
        if (noteHtmlMigration == null || fromVersion >= DATA_MIGRATION_TARGET_VERSION) {
            return Mono.empty();
        }
        return noteHtmlMigration.migrate().flatMap(report -> {
            log.info("笔记 HTML 迁移报告：{}", NoteHtmlMigration.describe(report));
            if (report.clean()) {
                return Mono.empty();
            }
            return Mono.error(new IllegalStateException(
                "笔记 HTML 迁移未完成，版本不推进：unmigrated=" + report.unmigrated()
                    + " failed=" + report.failed() + " overLimit=" + report.overLimit()
                    + "（详见迁移报告日志）"));
        });
    }

    /** 单个步骤：应用后立刻把 schemaVersion 提交到该步版本（中断后不重做）。 */
    private Mono<YuejianState> applyStep(MigrationStep step) {
        return stateRepository.mutate(spec -> {
            step.applyTo(spec);
            spec.setSchemaVersion(step.targetVersion());
            spec.setMigrationState(YuejianState.MIGRATION_REQUIRED);
        }).doOnNext(state -> log.info("schema 迁移已提交：v{}（{}）",
            step.targetVersion(), step.description()));
    }

    /** 全部步骤完成：版本推到目标并标记 COMPLETED。 */
    private Mono<YuejianState> complete() {
        return stateRepository.mutate(spec -> {
            spec.setSchemaVersion(targetVersion());
            spec.setMigrationState(YuejianState.MIGRATION_COMPLETED);
        }).doOnNext(state -> log.info("schema 迁移完成：schemaVersion=v{}", targetVersion()));
    }

    /**
     * 标记 FAILED 并原样抛出原因。
     *
     * <p>只动 {@code migrationState}：{@code schemaVersion} 与业务记录保持失败前的状态，
     * 所以数据不会被破坏，重跑也从最后一个已提交版本继续。若连 FAILED 都写不进去
     * （数据库不可用），记录日志后仍然抛出原始错误——不假装成功。
     */
    private Mono<YuejianState> markFailed(Throwable cause) {
        log.error("schema 迁移失败，业务数据与已提交版本保持不变", cause);
        return stateRepository.mutate(spec -> spec.setMigrationState(YuejianState.MIGRATION_FAILED))
            .onErrorResume(persistError -> {
                log.error("迁移失败后写入 FAILED 状态也失败（数据库不可用？）", persistError);
                return Mono.empty();
            })
            .then(Mono.error(cause));
    }

    private Integer recordedVersion(YuejianState state) {
        return state.getSpec() == null ? null : state.getSpec().getSchemaVersion();
    }

    private String migrationStateOf(YuejianState state) {
        return state.getSpec() == null ? null : state.getSpec().getMigrationState();
    }
}
