package xyz.tuchuan.yuejian.backup;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Extension;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.backup.BackupPackage.Config;
import xyz.tuchuan.yuejian.backup.BackupPackage.Data;
import xyz.tuchuan.yuejian.backup.BackupPackage.ModelRecord;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.migration.YuejianMigrator;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.note.HtmlSafety;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.SourceVisibilityGate;

/**
 * 备份导出与恢复（T10-③）。
 *
 * <h2>两条红线</h2>
 * <ol>
 *   <li><strong>默认绝不导出 Secret / 凭据</strong>：本类从不读取 {@code run.halo.app.extension.Secret}，
 *       包内也没有承载 Key/Cookie/授权头的字段；配置段只有白名单六键，
 *       其中 {@code secretName} 是"要引用哪个 Secret 的<em>名字</em>"，符合 DEC-011（State 不存 Key）。</li>
 *   <li><strong>恢复绝不覆盖本地已有的私人笔记</strong>：所有模型一律<strong>只补缺</strong>——
 *       记录已存在就原样保留本地、不写库，并在 {@link RestoreReport} 里逐条报告。
 *       对私人笔记还会比对 {@code spec.updatedAt}，把 {@code LOCAL_NEWER_OR_SAME} / {@code BACKUP_NEWER}
 *       一并报出来供人工判断，但<strong>动作仍然是保留本地</strong>：备份副本更新也不自动前向覆盖，
 *       因为那是不可逆的数据替换，必须有人明确决定。</li>
 * </ol>
 *
 * <h2>恢复后的安全姿态（DEVELOPMENT_PLAN.md §10.3 第 5 步）</h2>
 * <ul>
 *   <li>配置段强制写入 {@code syncEnabled=false} 与 {@code publicEnabled=false}；</li>
 *   <li>来源可见门禁关闭（内存 {@link SourceVisibilityGate} + 状态镜像 {@code sourceVisibilityReady=false}）；</li>
 *   <li>{@code gatewayState} 重置为 {@code UNCONFIGURED}——凭据不随包迁移，出站能力尚未在本实例验证，
 *       不能沿用备份里的 {@code READY} 造成"能连上"的假象；</li>
 *   <li>备份包里的 {@code schemaVersion} <strong>被丢弃</strong>，交由 {@link YuejianMigrator} 重新盖章，
 *       避免用一个来路不明的版本号把迁移状态机带偏。</li>
 * </ul>
 * 需要人工核验后才允许在设置页重新打开同步与公开。
 *
 * <h2>与 Halo 内置备份的关系</h2>
 * 本数据包是<strong>可移植导出</strong>，不是整站备份的替代品；Halo 内置备份仍是生产部署的前置条件。
 * 数据包按记录逐个读取，不宣称是跨所有对象同一时刻的数据库快照。
 */
