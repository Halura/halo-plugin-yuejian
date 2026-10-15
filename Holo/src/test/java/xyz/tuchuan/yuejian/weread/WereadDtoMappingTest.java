package xyz.tuchuan.yuejian.weread;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.weread.dto.BookDetail;
import xyz.tuchuan.yuejian.weread.dto.BookProgress;
import xyz.tuchuan.yuejian.weread.dto.BookmarkList;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;
import xyz.tuchuan.yuejian.weread.dto.MyReviews;
import xyz.tuchuan.yuejian.weread.dto.NotebookOverview;
import xyz.tuchuan.yuejian.weread.dto.ReadingStats;
import xyz.tuchuan.yuejian.weread.dto.Recommendations;
import xyz.tuchuan.yuejian.weread.dto.SearchResults;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;
import xyz.tuchuan.yuejian.weread.dto.SimilarBooks;

/**
 * 十一个接口的 DTO 映射（脱敏夹具，真实 ID/正文/时间未使用）。
 *
 * <p>夹具形状与技能快照一致：业务字段与 {@code errcode} <b>同级</b>平铺在回包根对象上
 * （{@code references/weread/SKILL.md}「响应格式」+ 各能力文档的「回包」表），
 * 不存在 {@code data} 包裹层。
 */
class WereadDtoMappingTest {

    private static JsonNode fixture(String name) {
        try (InputStream in = WereadDtoMappingTest.class.getResourceAsStream("/weread/" + name)) {
            assertThat(in).as("夹具 %s 必须存在", name).isNotNull();
            return new ObjectMapper().readTree(in);
        } catch (IOException broken) {
            throw new UncheckedIOException(broken);
        }
    }

    // ---- 1. 书架 ----

    @Test
    @DisplayName("/shelf/sync：三类条目、公开/私密计数口径按 shelf.md")
    void shelfSync() {
        ShelfSnapshot shelf = ShelfSnapshot.fromJson(fixture("shelf-sync.json"));

        assertThat(shelf.books()).hasSize(2);
        assertThat(shelf.albums()).hasSize(1);
        assertThat(shelf.mpPresent()).isTrue();
        assertThat(shelf.bookCount()).isEqualTo(2);
        assertThat(shelf.archive()).hasSize(1);
        assertThat(shelf.archive().get(0).name()).isEqualTo("样例分组");
        assertThat(shelf.archive().get(0).bookIds()).containsExactly("b-0001", "b-0002");

        // books.length + albums.length + (mp 非空 ? 1 : 0) = 2 + 1 + 1
        assertThat(shelf.totalCount()).isEqualTo(4);
        assertThat(shelf.hasRecognizedStructure()).isTrue();
        // 私密 = secret==1 的书籍（b-0002）+ mp 固定计入私密（shelf.md 例 2）
        assertThat(shelf.privateCount()).isEqualTo(2);
        assertThat(shelf.publicCount()).isEqualTo(2);
        assertThat(shelf.isEmpty()).isFalse();

        ShelfSnapshot.Book privateBook = shelf.books().get(1);
        assertThat(privateBook.bookId()).isEqualTo("b-0002");
        assertThat(privateBook.secret()).isTrue();
        assertThat(privateBook.isTop()).isTrue();
        assertThat(privateBook.finishedMarked()).isFalse();
        assertThat(shelf.books().get(0).finishedMarked()).isTrue();
        assertThat(shelf.books().get(0).readUpdateTime()).isEqualTo(1700000000L);

        ShelfSnapshot.Album album = shelf.albums().get(0);
        assertThat(album.albumId()).isEqualTo("a-0001");
        assertThat(album.name()).isEqualTo("脱敏样例专辑");
        assertThat(album.trackCount()).isEqualTo(42);
        assertThat(album.finish()).isTrue();
        assertThat(album.finishStatus()).isZero();
        assertThat(album.secret()).isFalse();
        assertThat(album.lecturePaid()).isTrue();
    }

    @Test
    @DisplayName("/shelf/sync：空回包不抛异常，计数为 0")
    void emptyShelf() {
        ShelfSnapshot shelf = ShelfSnapshot.fromJson(readTree("{}"));

        assertThat(shelf.isEmpty()).isTrue();
        assertThat(shelf.totalCount()).isZero();
        // 完全空的回包说明"形态不认识"，T04 不能把它当空书架去标缺失
        assertThat(shelf.hasRecognizedStructure()).isFalse();
        assertThat(shelf.privateCount()).isZero();
        assertThat(shelf.publicCount()).isZero();
        assertThat(shelf.bookCount()).isNull();
        assertThat(shelf.mpPresent()).isFalse();
    }

