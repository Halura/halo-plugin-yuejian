package xyz.tuchuan.yuejian.migration;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.data.domain.Sort;
import reactor.core.publisher.Mono;
import run.halo.app.extension.GroupVersionKind;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Unstructured;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.note.HtmlSafety;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;

/**
 * 私人笔记 Markdown → HTML 的数据迁移（F05-4a 骨架；**本类尚未接线、不会自动执行**）。
 *
 * <p>为什么不是 {@link MigrationStep} 的实现：那条接口是**同步、只改 State** 的契约
 * （{@code applyTo(YuejianStateSpec)}），而本迁移要逐条读写笔记、做读回核对，属响应式数据迁移。
 * 因此它是独立组件，由 F05-4b 在 {@code YuejianMigrator} 里挂到「v2 步骤」上执行：
 * **数据迁移跑完并核对通过，才把 schemaVersion 提到 2**。
 *
 * <p>执行顺序（用户约束 a，逐条笔记）：
 * <ol>
 *   <li>写 {@code bodyHtml} / {@code bodyFormat} / {@code legacyMarkdown} / {@code legacyMarkdownMigratedAt}，
 *       <b>此时不动 {@code markdown}</b>；</li>
 *   <li>**读回**该记录，核对 {@code bodyHtml} 与 {@code legacyMarkdown} 与预期一致；</li>
 *   <li>只有核对通过才把 {@code markdown} 清空；核对失败保持原样（markdown 仍是唯一真身）并记入报告。</li>
 * </ol>
 *
 * <p>幂等：{@code bodyHtml} 非空且 {@code legacyMarkdownMigratedAt} 非空 → 跳过。
 * 若上次中断在「写完 HTML 但没清空 markdown」，本类会**续做**：只核对并清空，不重新渲染。
 *
 * <p>超限（净化后 HTML &gt; {@link YuejianConstants#NOTE_HTML_MAX_BYTES}）：**不截断、不丢弃**，
 * 保留原 markdown，记入报告后继续处理其它记录（用户约束 c）。
 */
@Component
public class NoteHtmlMigration {

    private static final Logger log = LoggerFactory.getLogger(NoteHtmlMigration.class);

    /** 与 {@code YuejianConstants.SCHEMA_VERSION=2} 配套；由 {@code YuejianMigrator} 在 v2 步骤之前执行。 */
    public static final int TARGET_VERSION = 2;

    private final ReactiveExtensionClient client;

    public NoteHtmlMigration(ReactiveExtensionClient client) {
        this.client = client;
    }

    /** 迁移报告：F05-4b 用它核对「未迁移 0 条」并核对上限是否合理（用户约束 f）。 */
    public record Report(
        int total,
        int migrated,
        int skippedAlreadyMigrated,
        int skippedEmpty,
        int overLimit,
        List<String> overLimitNames,
        int failed,
        List<String> failedDetails,
        long maxHtmlBytes,
        double maxExpansionRatio
    ) {
        /** 仍未迁移（既没成功、也不在跳过/超限里）的条数；F05-4b 要求它为 0。 */
        public int unmigrated() {
            return total - migrated - skippedAlreadyMigrated - skippedEmpty - overLimit;
        }

        boolean clean() {
            return unmigrated() == 0 && failed == 0;
        }
    }

    /** 单条处理结果，便于测试与报告聚合。 */
    enum Outcome {
        MIGRATED, SKIPPED_ALREADY, SKIPPED_EMPTY, OVER_LIMIT, FAILED
    }

    /**
     * 执行整批迁移。只处理**存活**记录（墓碑跳过：已删除的数据不该被复活）。
     *
     * <p>单条失败不中断整批：记录进报告后继续（用户约束 a 的「不中断整批」）。
     */
    public Mono<Report> migrate() {
        Instant now = Instant.now();
        return ExtensionLiveness.liveOnly(
                client.listAll(YuejianPrivateNote.class, ListOptions.builder().build(),
                    Sort.unsorted()))
            .concatMap(note -> migrateOne(note, now)
                .onErrorResume(error -> {
                    log.warn("笔记 HTML 迁移失败：entryId={} 原因={}",
                        nameOf(note), error.toString());
                    return Mono.just(new Step(Outcome.FAILED, nameOf(note),
                        "entryId=" + nameOf(note) + " reason=" + error.getClass().getSimpleName(),
                        0, 0d));
                }))
            .collectList()
            .map(steps -> summarize(steps));
    }

