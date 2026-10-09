package xyz.tuchuan.yuejian.publication;

import java.util.LinkedHashMap;
import java.util.Map;
import xyz.tuchuan.yuejian.model.YuejianPublication;

/** 唯一访客投影出口：逐字段赋值，绝不序列化模型、spec、源引用或计数。 */
public final class PublicProjection {
    private PublicProjection() {
    }

    public static Map<String, Object> book(YuejianPublication publication) {
        var s = publication.getSpec().getSnapshot();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("publicationId", publication.getMetadata().getName());
        result.put("sourceType", "BOOK");
        result.put("title", s.getTitle());
        result.put("author", s.getAuthor());
        result.put("coverUrl", s.getCoverUrl());
        result.put("category", s.getCategory());
        result.put("intro", s.getIntro());
        result.put("publisher", s.getPublisher());
        result.put("publishedAt", publication.getSpec().getPublishedAt());
        result.put("sourceFetchedAt", s.getSourceFetchedAt());
        if (s.getReadingState() != null) {
            result.put("readingState", s.getReadingState());
        }
        if (s.getProgressPercent() != null) {
            result.put("progressPercent", s.getProgressPercent());
        }
        return result;
    }

    public static Map<String, Object> annotation(YuejianPublication publication,
                                                   YuejianPublication parent) {
        var s = publication.getSpec().getSnapshot();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("publicationId", publication.getMetadata().getName());
        result.put("bookPublicationId", parent.getMetadata().getName());
        result.put("bookTitle", parent.getSpec().getSnapshot().getTitle());
        result.put("kind", s.getSourceKind());
        result.put("text", s.getText());
        if (s.getAbstractText() != null) {
            result.put("abstract", s.getAbstractText());
        }
        if (s.getChapterTitle() != null) {
            result.put("chapterTitle", s.getChapterTitle());
        }
        result.put("publishedAt", publication.getSpec().getPublishedAt());
        return result;
    }

    public static Map<String, Object> stats(YuejianPublication publication) {
        var s = publication.getSpec().getSnapshot();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("publicationId", publication.getMetadata().getName());
        result.put("mode", s.getMode());
        result.put("periodStart", s.getPeriodStart());
        result.put("periodEnd", s.getPeriodEnd());
        result.put("totalReadSeconds", s.getTotalReadSeconds());
        result.put("readDays", s.getReadDays());
        result.put("sourceFetchedAt", s.getSourceFetchedAt());
        result.put("publishedAt", publication.getSpec().getPublishedAt());
        return result;
    }
}
