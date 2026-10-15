package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 私人笔记（永不公开）。
 *
 * <p>metadata.name = entryId（与书目一一对应，一条目最多一条笔记），
 * 因此 66 字符名称是常态，需要真实实例验证创建/按名读取/重启后读取。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianPrivateNote.KIND,
    plural = YuejianPrivateNote.PLURAL,
    singular = "yuejianprivatenote"
)
public class YuejianPrivateNote extends AbstractExtension {

    public static final String KIND = "YuejianPrivateNote";
    public static final String PLURAL = "yuejianprivatenotes";

    private YuejianPrivateNoteSpec spec;

    public YuejianPrivateNoteSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianPrivateNoteSpec spec) {
        this.spec = spec;
    }

    /** 私人笔记字段。正文按不可信 Markdown 处理，渲染端必须禁 HTML。 */
    public static class YuejianPrivateNoteSpec {

        /** 所属书目 ID。 */
        private String entryId;

        /** 笔记归属的 Halo 用户名；由服务端写入，不接受客户端提交。 */
        private String ownerUsername;

        /** 标题，≤120 字符。 */
        private String title;

        /** Markdown 正文，≤128KiB。 */
        private String markdown;

        /** 最近一次修改时间。 */
        private Instant updatedAt;

        public String getEntryId() {
            return entryId;
        }

        public void setEntryId(String entryId) {
            this.entryId = entryId;
        }

        public String getOwnerUsername() {
            return ownerUsername;
        }

        public void setOwnerUsername(String ownerUsername) {
            this.ownerUsername = ownerUsername;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getMarkdown() {
            return markdown;
        }

        public void setMarkdown(String markdown) {
            this.markdown = markdown;
        }

        public Instant getUpdatedAt() {
            return updatedAt;
        }

        public void setUpdatedAt(Instant updatedAt) {
            this.updatedAt = updatedAt;
        }
    }
}
