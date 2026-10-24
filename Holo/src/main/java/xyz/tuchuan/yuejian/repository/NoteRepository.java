package xyz.tuchuan.yuejian.repository;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import xyz.tuchuan.yuejian.support.Retries;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import org.springframework.data.domain.Sort;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.note.HtmlSafety;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.Revisions;
import xyz.tuchuan.yuejian.support.Validations;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * {@link YuejianPrivateNote} 仓库：一个条目最多一条私人笔记，metadata.name = entryId。
 *
 * <p>DEVELOPMENT_PLAN.md §4.2/§4.3/§5.3：
 * <ul>
 *   <li>私人笔记<strong>始终私密</strong>，绝不作为公开来源；owner 由会话写入，不接受请求传参；</li>
 *   <li>{@code expectedRevision=null} 表示"要求创建"：已存在则 409；</li>
 *   <li>版本冲突<strong>一律交给用户</strong>，禁止自动重试覆盖（因此这里不用 {@code Retries}）。</li>
 * </ul>
 */
@Component
public class NoteRepository {

    private static final Logger log = LoggerFactory.getLogger(NoteRepository.class);

    /** 墓碑未消失时的对外文案（不新增错误码，沿用 409 VERSION_CONFLICT + retryable）。 */
    public static final String TOMBSTONE_MESSAGE = "笔记正在删除，请稍后重试";

    private final ReactiveExtensionClient client;
    private final TombstoneAwareWriter writer;

    public NoteRepository(ReactiveExtensionClient client, TombstoneAwareWriter writer) {
        this.client = client;
        this.writer = writer;
    }

    /** 读路径：墓碑（deletionTimestamp 非空）当作不存在。 */
    public Mono<YuejianPrivateNote> fetch(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        return ExtensionLiveness.liveOnly(client.fetch(YuejianPrivateNote.class, entryId));
    }

    /** 写前读 / 删除前读：保留墓碑（put 与 delete 都靠它判断"创建还是更新"）。 */
    public Mono<YuejianPrivateNote> fetchIncludingDeleted(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        return client.fetch(YuejianPrivateNote.class, entryId);
    }

    /** 全量列出（私有数据集合小，列表端点在内存过滤/分页）；读路径，过滤墓碑。 */
    public Flux<YuejianPrivateNote> listAll() {
        return ExtensionLiveness.liveOnly(client.listAll(YuejianPrivateNote.class,
            ListOptions.builder().build(), Sort.unsorted()));
    }

    /**
     * 创建或更新私人笔记（服务端写 ownerUsername/updatedAt）。
     *
     * @param expectedRevision null 表示要求创建；非 null 必须与当前版本一致
     */
    public Mono<YuejianPrivateNote> put(String entryId, String ownerUsername, String title,
        String markdown, String expectedRevision) {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(ownerUsername, "ownerUsername");
        validateBody(title, markdown);
        // 写侧保护（T4）：存储层判定存活 / 不存在 / 墓碑。墓碑先 nudge 再短轮询，
        // 总等待不超过 3 秒；仍不消失就明确报错（409 retryable），绝不把笔记写到墓碑上、也不丢用户输入。
        return writer.upsert(YuejianPrivateNote.class, entryId,
                existing -> saveExisting(existing, ownerUsername, title, markdown,
                    expectedRevision),
                () -> {
                    if (expectedRevision != null && !expectedRevision.isBlank()) {
                        throw YuejianApiException.versionConflict("笔记不存在，不能按版本更新");
                    }
                    return newNoteWithBody(entryId, ownerUsername, title, markdown);
                },
                TombstoneAwareWriter.Policy.NOTE_SAVE)
            .flatMap(result -> unwrap(entryId, result));
    }

