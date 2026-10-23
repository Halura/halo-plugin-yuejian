package xyz.tuchuan.yuejian.repository;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.index.query.Condition;
import run.halo.app.extension.index.query.Queries;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/** 发布记录：内容条件写不做冲突重试，底层乐观锁失败交回用户。 */
@Component
public class PublicationRepository {

    /** 与 {@code ModelSchemes} 里登记的索引字段名一致（{@code spec.kind} / {@code spec.status}）。 */
    private static final String FIELD_KIND = "spec.kind";
    private static final String FIELD_STATUS = "spec.status";

    private final ReactiveExtensionClient client;

    public PublicationRepository(ReactiveExtensionClient client) {
        this.client = client;
    }

    /** 读路径：墓碑（deletionTimestamp 非空）当作不存在。 */
    public Mono<YuejianPublication> fetch(String id) {
        return ExtensionLiveness.liveOnly(client.fetch(YuejianPublication.class, id));
    }

    /** 写前读：保留墓碑（发布创建/更新/撤回靠它判断"已存在"与版本）。 */
    public Mono<YuejianPublication> fetchIncludingDeleted(String id) {
        return client.fetch(YuejianPublication.class, id);
    }

    /** 读路径：列表过滤墓碑。 */
    public Flux<YuejianPublication> listAll() {
        return ExtensionLiveness.liveOnly(
            client.listAll(YuejianPublication.class, ListOptions.builder().build(), Sort.unsorted()));
    }

    /**
     * 按 {@code spec.kind} / {@code spec.status} 在数据库层过滤的列表。
     *
     * <p>两个字段都在 {@code ModelSchemes} 里声明了索引，而 Halo 的
     * {@code listAll(type, options, sort)} 会走 {@code IndexEngine.retrieveAll}
     * （与 {@code listBy} 同一条路径），所以这里的过滤真正发生在读库之前，
     * 不会把全部发布记录先读进内存再丢弃。传 {@code null} 表示该条件不参与过滤；
     * 两个都为 {@code null} 时与 {@link #listAll()} 等价。
     */
    public Flux<YuejianPublication> listFiltered(String kind, String status) {
        ListOptions.ListOptionsBuilder builder = ListOptions.builder();
        if (kind != null) {
            builder.fieldQuery(Queries.equal(FIELD_KIND, kind));
        }
        if (status != null) {
            Condition condition = Queries.equal(FIELD_STATUS, status);
            if (kind != null) {
                builder.andQuery(condition);
            } else {
                builder.fieldQuery(condition);
            }
        }
        return ExtensionLiveness.liveOnly(
            client.listAll(YuejianPublication.class, builder.build(), Sort.unsorted()));
    }

    public Mono<YuejianPublication> create(YuejianPublication item) {
        return client.create(item).onErrorMap(Retries::isConflict,
            error -> YuejianApiException.versionConflict("发布记录已经存在，请重新读取"));
    }

    public Mono<YuejianPublication> update(YuejianPublication item) {
        return client.update(item).onErrorMap(Retries::isConflict,
            error -> YuejianApiException.versionConflict("发布记录已被其它请求更新，请重新读取"));
    }
}