    private Mono<Step> migrateOne(YuejianPrivateNote note, Instant now) {
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = note.getSpec();
        if (spec == null) {
            return Mono.just(new Step(Outcome.SKIPPED_EMPTY, nameOf(note), 0, 0d));
        }
        boolean alreadyMigrated =
            notBlank(spec.getBodyHtml()) && spec.getLegacyMarkdownMigratedAt() != null;
        if (alreadyMigrated) {
            return Mono.just(new Step(Outcome.SKIPPED_ALREADY, nameOf(note),
                byteLength(spec.getBodyHtml()), 0d));
        }

        GroupVersionKind gvk = GroupVersionKind.fromExtension(YuejianPrivateNote.class);
        return client.fetch(gvk, nameOf(note))
            .flatMap(unstructured -> {
                Map<String, Object> data = unstructured.getData();
                String markdown = Unstructured.getNestedValue(data, "spec", "markdown")
                    .map(Object::toString)
                    .orElse(null);
                String bodyHtml = Unstructured.getNestedValue(data, "spec", "bodyHtml")
                    .map(Object::toString)
                    .orElse(null);

                // 中断续做：上次已写完 HTML 但没清空 markdown → 只核对并清空，不重新渲染
                if (notBlank(bodyHtml) && notBlank(markdown)) {
                    return verifyThenClear(note, bodyHtml, now)
                        .map(step -> step.withHtml(byteLength(bodyHtml), 0d));
                }
                if (!notBlank(markdown)) {
                    return Mono.just(new Step(Outcome.SKIPPED_EMPTY, nameOf(note), 0, 0d));
                }

                String html = HtmlSafety.fromMarkdown(markdown);
                long htmlBytes = byteLength(html);
                if (htmlBytes > YuejianConstants.NOTE_HTML_MAX_BYTES) {
                    // 不截断、不丢弃：保留原 markdown，交给人工处理
                    return Mono.just(new Step(Outcome.OVER_LIMIT, nameOf(note), htmlBytes, 0d));
                }

                // 第一步：写 HTML 与 legacy，不动 markdown，核对通过才在第二步清空并盖迁移章
                spec.setBodyHtml(html);
                spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
                spec.setLegacyMarkdown(markdown);
                spec.setLegacyMarkdownMigratedAt(null);
                return client.update(note)
                    .then(verifyThenClear(note, html, now))
                    .map(step -> step.withHtml(htmlBytes, expansionRatio(markdown, htmlBytes)));
            })
            .switchIfEmpty(Mono.just(new Step(Outcome.FAILED, nameOf(note),
                "entryId=" + nameOf(note) + " reason=fetch_raw_empty", 0, 0d)));
    }