    @Test
    @DisplayName("/shelf/sync：mp 为空对象/空白文本都不算「有文章收藏」")
    void mpPresence() {
        assertThat(ShelfSnapshot.fromJson(readTree("{\"mp\":{}}")).mpPresent()).isFalse();
        assertThat(ShelfSnapshot.fromJson(readTree("{\"mp\":[]}")).mpPresent()).isFalse();
        assertThat(ShelfSnapshot.fromJson(readTree("{\"mp\":\"\"}")).mpPresent()).isFalse();
        assertThat(ShelfSnapshot.fromJson(readTree("{\"mp\":{\"count\":3}}")).mpPresent()).isTrue();
    }

    // ---- 2. 书籍详情 ----

    @Test
    @DisplayName("/book/info：publishTime 数字只进 epoch 字段，不猜格式")
    void bookInfo() {
        BookDetail book = BookDetail.fromJson(fixture("book-info.json"));

        assertThat(book.bookId()).isEqualTo("b-0001");
        assertThat(book.title()).isEqualTo("脱敏样例书一");
        assertThat(book.translator()).isEqualTo("样例译者");
        assertThat(book.publisher()).isEqualTo("样例出版社");
        assertThat(book.wordCount()).isEqualTo(123456);
        assertThat(book.newRating()).isEqualTo(85);
        assertThat(book.newRatingCount()).isEqualTo(321);
        assertThat(book.ratingDetail().title()).isEqualTo("神作");
        assertThat(book.ratingDetail().count()).isEqualTo(12);
        assertThat(book.hasTitle()).isTrue();
        // 夹具里 publishTime 是数字：文本字段为 null，epoch 字段有值
        assertThat(book.publishTime()).isNull();
        assertThat(book.publishTimeEpochSeconds()).isEqualTo(1600000000L);
    }

    @Test
    @DisplayName("/book/info：文本形式的上架时间原样保留，不换算成 epoch")
    void bookInfoTextPublishTime() {
        BookDetail book = BookDetail.fromJson(readTree("{\"publishTime\":\"2021-01-01\"}"));

        assertThat(book.publishTime()).isEqualTo("2021-01-01");
        assertThat(book.publishTimeEpochSeconds()).isNull();
    }

    @Test
    @DisplayName("/book/info：非对象输入返回 null，不编造书籍")
    void bookInfoRejectsNonObject() {
        assertThat(BookDetail.fromJson(null)).isNull();
        assertThat(BookDetail.fromJson(readTree("\"abc\""))).isNull();
        assertThat(BookDetail.fromJson(readTree("{}")).hasTitle()).isFalse();
    }

    // ---- 3. 目录 ----

    @Test
    @DisplayName("/book/chapterinfo：按 chapterUid 查，缺失返回 null")
    void chapterCatalog() {
        ChapterCatalog catalog = ChapterCatalog.fromJson(fixture("chapter-info.json"));

        assertThat(catalog.bookId()).isEqualTo("b-0001");
        assertThat(catalog.synckey()).isEqualTo(1700000000L);
        assertThat(catalog.chapters()).hasSize(2);
        assertThat(catalog.byUid(1002L).title()).isEqualTo("第一节 样例");
        assertThat(catalog.byUid(1002L).level()).isEqualTo(2);
        assertThat(catalog.byUid(1001L).paid()).isFalse();
        assertThat(catalog.byUid(1002L).price()).isEqualTo(100);
        assertThat(catalog.byUid(1234L)).isNull();
        assertThat(catalog.byUid(null)).isNull();
    }

    // ---- 4. 阅读进度 ----

    @Test
    @DisplayName("/book/getprogress：progress=1 就是 1%，没有读完时间")
    void bookProgress() {
        BookProgress progress = BookProgress.fromJson(fixture("book-progress.json"));

        assertThat(progress.bookId()).isEqualTo("b-0001");
        assertThat(progress.progress()).isEqualTo(1);
        assertThat(progress.recordReadingTime()).isEqualTo(3600L);
        assertThat(progress.chapterUid()).isEqualTo(1001L);
        assertThat(progress.chapterOffset()).isEqualTo(128);
        assertThat(progress.isStartReading()).isTrue();
        assertThat(progress.timestamp()).isEqualTo(1700000901L);
        assertThat(progress.hasEvidence()).isTrue();
        assertThat(progress.hasFinishTime()).isFalse();
    }