    /**
     * 保存 HTML 正文（F05-3 起可用的写入口，F05-5 由端点接线）。
     *
     * <p>与 {@link #put} 的差别只有正文形态：这里收 {@code bodyHtml}，**先过
     * {@link HtmlSafety#sanitize} 再落库**，并写入 {@code bodyFormat=HTML}；
     * 版本冲突、墓碑（409 retryable）、归属校验与超时口径全部与 {@code put} 共享同一套实现。
     *
     * <p>为什么不在这里动 {@code markdown}：迁移前的老记录仍以 {@code markdown} 为源，
     * 清空与改名由 F05-4 的迁移统一处理（CCP-F05-01 约束 a）。
     */
    public Mono<YuejianPrivateNote> putHtml(String entryId, String ownerUsername, String title,
        String bodyHtml, String expectedRevision) {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(ownerUsername, "ownerUsername");
        validateTitle(title);
        validateHtml(bodyHtml);
        // 唯一净化入口：无论调用方是否已经净化过，这里再净化一次（幂等），绝不把未净化内容写库
        String safeHtml = HtmlSafety.sanitize(bodyHtml);
        return writer.upsert(YuejianPrivateNote.class, entryId,
                existing -> saveExistingHtml(existing, ownerUsername, title, safeHtml,
                    expectedRevision),
                () -> {
                    if (expectedRevision != null && !expectedRevision.isBlank()) {
                        throw YuejianApiException.versionConflict("笔记不存在，不能按版本更新");
                    }
                    return newNoteWithHtml(entryId, ownerUsername, title, safeHtml);
                },
                TombstoneAwareWriter.Policy.NOTE_SAVE)
            .flatMap(result -> unwrap(entryId, result));
    }

    /** 墓碑跳过 → 409 VERSION_CONFLICT（retryable）；否则返回落库实体。两条写路径共用。 */
    private Mono<YuejianPrivateNote> unwrap(String entryId,
        TombstoneAwareWriter.Result<YuejianPrivateNote> result) {
        if (result.isSkipped()) {
            log.warn("笔记保存因墓碑未释放而跳过：entryId={} 原因={}", entryId,
                ((TombstoneAwareWriter.Result.Skipped<YuejianPrivateNote>) result).reason());
            return Mono.error(YuejianApiException.versionConflict(TOMBSTONE_MESSAGE));
        }
        return Mono.just(((TombstoneAwareWriter.Result.Written<YuejianPrivateNote>) result)
            .entity());
    }

    /** HTML 正文写入存活对象：归属 + 版本校验后只改正文与时间，不碰 markdown（迁移前源字段）。 */
    private Mono<YuejianPrivateNote> saveExistingHtml(YuejianPrivateNote existing,
        String ownerUsername, String title, String bodyHtml, String expectedRevision) {
        Mono<Void> guard = requireUpdatable(existing, ownerUsername, expectedRevision);
        if (guard != null) {
            return guard.then(Mono.empty());
        }
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = existing.getSpec();
        spec.setTitle(title);
        spec.setBodyHtml(bodyHtml);
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setUpdatedAt(Instant.now());
        return client.update(existing).onErrorMap(Retries::isConflict,
            error -> YuejianApiException.versionConflict("笔记已被其他请求更新，请重新读取"));
    }

    /** 按版本删除；版本不符 409。 */
    public Mono<YuejianPrivateNote> delete(String entryId, String expectedRevision) {
        Objects.requireNonNull(entryId, "entryId");
        return fetchIncludingDeleted(entryId)
            .switchIfEmpty(Mono.error(YuejianApiException.notFound("笔记不存在")))
            .flatMap(existing -> {
                Revisions.requireMatches(expectedRevision, existing.getMetadata().getVersion());
                return client.delete(existing).onErrorMap(Retries::isConflict,
                    error -> YuejianApiException.versionConflict("笔记已被其他请求修改，请重新读取"));
            });
    }

    /** 存活对象上的写入：归属校验 + 版本校验 + 写正文（原行为不变）。 */
    private Mono<YuejianPrivateNote> saveExisting(YuejianPrivateNote existing, String ownerUsername,
        String title, String markdown, String expectedRevision) {
        Mono<Void> guard = requireUpdatable(existing, ownerUsername, expectedRevision);
        if (guard != null) {
            return guard.then(Mono.empty());
        }
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = existing.getSpec();
        spec.setTitle(title);
        spec.setMarkdown(markdown);
        spec.setUpdatedAt(Instant.now());
        return client.update(existing).onErrorMap(Retries::isConflict,
            error -> YuejianApiException.versionConflict("笔记已被其他请求更新，请重新读取"));
    }

