package xyz.tuchuan.yuejian.sync;

/**
 * 上游回包不符合协议（DEVELOPMENT_PLAN.md §4.3 第 2/10 步）。
 *
 * <p>结构无法识别、ID 重复、游标不前进等情况一律抛本异常：调用方把它记成组件 FAILED，
 * <strong>绝不</strong>把"看不懂的回包"当成空书架或空列表处理（那会清空本地数据）。
 * 消息必须是脱敏后的短文本，不含上游正文。
 */
public class SyncProtocolException extends RuntimeException {

    public SyncProtocolException(String message) {
        super(message);
    }

    public SyncProtocolException(String message, Throwable cause) {
        super(message, cause);
    }

    /** 带上游异常时统一转成脱敏消息。 */
    public static SyncProtocolException of(String message, Throwable cause) {
        return new SyncProtocolException(message, cause);
    }
}