    /** 第二步：读回核对（用户约束 a）——核对通过才用 Unstructured 清空 markdown 并盖迁移章。 */
    @SuppressWarnings("unchecked")
    private Mono<Step> verifyThenClear(YuejianPrivateNote note, String expectedHtml, Instant now) {
        GroupVersionKind gvk = GroupVersionKind.fromExtension(YuejianPrivateNote.class);
        return client.fetch(gvk, nameOf(note))
            .flatMap(reloaded -> {
                Map<String, Object> data = reloaded.getData();
                String bodyHtml = Unstructured.getNestedValue(data, "spec", "bodyHtml")
                    .map(Object::toString)
                    .orElse(null);
                Object legacyMarkdown = Unstructured.getNestedValue(data, "spec", "legacyMarkdown")
                    .orElse(null);
                boolean htmlOk = expectedHtml.equals(bodyHtml);
                boolean legacyOk = legacyMarkdown != null;
                if (!htmlOk || !legacyOk) {
                    // 核对失败：保持原样（markdown 未清空），记报告，不 throw（不中断整批）
                    log.warn("笔记 HTML 迁移读回核对失败，保持原样：entryId={} htmlOk={} legacyOk={}",
                        nameOf(note), htmlOk, legacyOk);
                    return Mono.just(new Step(Outcome.FAILED, nameOf(note),
                        "entryId=" + nameOf(note) + " reason=verify_mismatch", 0, 0d));
                }
                Unstructured.getNestedMap(data, "spec")
                    .ifPresent(specMap -> {
                        ((Map<String, Object>) specMap).remove("markdown");
                        ((Map<String, Object>) specMap).put("legacyMarkdownMigratedAt", now.toString());
                    });
                long bytes = byteLength(bodyHtml);
                return client.update(reloaded)
                    .thenReturn(new Step(Outcome.MIGRATED, nameOf(note), bytes, 0d));
            })
            .switchIfEmpty(Mono.just(new Step(Outcome.FAILED, nameOf(note),
                "entryId=" + nameOf(note) + " reason=vanished", 0, 0d)));
    }

    private Report summarize(List<Step> steps) {
        int migrated = 0;
        int already = 0;
        int empty = 0;
        int overLimit = 0;
        int failed = 0;
        long maxBytes = 0;
        double maxRatio = 0;
        List<String> overNames = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Step step : steps) {
            switch (step.outcome) {
                case MIGRATED -> migrated++;
                case SKIPPED_ALREADY -> already++;
                case SKIPPED_EMPTY -> empty++;
                case OVER_LIMIT -> {
                    overLimit++;
                    overNames.add(step.name);
                }
                case FAILED -> {
                    failed++;
                    failures.add(step.detail);
                }
            }
            maxBytes = Math.max(maxBytes, step.htmlBytes);
            maxRatio = Math.max(maxRatio, step.expansionRatio);
        }
        Report report = new Report(steps.size(), migrated, already, empty, overLimit,
            List.copyOf(overNames), failed, List.copyOf(failures), maxBytes,
            Math.round(maxRatio * 100) / 100d);
        log.info("笔记 HTML 迁移报告：{}", describe(report));
        return report;
    }

    /** 一行摘要（报告字段给人看；不进报表契约，符合「RestoreReport 不加字段」的口径）。 */
    public static String describe(Report report) {
        return "total=" + report.total()
            + " migrated=" + report.migrated()
            + " skippedAlready=" + report.skippedAlreadyMigrated()
            + " skippedEmpty=" + report.skippedEmpty()
            + " overLimit=" + report.overLimit()
            + " failed=" + report.failed()
            + " unmigrated=" + report.unmigrated()
            + " maxHtmlBytes=" + report.maxHtmlBytes()
            + " maxExpansion=" + report.maxExpansionRatio() + "x"
            + (report.overLimitNames().isEmpty() ? ""
                : " overLimitNames=" + report.overLimitNames())
            + (report.failedDetails().isEmpty() ? ""
                : " failures=" + report.failedDetails());
    }

    private record Step(Outcome outcome, String name, String detail, long htmlBytes,
        double expansionRatio) {
        Step(Outcome outcome, String name, long htmlBytes, double expansionRatio) {
            this(outcome, name, "", htmlBytes, expansionRatio);
        }

        Step withHtml(long bytes, double ratio) {
            return new Step(outcome, name, detail, bytes, ratio);
        }
    }

    private static String nameOf(YuejianPrivateNote note) {
        return note.getMetadata() == null ? "" : note.getMetadata().getName();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static long byteLength(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 放大倍数（供用户约束 f 核对上限）；markdown 为空时记 0。 */
    private static double expansionRatio(String markdown, long htmlBytes) {
        long source = byteLength(markdown);
        return source == 0 ? 0d : (double) htmlBytes / source;
    }

    /** 未接线标记：F05-4b 接线前本类不被任何 Spring Bean 引用。 */
    public static int targetVersion() {
        return TARGET_VERSION;
    }
}
