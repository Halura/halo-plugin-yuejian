package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 公开发布记录。
 *
 * <p>metadata.name = {@code p-<sha256(kind:sourceRef)>}。这里只保存
 * <strong>白名单快照</strong>：不含上游原始响应、认证头、HTML、私人笔记正文。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianPublication.KIND,
    plural = YuejianPublication.PLURAL,
    singular = "yuejianpublication"
)
public class YuejianPublication extends AbstractExtension {

    public static final String KIND = "YuejianPublication";
    public static final String PLURAL = "yuejianpublications";

    public static final String KIND_BOOK = "BOOK";
    public static final String KIND_ANNOTATION = "ANNOTATION";
    public static final String KIND_STATS = "STATS";

    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_WITHDRAWN = "WITHDRAWN";
    public static final String STATUS_SUSPENDED = "SUSPENDED";

    private YuejianPublicationSpec spec;

    public YuejianPublicationSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianPublicationSpec spec) {
        this.spec = spec;
    }

    /** 发布字段。 */
    public static class YuejianPublicationSpec {

        /** BOOK / ANNOTATION / STATS。 */
        private String kind;

        /** 唯一来源引用：书目用 entryId，想法用 annotationId，统计用 periodKey。 */
        private String sourceRef;

        /** ANNOTATION 发布时指向所属书目。 */
        private String entryId;

        /** ANNOTATION 发布时指向父发布（BOOK）的 name。 */
        private String parentBookPublicationId;

        /** PUBLISHED / WITHDRAWN / SUSPENDED。 */
        private String status;

        /** 白名单快照，见 {@link PublicationSnapshot}。 */
        private PublicationSnapshot snapshot;

        /** 快照来源内容哈希，用于判断是否需要更新。 */
        private String sourceHash;

        private Instant publishedAt;

        private Instant updatedAt;

        /** SUSPENDED 时的原因文本（不含私人内容）。 */
        private String suspendReason;

        public String getKind() {
            return kind;
        }

        public void setKind(String kind) {
            this.kind = kind;
        }

        public String getSourceRef() {
            return sourceRef;
        }

        public void setSourceRef(String sourceRef) {
            this.sourceRef = sourceRef;
        }

        public String getEntryId() {
            return entryId;
        }

        public void setEntryId(String entryId) {
            this.entryId = entryId;
        }

        public String getParentBookPublicationId() {
            return parentBookPublicationId;
        }

        public void setParentBookPublicationId(String parentBookPublicationId) {
            this.parentBookPublicationId = parentBookPublicationId;
        }

        public String getStatus() {
            return status;
        }

        public void setStatus(String status) {
            this.status = status;
        }

        public PublicationSnapshot getSnapshot() {
            return snapshot;
        }

        public void setSnapshot(PublicationSnapshot snapshot) {
            this.snapshot = snapshot;
        }

        public String getSourceHash() {
            return sourceHash;
        }

        public void setSourceHash(String sourceHash) {
            this.sourceHash = sourceHash;
        }

        public Instant getPublishedAt() {
            return publishedAt;
        }

        public void setPublishedAt(Instant publishedAt) {
            this.publishedAt = publishedAt;
        }

        public Instant getUpdatedAt() {
            return updatedAt;
        }

        public void setUpdatedAt(Instant updatedAt) {
            this.updatedAt = updatedAt;
        }

        public String getSuspendReason() {
            return suspendReason;
        }

        public void setSuspendReason(String suspendReason) {
            this.suspendReason = suspendReason;
        }
    }

    /**
     * 公开可见字段的白名单快照。
     *
     * <p>按发布 kind 只填其中一部分字段，其余保持 null；实现方（书/想法/统计发布）
     * 必须逐字段赋值，禁止把模型对象直接塞进来。字段清单与 docs/data-model.md 一一对应。
     */
    public static class PublicationSnapshot {

        // ---- BOOK ----
        private String entryId;
        private String title;
        private Instant sourceFetchedAt;
        private String author;
        private String coverUrl;
        private String category;
        private Integer progressPercent;
        private String readingState;
        private Instant readUpdatedAt;
        private String intro;
        private String publisher;
        private String isbn;
        private Integer rating;

        // ---- ANNOTATION ----
        private String sourceKind;
        private String text;
        private String abstractText;
        private String chapterTitle;
        private Instant sourceCreatedAt;
        private Integer highlightCount;
        private Integer thoughtCount;

        // ---- STATS ----
        private String mode;
        private String periodKey;
        private Instant periodStart;
        private Instant periodEnd;
        private Long totalReadSeconds;
        private Integer readDays;
        private Long dayAverageReadSeconds;

        public String getEntryId() {
            return entryId;
        }

        public void setEntryId(String entryId) {
            this.entryId = entryId;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public Instant getSourceFetchedAt() {
            return sourceFetchedAt;
        }

        public void setSourceFetchedAt(Instant sourceFetchedAt) {
            this.sourceFetchedAt = sourceFetchedAt;
        }

        public String getAuthor() {
            return author;
        }

        public void setAuthor(String author) {
            this.author = author;
        }

        public String getCoverUrl() {
            return coverUrl;
        }

        public void setCoverUrl(String coverUrl) {
            this.coverUrl = coverUrl;
        }

        public String getCategory() {
            return category;
        }

        public void setCategory(String category) {
            this.category = category;
        }

        public Integer getProgressPercent() {
            return progressPercent;
        }

        public void setProgressPercent(Integer progressPercent) {
            this.progressPercent = progressPercent;
        }

        public String getReadingState() {
            return readingState;
        }

        public void setReadingState(String readingState) {
            this.readingState = readingState;
        }

        public Instant getReadUpdatedAt() {
            return readUpdatedAt;
        }

        public void setReadUpdatedAt(Instant readUpdatedAt) {
            this.readUpdatedAt = readUpdatedAt;
        }

        public String getIntro() {
            return intro;
        }

        public void setIntro(String intro) {
            this.intro = intro;
        }

        public String getPublisher() {
            return publisher;
        }

        public void setPublisher(String publisher) {
            this.publisher = publisher;
        }

        public String getIsbn() {
            return isbn;
        }

        public void setIsbn(String isbn) {
            this.isbn = isbn;
        }

        public Integer getRating() {
            return rating;
        }

        public void setRating(Integer rating) {
            this.rating = rating;
        }

        public String getSourceKind() {
            return sourceKind;
        }

        public void setSourceKind(String sourceKind) {
            this.sourceKind = sourceKind;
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

        public String getChapterTitle() {
            return chapterTitle;
        }

        public void setChapterTitle(String chapterTitle) {
            this.chapterTitle = chapterTitle;
        }

        public Instant getSourceCreatedAt() {
            return sourceCreatedAt;
        }

        public void setSourceCreatedAt(Instant sourceCreatedAt) {
            this.sourceCreatedAt = sourceCreatedAt;
        }

        public Integer getHighlightCount() {
            return highlightCount;
        }

        public void setHighlightCount(Integer highlightCount) {
            this.highlightCount = highlightCount;
        }

        public Integer getThoughtCount() {
            return thoughtCount;
        }

        public void setThoughtCount(Integer thoughtCount) {
            this.thoughtCount = thoughtCount;
        }

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getPeriodKey() {
            return periodKey;
        }

        public void setPeriodKey(String periodKey) {
            this.periodKey = periodKey;
        }

        public Instant getPeriodStart() {
            return periodStart;
        }

        public void setPeriodStart(Instant periodStart) {
            this.periodStart = periodStart;
        }

        public Instant getPeriodEnd() {
            return periodEnd;
        }

        public void setPeriodEnd(Instant periodEnd) {
            this.periodEnd = periodEnd;
        }

        public Long getTotalReadSeconds() {
            return totalReadSeconds;
        }

        public void setTotalReadSeconds(Long totalReadSeconds) {
            this.totalReadSeconds = totalReadSeconds;
        }

        public Integer getReadDays() {
            return readDays;
        }

        public void setReadDays(Integer readDays) {
            this.readDays = readDays;
        }

        public Long getDayAverageReadSeconds() {
            return dayAverageReadSeconds;
        }

        public void setDayAverageReadSeconds(Long dayAverageReadSeconds) {
            this.dayAverageReadSeconds = dayAverageReadSeconds;
        }
    }
}
