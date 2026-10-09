package xyz.tuchuan.yuejian.repository;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/** 发布记录：内容条件写不做冲突重试，底层乐观锁失败交回用户。 */
@Component
public class PublicationRepository {
    private final ReactiveExtensionClient client;

    public PublicationRepository(ReactiveExtensionClient client) {
        this.client = client;
    }

    public Mono<YuejianPublication> fetch(String id) {
        return client.fetch(YuejianPublication.class, id);
    }

    public Flux<YuejianPublication> listAll() {
        return client.listAll(YuejianPublication.class, ListOptions.builder().build(), Sort.unsorted());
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
