package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /shelf/sync} 的书架快照（§7.2-1、§2.4 统计口径）。
 *
 * <p>三类条目分开保存：{@code books}（电子书）、{@code albums}（有声专辑）、
 * {@code mp}（文章收藏，上游只给一个入口对象，没有逐条列表）。
 *
 * <p>计数口径<b>不使用内部补丁计数</b>（§7.2-1 明确禁止），
 * 总数 = {@code books.size() + albums.size() + (mpPresent ? 1 : 0)}；
 * 私密/公开只按 {@code books[].secret} 与 {@code albums[].albumInfoExtra.secret} 统计。
 * {@code bookCount} 是上游给的电子书数，仅作交叉校验，不参与三类合计。
 *
 * <p>注意：<b>不要</b>为了判断某书是不是有声书去遍历调用 {@code /book/info}
 * ——该接口不返回 format。
 */
public record ShelfSnapshot(
    List<Book> books,
    List<Album> albums,
    boolean mpPresent,
    Integer bookCount,
    List<Archive> archive
) {

    public ShelfSnapshot {
        books = List.copyOf(books);
        albums = List.copyOf(albums);
        archive = List.copyOf(archive);
    }

    public static ShelfSnapshot fromJson(JsonNode root) {
        List<Book> books = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "books")) {
            Book book = Book.fromJson(item);
            if (book != null) {
                books.add(book);
            }
        }
        List<Album> albums = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "albums")) {
            Album album = Album.fromJson(item);
            if (album != null) {
                albums.add(album);
            }
        }
        List<Archive> archive = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "archive")) {
            Archive entry = Archive.fromJson(item);
            if (entry != null) {
                archive.add(entry);
            }
        }
        return new ShelfSnapshot(books, albums, isPresent(WereadJson.child(root, "mp")),
            WereadJson.integer(root, "bookCount"), archive);
    }

    /** 上游 `mp` 的"非空"判定：对象/数组要有内容，文本要非空白。 */
    private static boolean isPresent(JsonNode node) {
        if (node == null || node.isNull()) {
            return false;
        }
        if (node.isObject() || node.isArray()) {
            return node.size() > 0;
        }
        if (node.isTextual()) {
            String text = node.textValue();
            return text != null && !text.isBlank();
        }
        return true;
    }

    /** 三类条目合计（统计口径，非上游 bookCount）。 */
    public int totalCount() {
        return books.size() + albums.size() + (mpPresent ? 1 : 0);
    }

    /** 明确私密的条目数（只统计 secret==1 的，null 不算）。 */
    public int privateCount() {
        int count = 0;
        for (Book book : books) {
            if (Boolean.TRUE.equals(book.secret())) {
                count++;
            }
        }
        for (Album album : albums) {
            if (Boolean.TRUE.equals(album.secret())) {
                count++;
            }
        }
        return count + (mpPresent ? 1 : 0);
    }

    /** 明确公开的条目数（secret==0）。`mp` 没有公开标记，不计入。 */
    public int publicCount() {
        int count = 0;
        for (Book book : books) {
            if (Boolean.FALSE.equals(book.secret())) {
                count++;
            }
        }
        for (Album album : albums) {
            if (Boolean.FALSE.equals(album.secret())) {
                count++;
            }
        }
        return count;
    }

    /** 没有拿到任何条目。 */
    public boolean isEmpty() {
        return totalCount() == 0;
    }

    /**
     * 回包里是否出现了任何已声明的结构（书籍/专辑/文章收藏入口/书单/可枚举书籍数）。
     *
     * <p><b>T04 必须用它区分两种情况</b>：真·空书架（上游给了结构，只是没内容）与
     * 「回包形态不认识」（例如业务对象被包在 {@code data} 下、或上游改了结构）。
     * 后者返回 {@code false}，此时<b>绝不能当成空书架去标缺失或覆盖旧数据</b>，
     * 应按协议错误处理（§4.3-2、§4.3-4）。
     */
    public boolean hasRecognizedStructure() {
        return !books.isEmpty() || !albums.isEmpty() || mpPresent
            || bookCount != null || !archive.isEmpty();
    }

    /** 电子书条目。 */
    public record Book(
        String bookId,
        String title,
        String author,
        String cover,
        String category,
        String deepLink,
        Long readUpdateTime,
        Long updateTime,
        Boolean finishReading,
        Boolean isTop,
        Boolean secret
    ) {

        static Book fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new Book(
                WereadJson.text(node, "bookId"),
                WereadJson.text(node, "title"),
                WereadJson.text(node, "author"),
                WereadJson.text(node, "cover"),
                WereadJson.text(node, "category"),
                WereadJson.text(node, "deepLink"),
                WereadJson.longValue(node, "readUpdateTime"),
                WereadJson.longValue(node, "updateTime"),
                WereadJson.flag(node, "finishReading"),
                WereadJson.flag(node, "isTop"),
                WereadJson.flag(node, "secret"));
        }

        /** 上游 `finishReading` 只在这里保留原值；阅读状态机在 T06。 */
        public boolean finishedMarked() {
            return Boolean.TRUE.equals(finishReading);
        }
    }

    /**
     * 有声专辑条目：正文在 {@code albumInfo}，私密/置顶等补充信息在 {@code albumInfoExtra}。
     *
     * <p>{@code finish}/{@code finishStatus} 是<b>内容完结</b>状态，不是"已听完"。
     */
    public record Album(
        String albumId,
        String name,
        String authorName,
        String cover,
        Integer trackCount,
        Boolean finish,
        Integer finishStatus,
        Integer payType,
        String intro,
        Long updateTime,
        Boolean secret,
        Boolean lecturePaid,
        Long lectureReadUpdateTime,
        Boolean isTop
    ) {

        static Album fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            JsonNode info = WereadJson.object(node, "albumInfo");
            JsonNode extra = WereadJson.object(node, "albumInfoExtra");
            return new Album(
                WereadJson.text(info, "albumId"),
                WereadJson.text(info, "name"),
                WereadJson.text(info, "authorName"),
                WereadJson.text(info, "cover"),
                WereadJson.integer(info, "trackCount"),
                WereadJson.flag(info, "finish"),
                WereadJson.integer(info, "finishStatus"),
                WereadJson.integer(info, "payType"),
                WereadJson.text(info, "intro"),
                WereadJson.longValue(info, "updateTime"),
                WereadJson.flag(extra, "secret"),
                WereadJson.flag(extra, "lecturePaid"),
                WereadJson.longValue(extra, "lectureReadUpdateTime"),
                WereadJson.flag(extra, "isTop"));
        }
    }

    /** 分组/收藏夹：只有名字和 bookId 列表，没有其它可用字段。 */
    public record Archive(String name, List<String> bookIds) {

        static Archive fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            List<String> ids = new ArrayList<>();
            for (JsonNode item : WereadJson.array(node, "bookIds")) {
                if (item.isTextual()) {
                    ids.add(item.textValue());
                }
            }
            return new Archive(WereadJson.text(node, "name"), Collections.unmodifiableList(ids));
        }
    }
}
