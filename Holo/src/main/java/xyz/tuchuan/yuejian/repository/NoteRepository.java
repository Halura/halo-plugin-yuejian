package xyz.tuchuan.yuejian.repository;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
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

    private final ReactiveExtensionClient client;

    public NoteRepository(ReactiveExtensionClient client) {
        this.client = client;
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
        // 写前读必须看见墓碑：改成过滤读会在墓碑上走 create 分支而撞 409（方案 T3 明确要求）。
        return fetchIncludingDeleted(entryId)
            .flatMap(existing -> {
                if (existing.getSpec() != null
                    && !ownerUsername.equals(existing.getSpec().getOwnerUsername())) {
                    return Mono.error(YuejianApiException.ownerRequired("笔记不属于当前主人"));
                }
                if (expectedRevision == null || expectedRevision.isBlank()) {
                    return Mono.error(YuejianApiException.versionConflict(
                        "笔记已存在，更新必须携带 expectedRevision"));
                }
                Revisions.requireMatches(expectedRevision, existing.getMetadata().getVersion());
                YuejianPrivateNote.YuejianPrivateNoteSpec spec = existing.getSpec();
                spec.setTitle(title);
                spec.setMarkdown(markdown);
                spec.setUpdatedAt(Instant.now());
                return client.update(existing).onErrorMap(Retries::isConflict,
                    error -> YuejianApiException.versionConflict("笔记已被其他请求更新，请重新读取"));
            })
            .switchIfEmpty(Mono.defer(() -> {
                if (expectedRevision != null && !expectedRevision.isBlank()) {
                    return Mono.error(YuejianApiException.versionConflict(
                        "笔记不存在，不能按版本更新"));
                }
                YuejianPrivateNote note = newNote(entryId, ownerUsername);
                note.getSpec().setTitle(title);
                note.getSpec().setMarkdown(markdown);
                note.getSpec().setUpdatedAt(Instant.now());
                return client.create(note).onErrorMap(Retries::isConflict,
                    error -> YuejianApiException.versionConflict("笔记已由其他请求创建，请重新读取"));
            }));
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

    private void validateBody(String title, String markdown) {
        if (title != null) {
            Validations.require(title.codePointCount(0, title.length()) <= YuejianConstants.NOTE_TITLE_MAX,
                "title 超过 Unicode 字符上限 " + YuejianConstants.NOTE_TITLE_MAX);
        }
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
