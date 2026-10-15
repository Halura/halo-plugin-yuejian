package xyz.tuchuan.yuejian.query;

import java.time.Instant;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianState;

/** 测试辅助：构造带 lastSuccessfulShelfAt 的 YuejianState。 */
final class ShelfQueryStateStub {

    private ShelfQueryStateStub() {
    }

    static YuejianState stateWith(Instant lastSuccessfulShelfAt) {
        YuejianState state = new YuejianState();
        YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
        spec.setLastSuccessfulShelfAt(lastSuccessfulShelfAt);
        state.setSpec(spec);
        Metadata metadata = new Metadata();
        metadata.setName("main");
        state.setMetadata(metadata);
        return state;
    }
}