    @Test
    @DisplayName("/book/getprogress：没有 book 对象时不算有证据")
    void bookProgressWithoutBook() {
        BookProgress progress = BookProgress.fromJson(readTree("{}"));

        assertThat(progress.progress()).isNull();
        assertThat(progress.hasEvidence()).isFalse();
        assertThat(progress.hasFinishTime()).isFalse();
    }

    @Test
    @DisplayName("/book/getprogress：bookId 内层优先、缺失时回退根层，都没有就是 null")
    void bookProgressBookIdFallback() {
        assertThat(BookProgress.fromJson(
            readTree("{\"bookId\":\"b-outer\",\"book\":{\"bookId\":\"b-inner\",\"progress\":100}}")).bookId())
            .isEqualTo("b-inner");
        assertThat(BookProgress.fromJson(
            readTree("{\"bookId\":\"b-outer\",\"book\":{\"progress\":50}}")).bookId())
            .isEqualTo("b-outer");
        assertThat(BookProgress.fromJson(readTree("{\"book\":{\"progress\":50}}")).bookId())
            .isNull();
    }

    // ---- 5. 笔记本概览 ----

    @Test
    @DisplayName("/user/notebooks：笔记总数按口径求和，游标是最后一项 sort")
    void notebooks() {
        NotebookOverview overview = NotebookOverview.fromJson(fixture("notebooks.json"));

        assertThat(overview.totalBookCount()).isEqualTo(2);
        assertThat(overview.totalNoteCount()).isEqualTo(9);
        assertThat(overview.hasNextPage()).isTrue();
        assertThat(overview.books()).hasSize(2);
        // 2+3+1 = 6，0+1+2 = 3 ⇒ 9（与回包 totalNoteCount 一致）
        assertThat(overview.noteSum()).isEqualTo(9);
        assertThat(overview.books().get(0).book().title()).isEqualTo("脱敏样例书一");
        assertThat(overview.books().get(0).readingProgress()).isEqualTo(100);
        assertThat(overview.books().get(1).markedStatus()).isFalse();
        // 字符串 sort 与数字 sort 都要能当游标
        assertThat(overview.nextCursor()).isEqualTo("1700002000");
    }

    // ---- 6. 划线 ----

    @Test
    @DisplayName("/book/bookmarklist：按 bookmarkId 去重，缺 ID 的不丢")
    void bookmarkList() {
        BookmarkList list = BookmarkList.fromJson(fixture("bookmarklist.json"));

        assertThat(list.updated()).hasSize(3);
        List<BookmarkList.Bookmark> unique = list.deduplicated();
        assertThat(unique).hasSize(2);
        assertThat(unique.get(0).bookmarkId()).isEqualTo("bm-0001");
        assertThat(unique.get(1).bookmarkId()).isEqualTo("bm-0002");
        assertThat(list.bookId()).isEqualTo("b-0001");
        assertThat(list.book().title()).isEqualTo("脱敏样例书一");
        assertThat(list.chapterTitle(1001L)).isEqualTo("第一章 样例");
        // 章节不在目录里：不自动配对，返回 null
        assertThat(list.chapterTitle(9999L)).isNull();
        assertThat(list.chapterTitle(null)).isNull();
        assertThat(unique.get(0).type()).isEqualTo(1);
        assertThat(unique.get(0).markText()).contains("脱敏划线");
    }

    @Test
    @DisplayName("/book/bookmarklist：没有 bookmarkId 的条目保留但不参与去重")
    void bookmarkWithoutId() {
        BookmarkList list = BookmarkList.fromJson(readTree(
            "{\"updated\":[{\"markText\":\"a\"},{\"markText\":\"a\"},{\"bookmarkId\":\"x\"}]}"));

        assertThat(list.updated()).hasSize(3);
        assertThat(list.deduplicated()).hasSize(3);
    }

    // ---- 7. 想法/点评 ----

