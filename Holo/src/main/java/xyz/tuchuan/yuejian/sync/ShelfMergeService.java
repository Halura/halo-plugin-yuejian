package xyz.tuchuan.yuejian.sync;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;

/**
 * 书架基础数据合并（DEVELOPMENT_PLAN.md §4.3 第 2—5 步）。
 *
 * <p>两阶段写入，顺序不可交换：
 * <ol>
 *   <li><b>隐私/成员优先</b>：先写 {@code inShelf}/{@code sourceSecret}/{@code privacyCheckedAt}，
 *       让公开查询立刻看到最新隐私判断；</li>
 *   <li><b>基础字段</b>：再写标题、作者、封面等。</li>
 * </ol>
 *
 * <p>只有<strong>整份写入都成功</strong>时才做缺失标记（第 4 步），并且标记失败也算本轮不完整：
 * 缺失检测失败绝不能删除或清空数据，只保留旧状态。
 */
@Component
public class ShelfMergeService {

    private static final Logger log = LoggerFactory.getLogger(ShelfMergeService.class);

    /** 第 1 阶段字段：隐私与成员。 */
    static final Set<String> PRIVACY_FIELDS =
        Set.of("inShelf", "sourceSecret", "privacyCheckedAt");

    /**
     * 第 2 阶段字段：非隐私基础字段。
     *
     * <p><strong>不含 {@code fetchedAt}</strong>：书架同步只刷新书架元数据，不抓取条目详情/进度，
     * 因此不得把 {@code fetchedAt} 写成 {@code now}——否则 {@link ProgressRefreshService}
     * 的 24 小时新鲜度判断会误判为「刚抓过」而跳过进度刷新。{@code fetchedAt} 由真正抓取
     * 数据的组件自己更新（DETAIL/PROGRESS/NOTEBOOKS）。
     */
    static final Set<String> BASE_FIELDS = Set.of("sourceType", "sourceId", "title", "author",
        "coverUrl", "category", "intro", "lastSeenRun", "readUpdatedAt");

    private final EntryRepository entries;

    public ShelfMergeService(EntryRepository entries) {
        this.entries = entries;
    }

    /** 合并结果；{@code complete=false} 时调用方必须保持门禁关闭与旧的成功时间。 */
    public record ShelfMergeResult(boolean complete, int written, int failed, int total,
        List<ShelfItem> items, String message) {
    }

    /** 校验结构 → 两阶段写入；结构不可识别时抛 {@link SyncProtocolException}（不写任何数据）。 */
    public Mono<ShelfMergeResult> merge(ShelfSnapshot snapshot, String runId, Instant now) {
        List<ShelfItem> items;
        try {
            items = validate(snapshot);
        } catch (SyncProtocolException protocol) {
            return Mono.error(protocol);
        }
        AtomicInteger failed = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        return writeAll(items, item -> entries.mergeFromShelfSync(item.entryId(),
                privacyPatch(item, now), PRIVACY_FIELDS), failed, firstError)
            .thenMany(writeAll(items, item -> entries.mergeFromShelfSync(item.entryId(),
                basePatch(item, runId), BASE_FIELDS), failed, firstError))
            .then(Mono.fromSupplier(() -> new ShelfMergeResult(failed.get() == 0, items.size(),
                failed.get(), items.size(), List.copyOf(items), firstError.get())));
    }

    /**
     * 把本次完整列表里不存在的旧成员标 {@code inShelf=false} 并刷新隐私核查时间。
     *
     * <p>调用方必须已经确认整份写入成功；本方法只改成员与核查时间，不删私人笔记。
     */
    public Mono<Integer> markMissing(Set<String> presentEntryIds, Instant now) {
        Set<String> present = new HashSet<>(presentEntryIds);
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setInShelf(false);
        patch.setPrivacyCheckedAt(now);
        return entries.listAll()
            .filter(entry -> entry.getSpec() != null
                && Boolean.TRUE.equals(entry.getSpec().getInShelf())
                && entry.getMetadata().getName() != null
                && !present.contains(entry.getMetadata().getName()))
            .concatMap(entry -> entries.mergeFromShelfSync(entry.getMetadata().getName(), patch,
                Set.of("inShelf", "privacyCheckedAt")))
            .count()
            .map(Long::intValue);
    }

    /** 结构校验：必须是可识别的书架形态、ID 唯一、类型已知。 */
    public static List<ShelfItem> validate(ShelfSnapshot snapshot) {
        if (snapshot == null || !snapshot.hasRecognizedStructure()) {
            throw new SyncProtocolException("书架回包结构无法识别（不按空书架处理）");
        }
        List<ShelfItem> items = ShelfItem.from(snapshot);
        Set<String> ids = new LinkedHashSet<>();
        for (ShelfItem item : items) {
            if (!ids.add(item.entryId())) {
                throw new SyncProtocolException("书架回包存在重复条目：" + item.sourceType());
            }
        }
        if (items.isEmpty()) {
            throw new SyncProtocolException("书架回包没有可用条目（不按空书架处理）");
        }
        return items;
    }

    private Flux<Boolean> writeAll(List<ShelfItem> items,
        java.util.function.Function<ShelfItem, Mono<?>> writer, AtomicInteger failed,
        AtomicReference<String> firstError) {
        return Flux.fromIterable(items)
            .concatMap(item -> writer.apply(item)
                .thenReturn(true)
                .onErrorResume(throwable -> {
                    failed.incrementAndGet();
                    firstError.compareAndSet(null, ComponentOutcome.describe(throwable));
                    log.warn("书架条目写入失败：sourceType={}（不中断整轮，逐个对象提交）",
                        item.sourceType());
                    return Mono.just(false);
                }));
    }

    private static YuejianEntry.YuejianEntrySpec privacyPatch(ShelfItem item, Instant now) {
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setInShelf(true);
        patch.setSourceSecret(item.secret());
        patch.setPrivacyCheckedAt(now);
        return patch;
    }

    private static YuejianEntry.YuejianEntrySpec basePatch(ShelfItem item, String runId) {
        YuejianEntry.YuejianEntrySpec patch = item.baseSpec();
        patch.setLastSeenRun(runId);
        if (item.readUpdateTime() != null) {
            patch.setReadUpdatedAt(Instant.ofEpochSecond(item.readUpdateTime()));
        }
        if (Boolean.TRUE.equals(item.finishReading())) {
            patch.setSourceFinishFlag(true);
        }
        return patch;
    }

    /** 便于测试与诊断：书架条目的稳定 ID 集合。 */
    public static Set<String> entryIds(List<ShelfItem> items) {
        Set<String> ids = new LinkedHashSet<>(items.size());
        for (ShelfItem item : items) {
            ids.add(item.entryId());
        }
        return ids;
    }
}
