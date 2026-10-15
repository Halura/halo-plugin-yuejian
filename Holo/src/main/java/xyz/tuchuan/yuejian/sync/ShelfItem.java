package xyz.tuchuan.yuejian.sync;

import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;

/**
 * 归一化后的一个书架条目（DEVELOPMENT_PLAN.md §2.2 第 1/2 条）。
 *
 * <p>统一成 BOOK / ALBUM / MP 三类：电子书与导入书都是 BOOK，有声书是 ALBUM，
 * 公众号入口 {@code mp} 只是<strong>一个</strong>条目（不代表其中每篇文章）。
 */
public record ShelfItem(String sourceType, String sourceId, String title, String author,
                        String coverUrl, String category, String deepLink,
                        Boolean secret, Long readUpdateTime, Boolean finishReading,
                        Integer trackCount, String intro) {

    public static final String TYPE_BOOK = "BOOK";
    public static final String TYPE_ALBUM = "ALBUM";
    public static final String TYPE_MP = "MP";

    /** 稳定 ID：{@code e-<sha256(sourceType:sourceId)>}。 */
    public String entryId() {
        return StableIds.entryId(sourceType, sourceId);
    }

    /** 书架快照 → 归一化条目。 */
    public static List<ShelfItem> from(ShelfSnapshot snapshot) {
        List<ShelfItem> items = new ArrayList<>();
        for (ShelfSnapshot.Book book : snapshot.books()) {
            if (book == null || book.bookId() == null || book.bookId().isBlank()) {
                continue;
            }
            items.add(new ShelfItem(TYPE_BOOK, book.bookId().trim(), book.title(), book.author(),
                book.cover(), book.category(), book.deepLink(), book.secret(),
                book.readUpdateTime(), book.finishReading(), null, null));
        }
        for (ShelfSnapshot.Album album : snapshot.albums()) {
            if (album == null || album.albumId() == null || album.albumId().isBlank()) {
                continue;
            }
            items.add(new ShelfItem(TYPE_ALBUM, album.albumId().trim(), album.name(),
                album.authorName(), album.cover(), null, null, album.secret(),
                album.lectureReadUpdateTime(), null, album.trackCount(), album.intro()));
        }
        if (snapshot.mpPresent()) {
            items.add(new ShelfItem(TYPE_MP, StableIds.MP_COLLECTION_SOURCE_ID, "公众号文章收藏",
                null, null, null, null, null, null, null, null, null));
        }
        return List.copyOf(items);
    }

    /** 三类计数（§2.2 第 2 条：总量 = books + albums + (mp 非空 ? 1 : 0)）。 */
    public static YuejianState.ShelfCounts counts(List<ShelfItem> items) {
        int total = items.size();
        int secret = 0;
        int unknownPrivacy = 0;
        int books = 0;
        int albums = 0;
        int mp = 0;
        for (ShelfItem item : items) {
            switch (item.sourceType()) {
                case TYPE_BOOK -> books++;
                case TYPE_ALBUM -> albums++;
                case TYPE_MP -> mp++;
                default -> throw new IllegalArgumentException("未知书架类型");
            }
            if (Boolean.TRUE.equals(item.secret())) {
                secret++;
            }
            if (item.secret() == null) {
                unknownPrivacy++;
            }
        }
        YuejianState.ShelfCounts counts = new YuejianState.ShelfCounts();
        counts.setTotal(total);
        counts.setInShelf(total);
        counts.setSecret(secret);
        counts.setUnknownPrivacy(unknownPrivacy);
        counts.setBook(books);
        counts.setAlbum(albums);
        counts.setMp(mp);
        return counts;
    }

    /** 书架基础字段（不含任何隐私字段）。 */
    public YuejianEntry.YuejianEntrySpec baseSpec() {
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(sourceType);
        spec.setSourceId(sourceId);
        spec.setTitle(title);
        spec.setAuthor(author);
        spec.setCoverUrl(coverUrl);
        spec.setCategory(category);
        if (TYPE_ALBUM.equals(sourceType)) {
            spec.setIntro(intro);
        }
        return spec;
    }
}