    @Test
    @DisplayName("/review/list/mine：abstract 映射为 abstractText，star=-1 与 0 要区分")
    void myReviews() {
        MyReviews reviews = MyReviews.fromJson(fixture("reviews.json"));

        assertThat(reviews.totalCount()).isEqualTo(2);
        assertThat(reviews.hasNextPage()).isTrue();
        assertThat(reviews.nextCursor()).isEqualTo("1700003000");

        MyReviews.Review first = reviews.reviews().get(0);
        assertThat(first.abstractText()).isEqualTo("脱敏原文片段一。");
        assertThat(first.range()).isEqualTo("2959-3007");
        assertThat(first.chapterName()).isEqualTo("第一章 样例");
        assertThat(first.star()).isZero();
        assertThat(first.isFinish()).isFalse();

        MyReviews.Review second = reviews.reviews().get(1);
        assertThat(second.abstractText()).isNull();
        assertThat(second.range()).isEmpty();
        assertThat(second.star()).isEqualTo(-1);
        assertThat(second.isFinish()).isTrue();
    }

    // ---- 8. 阅读统计 ----

    @Test
    @DisplayName("/review/list/mine：reviews[] 已是扁平想法对象时也不丢数据")
    void reviewsFlatShape() {
        var items = MyReviews.fromJson(readTree(
            "{\"reviews\":[{\"reviewId\":\"r-flat\",\"content\":\"扁平想法\",\"star\":5}],"
                + "\"totalCount\":1,\"hasMore\":0,\"synckey\":\"7\"}")).reviews();

        assertThat(items).hasSize(1);
        assertThat(items.get(0).reviewId()).isEqualTo("r-flat");
        assertThat(items.get(0).star()).isEqualTo(5);
    }

    @Test
    @DisplayName("/readdata/detail：总量取 totalReadTime，分桶不求和")
    void readingStats() {
        ReadingStats stats = ReadingStats.fromJson(fixture("readdata.json"));

        assertThat(stats.baseTime()).isEqualTo(1700000000L);
        assertThat(stats.readTimes()).hasSize(3);
        assertThat(stats.totalReadTime()).isEqualTo(3600L);
        assertThat(stats.totalReadTimeOrNull()).isEqualTo(3600L);
        assertThat(stats.readDays()).isEqualTo(12);
        assertThat(stats.readDaysOrNull()).isEqualTo(12);
        assertThat(stats.dayAverageReadTime()).isEqualTo(120L);
        assertThat(stats.compare()).isEqualTo(0.2d);
        assertThat(stats.readRate()).isEqualTo(0.6d);

        // 分桶按起始时间升序，且 0 值的桶不能因为"空"被丢掉
        assertThat(stats.buckets()).extracting(ReadingStats.Bucket::startEpochSeconds)
            .containsExactly(1700000000L, 1700086400L, 1700172800L);
        assertThat(stats.buckets()).extracting(ReadingStats.Bucket::seconds)
            .containsExactly(3600L, 1800L, 0L);

        assertThat(stats.readLongest()).hasSize(2);
        assertThat(stats.readLongest().get(0).book().title()).isEqualTo("脱敏样例书一");
        assertThat(stats.readLongest().get(0).tags()).containsExactly("笔记最多");
        assertThat(stats.readLongest().get(1).album().name()).isEqualTo("脱敏样例专辑");
        assertThat(stats.readStat()).hasSize(2);
        assertThat(stats.readStat().get(0).counts()).isEqualTo("45天");

        assertThat(stats.preferCategory().get(0).val()).isEqualTo(0.42d);
        assertThat(stats.preferCategory().get(0).categoryTitle()).isEqualTo("文学");
        // 24 个小时桶 + 从 6 点开始的位置索引
        assertThat(stats.preferTime()).hasSize(24);
        assertThat(stats.preferTime().get(6)).isEqualTo(120L);
        assertThat(stats.preferTimeWord()).isEqualTo("偏好凌晨");
        // 上游这里是格式化字符串，不是秒数
        assertThat(stats.preferAuthor().get(0).readTime()).isEqualTo("5小时30分钟");
        assertThat(stats.authorCount()).isEqualTo(1);
        assertThat(stats.preferPublisher().get(0).name()).isEqualTo("样例出版社");
        assertThat(stats.preferCp().get(0).count()).isEqualTo(2);
        assertThat(stats.wrReadTime()).isEqualTo(2000L);
        assertThat(stats.wrListenTime()).isEqualTo(1600L);
        assertThat(stats.registTime()).isEqualTo(1500000000L);
        assertThat(stats.readTimeGears()).containsExactly(60, 1800, 3600, 10800, 18000);
        assertThat(stats.styleType()).isEqualTo(1);
    }

