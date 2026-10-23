package xyz.tuchuan.yuejian.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;

/**
 * T3：墓碑可见性判定的单一入口（{@link ExtensionLiveness}）。
 *
 * <p>Halo 的删除是软删除，{@code metadata.deletionTimestamp} 非空即"已删除"。
 */
class ExtensionLivenessTest {

    private static final Instant DELETED_AT = Instant.parse("2026-10-22T14:13:04Z");

    @Test
    @DisplayName("deletionTimestamp 为空才算存活；null 对象 / null metadata 一律不存活")
    void isLiveOnlyWithoutDeletionTimestamp() {
        assertThat(ExtensionLiveness.isLive(entry("live", null))).isTrue();
        assertThat(ExtensionLiveness.isLive(entry("tombstone", DELETED_AT))).isFalse();
        assertThat(ExtensionLiveness.isLive(null)).isFalse();

        YuejianEntry noMetadata = new YuejianEntry();
        assertThat(ExtensionLiveness.isLive(noMetadata)).isFalse();
    }

    @Test
    @DisplayName("Flux/Mono 过滤包装：墓碑被丢弃，存活对象原样通过")
    void liveOnlyFiltersTombstones() {
        var live = entry("live", null);
        var tombstone = entry("tombstone", DELETED_AT);

        assertThat(ExtensionLiveness.liveOnly(Flux.just(tombstone, live)).collectList().block())
            .containsExactly(live);
        assertThat(ExtensionLiveness.liveOnly(Mono.just(tombstone)).block()).isNull();
        assertThat(ExtensionLiveness.liveOnly(Mono.just(live)).block()).isSameAs(live);
        assertThat(ExtensionLiveness.liveOnly(Flux.<YuejianEntry>empty())
            .collectList().block()).isEmpty();
    }

    static YuejianEntry entry(String name, Instant deletionTimestamp) {
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        metadata.setDeletionTimestamp(deletionTimestamp);
        entry.setMetadata(metadata);
        entry.setSpec(new YuejianEntry.YuejianEntrySpec());
        return entry;
    }
}
