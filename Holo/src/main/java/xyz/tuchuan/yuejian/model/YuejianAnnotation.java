package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 划线/想法条目。
 *
 * <p>metadata.name = {@code a-<sha256(sourceKind:entryId:sourceId)>}，
 * 见 {@link xyz.tuchuan.yuejian.support.StableIds#annotationId(String, String, String)}。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianAnnotation.KIND,
    plural = YuejianAnnotation.PLURAL,
    singular = "yuejianannotation"
)
public class YuejianAnnotation extends AbstractExtension {

    public static final String KIND = "YuejianAnnotation";
    public static final String PLURAL = "yuejianannotations";

    /** HIGHLIGHT：划线。 */
    public static final String SOURCE_KIND_HIGHLIGHT = "HIGHLIGHT";

    /** THOUGHT：想法。 */
    public static final String SOURCE_KIND_THOUGHT = "THOUGHT";

    private YuejianAnnotationSpec spec;

    public YuejianAnnotationSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianAnnotationSpec spec) {
        this.spec = spec;
    }

    /** 划线/想法字段。 */
    public static class YuejianAnnotationSpec {

        /** 所属书目 ID。 */
        private String entryId;

        /** HIGHLIGHT / THOUGHT。 */
        private String sourceKind;

        /** 上游条目 ID（同一条目内唯一）。 */
        private String sourceId;

        /** 正文，≤64KiB。 */
        private String text;

        /** 想法内容（划线条目可为空），≤64KiB。 */
        private String abstractText;

        /** 章节 ID。 */
        private String chapterUid;

        /** 章节标题。 */
        private String chapterTitle;

        /** 位置范围（上游返回的形如 "123-145" 的字符串，不解析、不展示为数字）。 */
        private String range;

        /** 上游创建时间。 */
        private Instant createdAt;

        /** 内容哈希，用于判断上游是否变更。 */
        private String sourceHash;

        /** 最近一次看到该条目的同步批次。 */
        private String lastSeenRun;

        /** 本次同步上游是否仍然存在；false 表示已在上游删除。 */
        private Boolean sourcePresent;

        public String getEntryId() {
            return entryId;
        }

        public void setEntryId(String entryId) {
            this.entryId = entryId;
        }

        public String getSourceKind() {
            return sourceKind;
        }

        public void setSourceKind(String sourceKind) {
            this.sourceKind = sourceKind;
        }

        public String getSourceId() {
            return sourceId;
        }

        public void setSourceId(String sourceId) {
            this.sourceId = sourceId;
        }

        public String getText() {
            return text;
        }

        public void setText(String text) {
            this.text = text;
        }

        public String getAbstractText() {
            return abstractText;
        }

        public void setAbstractText(String abstractText) {
            this.abstractText = abstractText;
        }

        public String getChapterUid() {
            return chapterUid;
        }

        public void setChapterUid(String chapterUid) {
            this.chapterUid = chapterUid;
        }

        public String getChapterTitle() {
            return chapterTitle;
        }

        public void setChapterTitle(String chapterTitle) {
            this.chapterTitle = chapterTitle;
        }

        public String getRange() {
            return range;
        }

        public void setRange(String range) {
            this.range = range;
        }

        public Instant getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(Instant createdAt) {
            this.createdAt = createdAt;
        }

        public String getSourceHash() {
            return sourceHash;
        }

        public void setSourceHash(String sourceHash) {
            this.sourceHash = sourceHash;
        }

        public String getLastSeenRun() {
            return lastSeenRun;
        }

        public void setLastSeenRun(String lastSeenRun) {
            this.lastSeenRun = lastSeenRun;
        }

        public Boolean getSourcePresent() {
            return sourcePresent;
        }

        public void setSourcePresent(Boolean sourcePresent) {
            this.sourcePresent = sourcePresent;
        }
    }
}