    @Test
    @DisplayName("/readdata/detail：没有 totalReadTime 时不拿桶求和凑数")
    void readingStatsWithoutTotal() {
        ReadingStats stats = ReadingStats.fromJson(
            readTree("{\"readTimes\":{\"1700000000\":100,\"1700086400\":50}}"));

        assertThat(stats.totalReadTimeOrNull()).isNull();
        assertThat(stats.readDaysOrNull()).isNull();
        assertThat(stats.buckets()).hasSize(2);
    }

    // ---- 9. 搜索 ----

    @Test
    @DisplayName("/store/search：回包 scope=17 不被过滤，评分/在读人数取外层字段")
    void searchResults() {
        SearchResults results = SearchResults.fromJson(fixture("search.json"));

        assertThat(results.sid()).isEqualTo("sid-0001");
        assertThat(results.hasMore()).isTrue();
        assertThat(results.hasNextPage()).isTrue();
        assertThat(results.results()).hasSize(1);
        assertThat(results.results().get(0).title()).isEqualTo("电子书");
        assertThat(results.results().get(0).scope()).isEqualTo(17);
        assertThat(results.allHits()).hasSize(2);
        assertThat(results.isEmpty()).isFalse();
        assertThat(results.nextCursor()).isEqualTo("12");

        SearchResults.Hit first = results.allHits().get(0);
        assertThat(first.searchIdx()).isEqualTo("0");
        assertThat(first.title()).isEqualTo("脱敏样例书一");
        assertThat(first.readingCount()).isEqualTo(100);
        assertThat(first.newRating()).isEqualTo(85);
        assertThat(first.newRatingCount()).isEqualTo(321);
        assertThat(first.ratingDetail().title()).isEqualTo("神作");
        assertThat(first.bookInfo().price()).isEqualTo(1990);
        assertThat(first.bookInfo().payType()).isEqualTo(1);
        assertThat(first.bookInfo().soldout()).isFalse();
    }

    @Test
    @DisplayName("/store/search：空结果不算错误")
    void emptySearch() {
        SearchResults results = SearchResults.fromJson(readTree("{\"results\":[]}"));

        assertThat(results.isEmpty()).isTrue();
        // 上游没给 hasMore：原始字段是"未知"，翻页判定取保守的"没有下一页"
        assertThat(results.hasMore()).isNull();
        assertThat(results.hasNextPage()).isFalse();
        assertThat(results.nextCursor()).isNull();
    }

    // ---- 10. 推荐 ----

    @Test
    @DisplayName("/book/recommend：扁平 books[]，游标是 searchIdx")
    void recommendations() {
        Recommendations recommendations = Recommendations.fromJson(fixture("recommend.json"));

        assertThat(recommendations.books()).hasSize(1);
        assertThat(recommendations.nextCursor()).isEqualTo("12");
        assertThat(recommendations.isEmpty()).isFalse();
        assertThat(recommendations.books().get(0).title()).isEqualTo("脱敏样例书二");
        assertThat(recommendations.books().get(0).reason()).isEqualTo("因为你读过样例书一");
        assertThat(recommendations.books().get(0).ratingDetail().title()).isEqualTo("值得一读");
        assertThat(recommendations.books().get(0).ratingDetail().count()).isNull();
    }

    // ---- 11. 相似推荐 ----

    @Test
    @DisplayName("/book/similar：book.bookInfo 是卡片，游标是最后一条 idx")
    void similarBooks() {
        SimilarBooks similar = SimilarBooks.fromJson(fixture("similar.json"));

        assertThat(similar.sessionId()).isEqualTo("sess-0001");
        assertThat(similar.books()).hasSize(2);
        assertThat(similar.nextCursor()).isEqualTo("8");
        assertThat(similar.isEmpty()).isFalse();
        assertThat(similar.books().get(0).idx()).isEqualTo("0");
        assertThat(similar.books().get(0).bookInfo().bookId()).isEqualTo("b-0002");
        assertThat(similar.books().get(1).bookInfo().bookId()).isEqualTo("b-0003");
        assertThat(similar.books().get(1).title()).isEqualTo("脱敏样例书三");
        // readingCount 只在 book 同级出现（技能文档未声明），因此不映射、不猜测
        assertThat(similar.books().get(0).bookInfo().readingCount()).isNull();
    }

    private static JsonNode readTree(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
    }
}
