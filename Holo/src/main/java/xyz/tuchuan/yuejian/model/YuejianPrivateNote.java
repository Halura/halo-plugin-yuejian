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

    /** 正文格式：HTML（F05 之后唯一真身格式；本批不引入其它取值）。 */
    public static final String BODY_FORMAT_HTML = "HTML";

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

        /**
         * 迁移前的 Markdown 源（过渡字段，JSON 键保持 {@code markdown}）。
         *
         * <p>F05（DEC-030 / CCP-F05-01）把正文真身改为 HTML 后，本字段只用于两件事：
         * 迁移时读取旧内容、回滚时取回原文。**F05-4 迁移会把内容搬到
         * {@link #legacyMarkdown} 并清空本字段，F05-5 删除本字段**。
         * 之所以不在本步直接换 JSON 键：已落库记录的键是 {@code markdown}，
         * 先改键会让迁移读不到旧正文（数据丢失风险），换键必须与迁移同一 commit。
         */
        private String markdown;

        /**
         * HTML 正文（**唯一真身**，Q1=C）。
         *
         * <p>由 Console 富文本编辑器产生，保存前必须过 HTML 白名单净化（F05-3）。
         * 上限见 {@code YuejianConstants.NOTE_HTML_MAX_BYTES}（512 KiB，4× Markdown 上限，
         * 理由：HTML 标签与内联样式会把正文放大约 1.2–3 倍，留余量后仍能约束单条体积）。
         */
        private String bodyHtml;

        /** 正文字段格式；本批恒为 {@link #BODY_FORMAT_HTML}（为将来格式演进留位，不引入其它取值）。 */
        private String bodyFormat;

        /**
         * 迁移冻结下来的 Markdown（**只读回滚字段**，Q1=C）。
         *
         * <p>F05-4 迁移时写入一次，此后不再更新。**任何读取与导出接口都不得把它当当前内容返回**
         * （用户要求 ④）；只有备份导出必须包含它，否则回滚没有原文。
         */
        private String legacyMarkdown;

        /** 迁移发生时间（RFC3339）；未迁移的记录为 {@code null}。 */
        private Instant legacyMarkdownMigratedAt;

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

        public String getBodyHtml() {
            return bodyHtml;
        }

        public void setBodyHtml(String bodyHtml) {
            this.bodyHtml = bodyHtml;
        }

        public String getBodyFormat() {
            return bodyFormat;
        }

        public void setBodyFormat(String bodyFormat) {
            this.bodyFormat = bodyFormat;
        }

        public String getLegacyMarkdown() {
            return legacyMarkdown;
        }

        public void setLegacyMarkdown(String legacyMarkdown) {
            this.legacyMarkdown = legacyMarkdown;
        }

        public Instant getLegacyMarkdownMigratedAt() {
            return legacyMarkdownMigratedAt;
        }

        public void setLegacyMarkdownMigratedAt(Instant legacyMarkdownMigratedAt) {
            this.legacyMarkdownMigratedAt = legacyMarkdownMigratedAt;
        }

        public Instant getUpdatedAt() {
            return updatedAt;
        }

        public void setUpdatedAt(Instant updatedAt) {
            this.updatedAt = updatedAt;
        }
    }
}
