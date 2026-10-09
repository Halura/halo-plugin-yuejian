package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 书目/专辑/公众号条目（私有模型，永不整体公开）。
 *
 * <p>metadata.name = {@code e-<sha256(sourceType:sourceId)>}，由
 * {@link xyz.tuchuan.yuejian.support.StableIds#entryId(String, String)} 生成。
 *
 * <p>写入职责：{@code inShelf}/{@code sourceSecret}/{@code privacyCheckedAt} 只允许
 * 整架同步写入；其余字段由对应的单项同步负责，见 DEVELOPMENT_PLAN.md §4.1。
 * 客户端提交的 owner、sourceSecret、同步时间一律忽略。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianEntry.KIND,
    plural = YuejianEntry.PLURAL,
    singular = "yuejianentry"
)
public class YuejianEntry extends AbstractExtension {

    public static final String KIND = "YuejianEntry";
    public static final String PLURAL = "yuejianentries";

    private YuejianEntrySpec spec;

    public YuejianEntrySpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianEntrySpec spec) {
        this.spec = spec;
    }

    /** 书目字段。所有长度与取值约束在写入前校验。 */
    public static class YuejianEntrySpec {

        /** BOOK（电子书）/ ALBUM（有声书）/ MP（公众号）。 */
        private String sourceType;

        /** 上游条目标识；整架同步固定为 collection。 */
        private String sourceId;

        /** 标题，≤512 字符。 */
        private String title;

        /** 作者，≤512 字符。 */
        private String author;

        /** 封面地址（上游 URL，非本站托管）。 */
        private String coverUrl;

        /** 分类/标签文本。 */
        private String category;

        /** 是否在书架中；只有整架同步可以写。 */
        private Boolean inShelf;

        /** 是否私密（true=私密）；null 表示尚未判定，只有整架同步可以写。 */
        private Boolean sourceSecret;

        /** 私密判定时间；只有整架同步可以写。 */
        private Instant privacyCheckedAt;

        /** 最近阅读时间。 */
        private Instant readUpdatedAt;

        /** 阅读进度 0..100。 */
        private Integer progressPercent;

        /** 阅读状态文本（如 reading/finished），按上游取值白名单校验。 */
        private String readingState;

        /** 读完时间。 */
        private Instant finishTime;

        /** 上游"已读完"标记。 */
        private Boolean sourceFinishFlag;

        /** 简介，≤32KiB。 */
        private String intro;

        /** 出版社。 */
        private String publisher;

        /** ISBN。 */
        private String isbn;

        /** 评分 0..100。 */
        private Integer rating;

        /** 划线数（nullable，未取到则 null）。 */
        private Integer highlightCount;

        /** 想法数（nullable）。 */
        private Integer thoughtCount;

        /** 书签数（nullable）。 */
        private Integer bookmarkCount;

        /** 最近一次成功抓取该条目的时间。 */
        private Instant fetchedAt;

        /** 最近一次看到该条目的同步批次标识。 */
        private String lastSeenRun;

        /** 归一化标题（小写、去空白），仅供搜索/索引。 */
        private String titleNormalized;

        public String getSourceType() {
            return sourceType;
        }

        public void setSourceType(String sourceType) {
            this.sourceType = sourceType;
        }

        public String getSourceId() {
            return sourceId;
        }

        public void setSourceId(String sourceId) {
            this.sourceId = sourceId;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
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

        public Boolean getInShelf() {
            return inShelf;
        }

        public void setInShelf(Boolean inShelf) {
            this.inShelf = inShelf;
        }

        public Boolean getSourceSecret() {
            return sourceSecret;
        }

        public void setSourceSecret(Boolean sourceSecret) {
            this.sourceSecret = sourceSecret;
        }

        public Instant getPrivacyCheckedAt() {
            return privacyCheckedAt;
        }

        public void setPrivacyCheckedAt(Instant privacyCheckedAt) {
            this.privacyCheckedAt = privacyCheckedAt;
        }

        public Instant getReadUpdatedAt() {
            return readUpdatedAt;
        }

        public void setReadUpdatedAt(Instant readUpdatedAt) {
            this.readUpdatedAt = readUpdatedAt;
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

        public Instant getFinishTime() {
            return finishTime;
        }

        public void setFinishTime(Instant finishTime) {
            this.finishTime = finishTime;
        }

        public Boolean getSourceFinishFlag() {
            return sourceFinishFlag;
        }

        public void setSourceFinishFlag(Boolean sourceFinishFlag) {
            this.sourceFinishFlag = sourceFinishFlag;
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

        public Integer getBookmarkCount() {
            return bookmarkCount;
        }

        public void setBookmarkCount(Integer bookmarkCount) {
            this.bookmarkCount = bookmarkCount;
        }

        public Instant getFetchedAt() {
            return fetchedAt;
        }

        public void setFetchedAt(Instant fetchedAt) {
            this.fetchedAt = fetchedAt;
        }

        public String getLastSeenRun() {
            return lastSeenRun;
        }

        public void setLastSeenRun(String lastSeenRun) {
            this.lastSeenRun = lastSeenRun;
        }

        public String getTitleNormalized() {
            return titleNormalized;
        }

        public void setTitleNormalized(String titleNormalized) {
            this.titleNormalized = titleNormalized;
        }
    }
}