@Component
public class BackupService {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);

    /** JSON 字段名（重复出现的字面量集中在这里）。 */
    private static final String FIELD_FORMAT = "format";
    private static final String FIELD_SCHEMA_VERSION = "schemaVersion";
    private static final String FIELD_DATA = "data";
    private static final String FIELD_CHECKSUM = "checksum";
    private static final String FIELD_UPDATED_AT = "updatedAt";
    private static final String KEY_SYNC_ENABLED = "syncEnabled";
    private static final String KEY_PUBLIC_ENABLED = "publicEnabled";

    private static final String MODEL_ENTRY = "entry";
    private static final String MODEL_PRIVATE_NOTE = "privateNote";
    private static final String MODEL_ANNOTATION = "annotation";
    private static final String MODEL_READING_STATS = "readingStats";
    private static final String MODEL_PUBLICATION = "publication";
    private static final String MODEL_SYNC_RUN = "syncRun";
    private static final String MODEL_STATE = "state";

    /** 模型段名 → 目标 spec 类型；用于在任何写库之前做结构校验。 */
    private static final Map<String, Class<?>> SPEC_TYPES = Map.of(
        MODEL_ENTRY, YuejianEntry.YuejianEntrySpec.class,
        MODEL_PRIVATE_NOTE, YuejianPrivateNote.YuejianPrivateNoteSpec.class,
        MODEL_ANNOTATION, YuejianAnnotation.YuejianAnnotationSpec.class,
        MODEL_READING_STATS, YuejianReadingStats.YuejianReadingStatsSpec.class,
        MODEL_PUBLICATION, YuejianPublication.YuejianPublicationSpec.class,
        MODEL_SYNC_RUN, YuejianSyncRun.YuejianSyncRunSpec.class,
        MODEL_STATE, YuejianState.YuejianStateSpec.class);

    private final ReactiveExtensionClient client;
    private final YuejianConfigService configService;
    private final StateRepository stateRepository;
    private final YuejianMigrator migrator;
    private final SourceVisibilityGate gate;
    private final PluginContext pluginContext;

    /**
     * 导出、校验和与 spec 树共用的映射器。
     *
     * <p>{@code SORT_PROPERTIES_ALPHABETICALLY} 让导出结果与字段声明顺序无关，
     * 校验和因此在"导出"与"导入重算"两侧稳定一致；
     * {@code JavaTimeModule + 关闭时间戳格式} 让 {@code Instant} 以 ISO-8601 落成可读文本。
     *
     * <p>用 {@code JsonMapper.builder()} 而不是 {@code new ObjectMapper().enable(MapperFeature…)}：
     * 后者在 jackson-databind 2.22 已标记过时。
     */
    private final ObjectMapper mapper = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    private final AtomicReference<BackupStatus.ExportSummary> lastExport = new AtomicReference<>();

    private final AtomicReference<RestoreReport> lastRestore = new AtomicReference<>();

    public BackupService(ReactiveExtensionClient client, YuejianConfigService configService,
        StateRepository stateRepository, YuejianMigrator migrator, SourceVisibilityGate gate,
        PluginContext pluginContext) {
        this.client = client;
        this.configService = configService;
        this.stateRepository = stateRepository;
        this.migrator = migrator;
        this.gate = gate;
        this.pluginContext = pluginContext;
    }

    // ------------------------------------------------------------------ 导出

    /** 导出七类模型与配置，生成带校验和的版本化数据包。 */
    public Mono<BackupPackage> export() {
        return Mono.zip(
                dump(YuejianEntry.class, YuejianEntry::getSpec),
                dump(YuejianPrivateNote.class, YuejianPrivateNote::getSpec),
                dump(YuejianAnnotation.class, YuejianAnnotation::getSpec),
                dump(YuejianReadingStats.class, YuejianReadingStats::getSpec),
                dump(YuejianPublication.class, YuejianPublication::getSpec),
                dump(YuejianSyncRun.class, YuejianSyncRun::getSpec),
                dump(YuejianState.class, YuejianState::getSpec))
            .flatMap(values -> {
                Data data = new Data();
                data.setEntry(values.getT1());
                data.setPrivateNote(values.getT2());
                data.setAnnotation(values.getT3());
                data.setReadingStats(values.getT4());
                data.setPublication(values.getT5());
                data.setSyncRun(values.getT6());
                data.setState(values.getT7());
                return configService.load().map(settings -> {
                    data.setConfig(configOf(settings));
                    return data;
                });
            })
            .map(this::toPackage)
            .doOnNext(pkg -> {
                lastExport.set(new BackupStatus.ExportSummary(pkg.getExportedAt(),
                    pkg.getPluginVersion(), pkg.getDataSchemaVersion(), pkg.getChecksum(),
                    pkg.getCounts()));
                log.info("阅间备份导出完成：文件 {} 条，校验和 {}",
                    pkg.getCounts().values().stream().mapToInt(Integer::intValue).sum(),
                    pkg.getChecksum());
            });
    }

    /**
     * 导出单个模型：只保留 {@code metadata.name} 与 {@code spec}。
     *
     * <p>刻意不导出 {@code metadata.version} / 创建时间等实例本地字段，
     * 免得把源实例的乐观锁版本带进目标实例。按 name 排序，保证同一份数据导出结果稳定可比。
     */
    private <E extends Extension> Mono<List<ModelRecord>> dump(Class<E> type,
        Function<E, Object> specOf) {
        // T3：导出排除墓碑（deletionTimestamp 非空）——已删除的数据不该被备份带走并复活。
        return ExtensionLiveness.liveOnly(
                client.listAll(type, ListOptions.builder().build(), Sort.unsorted()))
            .map(entity -> {
                ModelRecord record = new ModelRecord();
                record.setName(nameOf(entity));
                record.setSpec(mapper.valueToTree(specOf.apply(entity)));
                return record;
            })
            .sort(Comparator.comparing(ModelRecord::getName))
            .collectList();
    }

    private BackupPackage toPackage(Data data) {
        BackupPackage pkg = new BackupPackage();
        pkg.setFormat(BackupPackage.FORMAT);
        pkg.setSchemaVersion(BackupPackage.SCHEMA_VERSION);
        pkg.setExportedAt(DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
        pkg.setPluginVersion(pluginContext.getVersion());
        pkg.setDataSchemaVersion(dataSchemaVersionOf(data));
        Map<String, Integer> counts = new LinkedHashMap<>();
        data.models().forEach((model, records) -> counts.put(model, records.size()));
        pkg.setCounts(counts);
        pkg.setData(data);
        return seal(pkg);
    }

    /**
     * 重新计算并写入 {@code data} 的校验和。
     *
     * <p>这是数据包格式的一部分：导出时由本方法盖章，{@link #parse(JsonNode)} 时用同一算法复核。
     * 公开出来是为了让"改了内容再盖章"成为一次显式动作——包括测试里构造
     * "校验和自洽但结构非法"的包，这正是结构化校验必须能拦住的情形。
     */
    public BackupPackage seal(BackupPackage pkg) {
        pkg.setChecksum(checksum(pkg.getData()));
        return pkg;
    }

    /** 导出时的数据 schema 版本：取状态单例里的 {@code schemaVersion}（可能为 null）。 */
    private Integer dataSchemaVersionOf(Data data) {
        for (ModelRecord record : data.getState()) {
            JsonNode value = record.getSpec() == null ? null
                : record.getSpec().get(FIELD_SCHEMA_VERSION);
            if (value != null && value.isNumber()) {
                return value.intValue();
            }
        }
        return null;
    }

    private Config configOf(PublicSettings settings) {
        // 逐字段显式取值，天然只覆盖白名单六键
        Config config = new Config();
        config.setPublicOrigin(settings.getPublicOrigin());
        config.setTimeZone(settings.getTimeZone());
        config.setSecretName(settings.getSecretName());
        config.setSyncEnabled(settings.getSyncEnabled());
        config.setSyncIntervalHours(settings.getSyncIntervalHours());
        config.setPublicEnabled(settings.getPublicEnabled());
        return config;
    }

    // ------------------------------------------------------------------ 校验

    /**
     * 校验并解析数据包（格式、版本、校验和、每条记录的 name/spec），任何一项不过就抛 400。
     *
     * <p>顺序有意为之：先查便宜的字段（format / schemaVersion / data 段 / checksum 字段），
     * 再做类型映射，最后比对校验和与逐条结构——残缺包在写库之前就被挡住。
     */
    public BackupPackage parse(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw YuejianApiException.validationFailed("备份包必须是 JSON 对象");
        }
        String format = textOf(body, FIELD_FORMAT);
        if (!BackupPackage.FORMAT.equals(format)) {
            throw YuejianApiException.validationFailed(
                "不是阅间备份包：format 应为 " + BackupPackage.FORMAT);
        }
        JsonNode versionNode = body.get(FIELD_SCHEMA_VERSION);
        if (versionNode == null || !versionNode.isNumber()) {
            throw YuejianApiException.validationFailed("备份包缺少 schemaVersion");
        }
        int version = versionNode.intValue();
        if (version > BackupPackage.SCHEMA_VERSION) {
            throw YuejianApiException.validationFailed("备份包格式版本 v" + version
                + " 高于当前插件支持的 v" + BackupPackage.SCHEMA_VERSION + "，请先升级插件再恢复");
        }
        JsonNode dataNode = body.get(FIELD_DATA);
        if (dataNode == null || !dataNode.isObject()) {
            throw YuejianApiException.validationFailed("备份包缺少 data 段");
        }
        String expected = textOf(body, FIELD_CHECKSUM);
        if (expected == null || expected.isBlank()) {
            throw YuejianApiException.validationFailed("备份包缺少 checksum");
        }
        BackupPackage pkg;
        try {
            pkg = mapper.treeToValue(body, BackupPackage.class);
        } catch (JsonProcessingException e) {
            throw YuejianApiException.validationFailed("备份包结构无法解析：" + e.getOriginalMessage());
        }
        if (pkg.getData() == null) {
            throw YuejianApiException.validationFailed("备份包缺少 data 段");
        }
        // 校验和对比的是"用本类映射器重新序列化已解析的 data"，而不是 HTTP 报文里那段原始字节：
        // 报文由容器的 ObjectMapper 产出，键序与时间格式都不受本插件控制，
        // 直接对原始节点取哈希会把「合法但换个序列化器」的包误判为损坏。两端都用同一个映射器
        // 从 POJO 重新生成，表示形式才真正可比。它是完整性/损坏检测，**不是**防篡改的安全控制。
        String actual = checksum(pkg.getData());
        if (!actual.equalsIgnoreCase(expected)) {
            throw YuejianApiException.validationFailed(
                "备份包校验和不匹配（文件可能已损坏或被改动），拒绝恢复");
        }
        validateRecords(pkg);
        return pkg;
    }

    /**
     * 逐条结构校验：name 非空、spec 是对象，并且 spec <strong>真的能映射成目标模型的 spec 类型</strong>。
     *
     * <p>放在 {@link #parse(JsonNode)} 里、任何写库之前跑完，恢复才具备"要么整包可解析、要么一条都不写"
     * 的性质——否则一个字段类型写坏的包会在恢复中途炸掉，留下半套数据。
     */
    private void validateRecords(BackupPackage pkg) {
        for (Map.Entry<String, List<ModelRecord>> model : pkg.getData().models().entrySet()) {
            List<ModelRecord> records = model.getValue();
            for (int i = 0; i < records.size(); i++) {
                ModelRecord record = records.get(i);
                if (record == null || record.getName() == null || record.getName().isBlank()) {
                    throw YuejianApiException.validationFailed(
                        "备份包 data." + model.getKey() + "[" + i + "] 缺少 name");
                }
                if (record.getSpec() == null || !record.getSpec().isObject()) {
                    throw YuejianApiException.validationFailed(
                        "备份包 data." + model.getKey() + "[" + i + "] 缺少 spec 对象");
                }
                Class<?> specType = SPEC_TYPES.get(model.getKey());
                if (specType != null) {
                    toSpec(record.getSpec(), specType);
                }
            }
        }
    }

    // ------------------------------------------------------------------ 恢复

    /**
     * 恢复数据包：所有模型只补缺、不覆盖，然后把实例带回私密姿态。
     *
     * @param pkg 已通过 {@link #parse(JsonNode)} 校验的数据包
     */
    public Mono<RestoreReport> restore(BackupPackage pkg) {
        Data data = pkg.getData();
        RestoreReport report = new RestoreReport();
        report.setRestoredAt(DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
        report.setBackupSchemaVersion(pkg.getSchemaVersion());

        List<RestoreReport.NoteConflict> conflicts = new ArrayList<>();
        AtomicInteger conflictsSeen = new AtomicInteger();

        return restoreModel(report, MODEL_ENTRY, YuejianEntry.class, YuejianEntry::new,
                (entity, spec) -> entity.setSpec(toSpec(spec, YuejianEntry.YuejianEntrySpec.class)),
                data.getEntry(), null)
            .then(restoreModel(report, MODEL_ANNOTATION, YuejianAnnotation.class,
                YuejianAnnotation::new,
                (entity, spec) -> entity.setSpec(
                    toSpec(spec, YuejianAnnotation.YuejianAnnotationSpec.class)),
                data.getAnnotation(), null))
            .then(restoreModel(report, MODEL_READING_STATS, YuejianReadingStats.class,
                YuejianReadingStats::new,
                (entity, spec) -> entity.setSpec(
                    toSpec(spec, YuejianReadingStats.YuejianReadingStatsSpec.class)),
                data.getReadingStats(), null))
            .then(restoreModel(report, MODEL_PUBLICATION, YuejianPublication.class,
                YuejianPublication::new,
                (entity, spec) -> entity.setSpec(
                    toSpec(spec, YuejianPublication.YuejianPublicationSpec.class)),
                data.getPublication(), null))
            .then(restoreModel(report, MODEL_SYNC_RUN, YuejianSyncRun.class, YuejianSyncRun::new,
                (entity, spec) -> entity.setSpec(
                    toSpec(spec, YuejianSyncRun.YuejianSyncRunSpec.class)),
                data.getSyncRun(), null))
            // 私人笔记放在最后：它是红线 2 的重点，冲突明细需要完整回报
            .then(restoreModel(report, MODEL_PRIVATE_NOTE, YuejianPrivateNote.class,
                YuejianPrivateNote::new,
                (entity, spec) -> {
                    YuejianPrivateNote.YuejianPrivateNoteSpec parsed =
                        toSpec(spec, YuejianPrivateNote.YuejianPrivateNoteSpec.class);
                    sanitizeImportedNote(parsed, spec);
                    entity.setSpec(parsed);
                },
                data.getPrivateNote(),
                (record, local) -> collectNoteConflict(conflicts, conflictsSeen, record, local)))
            .then(restoreState(data.getState()))
            .doOnNext(ignored -> report.setStateRestored(true))
            .then(restoreConfig(data.getConfig()))
            // 恢复后重新盖章 schemaVersion / migrationState：绝不接受备份包里的版本号
            .then(Mono.defer(migrator::migrate))
            .doOnNext(state -> {
                report.setSchemaVersionAfter(state.getSpec() == null
                    ? null : state.getSpec().getSchemaVersion());
                report.setNoteConflicts(conflicts);
                report.setNoteConflictsTruncated(
                    conflictsSeen.get() > RestoreReport.CONFLICT_REPORT_LIMIT);
                lastRestore.set(report);
                log.info("阅间备份恢复完成：记录 {} 条已补回，{} 条本地已存在被保留",
                    report.getModels().stream().mapToInt(RestoreReport.ModelCount::created).sum(),
                    report.getModels().stream().mapToInt(RestoreReport.ModelCount::keptLocal).sum());
            })
            .thenReturn(report);
    }

    /**
     * 单模型恢复：逐条 {@code fetch → 不存在才 create}。
     *
     * <p>用 {@code concatMap} 串行写库，避免一次性打满数据库；计数在链内累加，
     * 链结束才写进报告。
     */
    private <E extends Extension> Mono<Void> restoreModel(RestoreReport report, String model,
        Class<E> type, Supplier<E> factory, BiConsumer<E, JsonNode> specSetter,
        List<ModelRecord> records, BiConsumer<ModelRecord, E> onKeptLocal) {
        List<ModelRecord> items = records == null ? List.of() : records;
        if (items.isEmpty()) {
            report.getModels().add(new RestoreReport.ModelCount(model, 0, 0));
            return Mono.empty();
        }
        AtomicInteger created = new AtomicInteger();
        AtomicInteger keptLocal = new AtomicInteger();
        AtomicInteger keptTombstone = new AtomicInteger();
        return Flux.fromIterable(items)
            // T3：这里必须是原始读取（含墓碑）。用过滤读会把本地墓碑当成"不存在"而 create → 409；
            // 现在墓碑按"本地已存在"保留，并单独计数（仍计入 keptLocal，报告口径不变）。
            .concatMap(record -> client.fetch(type, record.getName())
                .map(existing -> {
                    keptLocal.incrementAndGet();
                    if (!ExtensionLiveness.isLive(existing)) {
                        keptTombstone.incrementAndGet();
                    }
                    if (onKeptLocal != null) {
                        onKeptLocal.accept(record, existing);
                    }
                    return Boolean.FALSE;
                })
                .switchIfEmpty(Mono.defer(() -> {
                    E entity = factory.get();
                    Metadata metadata = new Metadata();
                    metadata.setName(record.getName());
                    entity.setMetadata(metadata);
                    specSetter.accept(entity, record.getSpec());
                    return client.create(entity)
                        .doOnNext(ignored -> created.incrementAndGet())
                        .thenReturn(Boolean.TRUE);
                })))
            .then(Mono.fromRunnable(() -> {
                report.getModels()
                    .add(new RestoreReport.ModelCount(model, created.get(), keptLocal.get()));
                if (keptTombstone.get() > 0) {
                    log.info("阅间备份导入：{} 有 {} 条本地对象已删除（墓碑），按本地已存在保留、未重建",
                        model, keptTombstone.get());
                }
            }));
    }

    /** 记录一条"本地已存在所以没覆盖"的私人笔记，超出上限只计数不再累积明细。 */
    private void collectNoteConflict(List<RestoreReport.NoteConflict> conflicts,
        AtomicInteger seen, ModelRecord record, YuejianPrivateNote local) {
        int index = seen.incrementAndGet();
        if (index > RestoreReport.CONFLICT_REPORT_LIMIT) {
            return;
        }
        Instant localAt = local.getSpec() == null ? null : local.getSpec().getUpdatedAt();
        Instant backupAt = instantOf(record.getSpec(), FIELD_UPDATED_AT);
        String reason;
        if (localAt == null || backupAt == null) {
            reason = RestoreReport.NoteConflict.UNKNOWN;
        } else if (backupAt.isAfter(localAt)) {
            reason = RestoreReport.NoteConflict.BACKUP_NEWER;
        } else {
            reason = RestoreReport.NoteConflict.LOCAL_NEWER_OR_SAME;
        }
        conflicts.add(new RestoreReport.NoteConflict(record.getName(),
            RestoreReport.NoteConflict.KEPT_LOCAL, reason, iso(localAt), iso(backupAt)));
    }

    /**
     * 恢复状态单例。
     *
     * <p>这是唯一会<strong>覆盖</strong>本地对象的模型：状态单例本身就是"配置/绑定"，
     * 只补缺等于什么都没恢复（它永远存在）。覆盖时强制三件事：
     * 丢弃备份包的 {@code schemaVersion}、把 {@code migrationState} 归零交给迁移器、关闭可见性镜像。
     */
    private Mono<YuejianState> restoreState(List<ModelRecord> records) {
        ModelRecord record = records == null || records.isEmpty() ? null : records.get(0);
        return stateRepository.ensureExists().flatMap(existing -> {
            YuejianState.YuejianStateSpec imported = record == null
                ? new YuejianState.YuejianStateSpec()
                : toSpec(record.getSpec(), YuejianState.YuejianStateSpec.class);
            imported.setSchemaVersion(null);
            imported.setMigrationState(YuejianState.MIGRATION_NONE);
            imported.setSourceVisibilityReady(false);
            imported.setGatewayState(YuejianState.GATEWAY_UNCONFIGURED);
            existing.setSpec(imported);
            return Retries.onConflict(client.update(existing));
        });
    }

    /**
     * 恢复配置：只写包内出现过的键，并强制关闭自动同步与公开总开关。
     *
     * <p>刻意<strong>不</strong>把包里没提的键写成 null——那会清掉目标实例已有的可用配置，
     * 而"恢复"不该顺手删配置。
     */
    private Mono<Void> restoreConfig(Config config) {
        PublicSettings patch = new PublicSettings();
        Set<String> explicit = new LinkedHashSet<>();
        if (config != null) {
            if (config.getPublicOrigin() != null) {
                patch.setPublicOrigin(config.getPublicOrigin());
                explicit.add("publicOrigin");
            }
            if (config.getTimeZone() != null) {
                patch.setTimeZone(config.getTimeZone());
                explicit.add("timeZone");
            }
            if (config.getSecretName() != null) {
                patch.setSecretName(config.getSecretName());
                explicit.add("secretName");
            }
            if (config.getSyncIntervalHours() != null) {
                patch.setSyncIntervalHours(config.getSyncIntervalHours());
                explicit.add("syncIntervalHours");
            }
        }
        // 红线：恢复后必须回到私密与"不自动出站"
        patch.setSyncEnabled(false);
        explicit.add(KEY_SYNC_ENABLED);
        patch.setPublicEnabled(false);
        explicit.add(KEY_PUBLIC_ENABLED);

        return configService.revision()
            .flatMap(revision -> configService.update(patch, explicit, revision))
            .doOnNext(settings -> {
                gate.close();
                log.info("恢复后已回到私密姿态：syncEnabled={} publicEnabled={} 可见门禁已关闭",
                    settings.getSyncEnabled(), settings.getPublicEnabled());
            })
            .then();
    }

    // ------------------------------------------------------------------ 状态

    /** 备份能力与实时记录数（供 Console 状态查询）。 */
    public Mono<BackupStatus> status() {
        return Mono.zip(
                count(YuejianEntry.class), count(YuejianPrivateNote.class),
                count(YuejianAnnotation.class), count(YuejianReadingStats.class),
                count(YuejianPublication.class), count(YuejianSyncRun.class),
                count(YuejianState.class))
            .map(values -> {
                BackupStatus status = new BackupStatus();
                Map<String, Integer> counts = new LinkedHashMap<>();
                counts.put(MODEL_ENTRY, values.getT1());
                counts.put(MODEL_PRIVATE_NOTE, values.getT2());
                counts.put(MODEL_ANNOTATION, values.getT3());
                counts.put(MODEL_READING_STATS, values.getT4());
                counts.put(MODEL_PUBLICATION, values.getT5());
                counts.put(MODEL_SYNC_RUN, values.getT6());
                counts.put(MODEL_STATE, values.getT7());
                status.setModelCounts(counts);
                status.setLastExport(lastExport.get());
                status.setLastRestore(lastRestore.get());
                return status;
            });
    }

    private <E extends Extension> Mono<Integer> count(Class<E> type) {
        // T3：状态页的模型计数同样只数存活对象，与导出/读路径口径一致。
        return ExtensionLiveness.liveOnly(
                client.listAll(type, ListOptions.builder().build(), Sort.unsorted()))
            .count()
            .map(Long::intValue);
    }

    // ------------------------------------------------------------------ 工具

    /**
     * F05-3 / F05-5b-1：备份包里的 HTML 正文必须过白名单；
     * 旧 v1 包只有 markdown 没有 bodyHtml 时，直接读原始 JSON 中的 markdown 键，
     * 走迁移转 HTML + 净化 + 写 bodyHtml/legacyMarkdown，不得因模型无该字段而丢正文。
     */
    private void sanitizeImportedNote(YuejianPrivateNote.YuejianPrivateNoteSpec spec, JsonNode rawSpec) {
        if (spec == null) {
            return;
        }
        if (spec.getBodyHtml() != null && !spec.getBodyHtml().isBlank()) {
            spec.setBodyHtml(HtmlSafety.sanitize(spec.getBodyHtml()));
            if (spec.getBodyFormat() == null || spec.getBodyFormat().isBlank()) {
                spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
            }
            if (spec.getLegacyMarkdown() == null && rawSpec != null && rawSpec.hasNonNull("markdown")) {
                spec.setLegacyMarkdown(rawSpec.get("markdown").asText());
                if (spec.getLegacyMarkdownMigratedAt() == null) {
                    spec.setLegacyMarkdownMigratedAt(Instant.now());
                }
            }
        } else if (rawSpec != null && rawSpec.hasNonNull("markdown")) {
            String markdown = rawSpec.get("markdown").asText();
            if (!markdown.isBlank()) {
                String html = HtmlSafety.fromMarkdown(markdown);
                spec.setBodyHtml(html);
                spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
                spec.setLegacyMarkdown(markdown);
                spec.setLegacyMarkdownMigratedAt(Instant.now());
            }
        }
    }

    private <T> T toSpec(JsonNode spec, Class<T> specType) {
        try {
            return mapper.treeToValue(spec, specType);
        } catch (JsonProcessingException e) {
            throw YuejianApiException.validationFailed(
                "备份包中 " + specType.getSimpleName() + " 结构无法解析");
        }
    }

    private String checksum(Object value) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(value);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("备份包序列化失败", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    private static String nameOf(Extension entity) {
        return entity.getMetadata() == null ? null : entity.getMetadata().getName();
    }

    private static String textOf(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private static Instant instantOf(JsonNode spec, String field) {
        JsonNode value = spec == null ? null : spec.get(field);
        if (value == null || !value.isTextual()) {
            return null;
        }
        try {
            return Instant.parse(value.textValue());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String iso(Instant instant) {
        return instant == null ? null : DateTimeFormatter.ISO_INSTANT.format(instant);
    }

}
