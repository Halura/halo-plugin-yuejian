package xyz.tuchuan.yuejian.repository;

import xyz.tuchuan.yuejian.model.YuejianEntry;

/** 仓储测试共用的条目夹具（避免重复的 66 字符稳定 ID 字面量）。 */
final class EntryRepositoryTestSupport {

    /** `e-` + 64 位小写十六进制（§4.1 稳定 ID）。 */
    static final String ENTRY_ID = "e-"
        + "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private EntryRepositoryTestSupport() {
    }

    static YuejianEntry.YuejianEntrySpec titlePatch(String title) {
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setTitle(title);
        return patch;
    }
}