    private void validateTitle(String title) {
        if (title != null) {
            Validations.require(title.codePointCount(0, title.length()) <= YuejianConstants.NOTE_TITLE_MAX,
                "title 超过 Unicode 字符上限 " + YuejianConstants.NOTE_TITLE_MAX);
        }
    }

    /**
     * HTML 正文校验：非空 + 不超过 {@link YuejianConstants#NOTE_HTML_MAX_BYTES}，
     * 超限沿用 {@code 413 CONTENT_TOO_LARGE}（与 Markdown 上限同一错误码）。
     *
     * <p>注意上限按**净化后**的字节数算（调用方顺序：先 sanitize 再 validate），
     * 免得标签被剥光后反而误报超限。
     */
    private void validateHtml(String bodyHtml) {
        Validations.require(bodyHtml != null, "bodyHtml 不能为空");
        String safe = HtmlSafety.sanitize(bodyHtml);
        if (safe.getBytes(StandardCharsets.UTF_8).length
            > YuejianConstants.NOTE_HTML_MAX_BYTES) {
            throw new YuejianApiException(ApiErrorCode.CONTENT_TOO_LARGE,
                "笔记正文超过上限 " + YuejianConstants.NOTE_HTML_MAX_BYTES
                    + " 字节，请精简后重试");
        }
    }

    private void validateBody(String title, String markdown) {
        validateTitle(title);
        Validations.require(markdown != null, "markdown 不能为空");
        // F05-1：超限按 §5.5 返回 413 CONTENT_TOO_LARGE（"展示上限，不丢弃输入"），
        // 不是 400 VALIDATION_FAILED——400 会让前端把"内容太长"当格式错误。
        if (markdown.getBytes(StandardCharsets.UTF_8).length
            > YuejianConstants.NOTE_MARKDOWN_MAX_BYTES) {
            throw new YuejianApiException(ApiErrorCode.CONTENT_TOO_LARGE,
                "笔记正文超过上限 " + YuejianConstants.NOTE_MARKDOWN_MAX_BYTES
                    + " 字节，请精简后重试或导出草稿");
        }
    }

    /**
     * 写入前的公共守卫：归属校验 + 版本校验。返回 {@code null} 表示可以继续写；
     * 否则返回一个**已完成**的 error Mono（调用方自行 then）。
     */
    private Mono<Void> requireUpdatable(YuejianPrivateNote existing, String ownerUsername,
        String expectedRevision) {
        if (existing.getSpec() != null
            && !ownerUsername.equals(existing.getSpec().getOwnerUsername())) {
            return Mono.error(YuejianApiException.ownerRequired("笔记不属于当前主人"));
        }
        if (expectedRevision == null || expectedRevision.isBlank()) {
            return Mono.error(YuejianApiException.versionConflict(
                "笔记已存在，更新必须携带 expectedRevision"));
        }
        Revisions.requireMatches(expectedRevision, existing.getMetadata().getVersion());
        return null;
    }

    private YuejianPrivateNote newNoteWithHtml(String entryId, String ownerUsername, String title,
        String bodyHtml) {
        YuejianPrivateNote note = newNote(entryId, ownerUsername);
        note.getSpec().setTitle(title);
        note.getSpec().setBodyHtml(bodyHtml);
        note.getSpec().setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        note.getSpec().setUpdatedAt(Instant.now());
        return note;
    }

    private YuejianPrivateNote newNoteWithBody(String entryId, String ownerUsername, String title,
        String markdown) {
        YuejianPrivateNote note = newNote(entryId, ownerUsername);
        note.getSpec().setTitle(title);
        note.getSpec().setMarkdown(markdown);
        note.getSpec().setUpdatedAt(Instant.now());
        return note;
    }

    private YuejianPrivateNote newNote(String entryId, String ownerUsername) {
        YuejianPrivateNote note = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        note.setMetadata(metadata);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(entryId);
        spec.setOwnerUsername(ownerUsername);
        note.setSpec(spec);
        return note;
    }
}
