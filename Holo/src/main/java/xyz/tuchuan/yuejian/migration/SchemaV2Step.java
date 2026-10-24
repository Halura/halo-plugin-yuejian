package xyz.tuchuan.yuejian.migration;

import org.springframework.stereotype.Component;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianState;

/**
 * v2：笔记正文改为 HTML（F05-4b）。
 *
 * <p>本步骤**只负责把 {@code schemaVersion} 推到 2**——真正的内容搬移由
 * {@code NoteHtmlMigration} 在应用本步骤**之前**完成（见 {@code YuejianMigrator#runPendingSteps}）。
 * 顺序这样安排是为了让「版本=2」这个事实本身可信：数据迁移没跑完或核对不通过时，
 * 版本会停在 1、状态置 FAILED，重启会重试，而不是带着半迁移的数据往前跑。
 *
 * <p>契约兼容性：{@link MigrationStep#applyTo} 只做增量，本步骤不改任何字段（幂等、零副作用）。
 */
@Component
public class SchemaV2Step implements MigrationStep {

    @Override
    public int targetVersion() {
        return YuejianConstants.SCHEMA_VERSION;
    }

    @Override
    public String description() {
        return "v2：笔记正文改 HTML（数据迁移由 NoteHtmlMigration 在前置阶段完成）";
    }

    @Override
    public void applyTo(YuejianState.YuejianStateSpec spec) {
        // 无状态字段变化：v2 的全部工作在数据迁移阶段完成
    }
}
