package xyz.tuchuan.yuejian.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;

class StatsRepositoryPublicationTest {
    @Test
    void keepsReferencedStatsEvenOutsideRollingWindow() {
        var client = mock(ReactiveExtensionClient.class);
        var publications = mock(PublicationRepository.class);
        var repository = new StatsRepository(client, publications, new TombstoneAwareWriter(client));
        var newest = stat("weekly:new", "2026-10-01T00:00:00Z");
        var retained = stat("weekly:old", "2026-09-01T00:00:00Z");
        var pruned = stat("weekly:older", "2026-08-01T00:00:00Z");
        when(client.listAll(org.mockito.ArgumentMatchers.eq(YuejianReadingStats.class),
            any(ListOptions.class), any(Sort.class))).thenReturn(Flux.just(newest, retained, pruned));
        var pub = new YuejianPublication();
        var spec = new YuejianPublication.YuejianPublicationSpec();
        spec.setKind(YuejianPublication.KIND_STATS);
        spec.setSourceRef("weekly:old");
        spec.setStatus(YuejianPublication.STATUS_WITHDRAWN);
        pub.setSpec(spec);
        when(publications.listAll()).thenReturn(Flux.just(pub));
        when(client.delete(pruned)).thenReturn(Mono.empty());
        assertThat(repository.pruneToKeep("weekly", 1).block()).isEqualTo(1);
        verify(client).delete(pruned);
        verify(client, never()).delete(retained);
    }

    @Test
    @DisplayName("T3：24 个存活 + 3 个墓碑 → 墓碑不参与计数、也不会被重复删除")
    void pruneIgnoresTombstonesWhenCounting() {
        var client = mock(ReactiveExtensionClient.class);
        var publications = mock(PublicationRepository.class);
        var repository = new StatsRepository(client, publications, new TombstoneAwareWriter(client));
        java.util.List<YuejianReadingStats> items = new java.util.ArrayList<>();
        for (int i = 0; i < 24; i++) {
            items.add(stat("weekly:live-" + i, "2026-10-%02dT00:00:00Z".formatted(i + 1)));
        }
        for (int i = 0; i < 3; i++) {
            var tombstone = stat("weekly:gone-" + i, "2026-09-%02dT00:00:00Z".formatted(i + 1));
            tombstone.getMetadata().setDeletionTimestamp(Instant.parse("2026-10-22T14:13:04Z"));
            items.add(tombstone);
        }
        when(client.listAll(org.mockito.ArgumentMatchers.eq(YuejianReadingStats.class),
            any(ListOptions.class), any(Sort.class))).thenReturn(Flux.fromIterable(items));
        when(publications.listAll()).thenReturn(Flux.empty());

        assertThat(repository.pruneToKeep("weekly", 24).block()).isZero();
        verify(client, never()).delete(any());
    }

    private static YuejianReadingStats stat(String key, String start) {
        var s = new YuejianReadingStats();
        var meta = new Metadata();
        meta.setName("s-" + key.replace(':', '-'));
        s.setMetadata(meta);
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode("weekly");
        spec.setPeriodKey(key);
        spec.setPeriodStart(Instant.parse(start));
        s.setSpec(spec);
        return s;
    }
}
