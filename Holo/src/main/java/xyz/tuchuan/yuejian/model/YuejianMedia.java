package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 私人笔记里上传的图片元数据（永不公开）。
 *
 * <p>只由主人端点访问；二进制文件存插件私有目录，不在 Halo 附件库/公开 upload 下。
 * metadata.name = mediaId（med_ + 32 位小写十六进制）。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianMedia.KIND,
    plural = YuejianMedia.PLURAL,
    singular = "yuejianmedia"
)
public class YuejianMedia extends AbstractExtension {

    public static final String KIND = "YuejianMedia";
    public static final String PLURAL = "yuejianmedias";

    private YuejianMediaSpec spec;

    public YuejianMediaSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianMediaSpec spec) {
        this.spec = spec;
    }

    /** 图片记录：不保存原文件名与客户端声明类型，只保存服务端验证后的信息。 */
    public static class YuejianMediaSpec {

        /** 媒体 ID，与 metadata.name 一致。 */
        private String mediaId;

        /** 所属书目 ID（笔记与图片都绑在这个条目下）。 */
        private String entryId;

        /** 上传时的主人用户名；读取时必须仍与当前主人一致。 */
        private String ownerUsername;

        /** 服务端按真实格式确定的 MIME：image/png 或 image/jpeg。 */
        private String mimeType;

        /** 实际文件字节数。 */
        private Long byteSize;

        /** 图片宽度（像素），由 ImageIO 读取。 */
        private Integer width;

        /** 图片高度（像素），由 ImageIO 读取。 */
        private Integer height;

        /** 文件字节的 SHA-256 小写十六进制。 */
        private String contentHash;

        /** 相对私有媒体根的分桶路径（不含绝对根，不来自客户端）。 */
        private String storageKey;

        /** 上传时间。 */
        private Instant createdAt;

        /** 最近更新时间；首版不修改图片，与 createdAt 相同。 */
        private Instant updatedAt;

        public String getMediaId() { return mediaId; }
        public void setMediaId(String mediaId) { this.mediaId = mediaId; }
        public String getEntryId() { return entryId; }
        public void setEntryId(String entryId) { this.entryId = entryId; }
        public String getOwnerUsername() { return ownerUsername; }
        public void setOwnerUsername(String ownerUsername) { this.ownerUsername = ownerUsername; }
        public String getMimeType() { return mimeType; }
        public void setMimeType(String mimeType) { this.mimeType = mimeType; }
        public Long getByteSize() { return byteSize; }
        public void setByteSize(Long byteSize) { this.byteSize = byteSize; }
        public Integer getWidth() { return width; }
        public void setWidth(Integer width) { this.width = width; }
        public Integer getHeight() { return height; }
        public void setHeight(Integer height) { this.height = height; }
        public String getContentHash() { return contentHash; }
        public void setContentHash(String contentHash) { this.contentHash = contentHash; }
        public String getStorageKey() { return storageKey; }
        public void setStorageKey(String storageKey) { this.storageKey = storageKey; }
        public Instant getCreatedAt() { return createdAt; }
        public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
        public Instant getUpdatedAt() { return updatedAt; }
        public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    }
}
