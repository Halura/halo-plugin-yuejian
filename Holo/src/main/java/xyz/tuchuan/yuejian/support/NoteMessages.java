package xyz.tuchuan.yuejian.support;

/**
 * 笔记业务跨层共用文案常量契约。
 *
 * <p>【契约说明】：
 * 普通版本冲突与墓碑冲突在统一错误码表中均使用 {@code ApiErrorCode.VERSION_CONFLICT(409, retryable=true)}。
 * 前端（Console 笔记编辑器等）依据此文案做精确相等（===）比对以识别墓碑 409 冲突态并切换至仅重试模式；
 * 前后端文案常量必须保持逐字完全一致，不可随意单侧修改。
 */
public final class NoteMessages {

    private NoteMessages() {}

    /**
     * 笔记墓碑未释放时的 409 VERSION_CONFLICT 对外响应文案契约。
     */
    public static final String TOMBSTONE_MESSAGE = "笔记正在删除，请稍后重试";
}
