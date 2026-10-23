package xyz.tuchuan.yuejian.support;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Extension;

/**
 * 墓碑可见性判定（FOLLOWUP_PLAN T3）。
 *
 * <p>Halo 的删除是软删除：{@code DELETE} 只写 {@code metadata.deletionTimestamp}，
 * 对象要等垃圾回收器物理删除才消失。修复前所有读路径都不过滤这个标记，于是
 * "已删除"的统计仍会被主人接口读出（REPAIR_DELIVERY §7 第 9 条）。
 *
 * <p>本类把判定收敛成一处：
 * <ul>
 *   <li>{@link #isLive(Extension)}：{@code deletionTimestamp} 为空即存活；</li>
 *   <li>{@link #liveOnly(Flux)} / {@link #liveOnly(Mono)}：读路径的过滤包装。</li>
 * </ul>
 *
 * <p><strong>写路径不要用这里</strong>：需要"创建还是更新"判断的写前读、删除前读必须用各仓库的
 * {@code fetchIncludingDeleted} / {@code listAllIncludingDeleted}，否则会在墓碑上
 * {@code create} 而撞 409。写侧保护由 T4 负责。
 */
public final class ExtensionLiveness {

    private ExtensionLiveness() {
    }

    /** 对象是否为存活对象（未带删除标记）。{@code null} 与缺 metadata 一律视为不存活。 */
    public static boolean isLive(Extension extension) {
        if (extension == null || extension.getMetadata() == null) {
            return false;
        }
        return extension.getMetadata().getDeletionTimestamp() == null;
    }

    /** 过滤掉已删除对象（列表读路径）。 */
    public static <E extends Extension> Flux<E> liveOnly(Flux<E> source) {
        return source.filter(ExtensionLiveness::isLive);
    }

    /** 过滤掉已删除对象（单对象读路径；墓碑会被当成"不存在"）。 */
    public static <E extends Extension> Mono<E> liveOnly(Mono<E> source) {
        return source.filter(ExtensionLiveness::isLive);
    }
}
