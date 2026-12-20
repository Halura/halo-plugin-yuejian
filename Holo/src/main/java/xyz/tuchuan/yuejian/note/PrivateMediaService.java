package xyz.tuchuan.yuejian.note;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Iterator;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.Part;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.plugin.PluginsRootGetter;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianMedia;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 私人笔记本地上传图片：只存插件私有媒体目录，不进入 Halo 公共附件库。
 *
 * <p>规则：
 * <ul>
 *   <li>仅接收真实内容为 PNG 或 JPEG 的图片，声明类型/文件名一律不信任；</li>
 *   <li>每张最多 5 MiB、每边最多 4096 像素、总像素最多 1600 万，按实际读取字节数截断；</li>
 *   <li>物理文件按 SHA-256 分桶存于 {@code <plugins>/data/plugin-yuejian/media/<前2位>/<hash>.bin}；</li>
 *   <li>元数据记录 {@link YuejianMedia} 绑定 entryId 与主人；读取时逐项核对，失败一律 404；</li>
 *   <li>首版不提供删除/清理，删除笔记不会自动删除已上传的图片文件。</li>
 * </ul>
 */
@Component
public class PrivateMediaService {

    private static final Logger log = LoggerFactory.getLogger(PrivateMediaService.class);

    /** 与 HtmlSafety 私有图片 URL 白名单、前端产出保持完全一致。 */
    static final Pattern ENTRY_ID_PATTERN = Pattern.compile("e-[0-9a-f]{64}");

    static final Pattern MEDIA_ID_PATTERN = Pattern.compile("med_[0-9a-f]{32}");

    private static final Pattern STORAGE_KEY_PATTERN =
        Pattern.compile("[0-9a-f]{2}/[0-9a-f]{64}\\.bin");

    private static final Pattern PRIVATE_MEDIA_PATH = Pattern.compile(
        "^/apis/uc\\.api\\.yuejian\\.tuchuan\\.xyz/v1alpha1/private-notes/e-[0-9a-f]{64}/images/med_[0-9a-f]{32}$");

    private static final byte[] PNG_MAGIC =
        {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ReactiveExtensionClient client;
    private final EntryRepository entries;
    private final PluginsRootGetter pluginsRoot;

    public PrivateMediaService(ReactiveExtensionClient client, EntryRepository entries,
        PluginsRootGetter pluginsRoot) {
        this.client = client;
        this.entries = entries;
        this.pluginsRoot = pluginsRoot;
    }

    /** 上传响应：只暴露正文插入所需信息，不暴露存储路径、主人或哈希。 */
    public record UploadedImage(String mediaId, String entryId, long byteSize, String mimeType,
        int width, int height, String relativeUrl, Instant createdAt) {
    }

    /** 读到的私有图片字节及服务端验证过的真实 MIME。 */
    public record MediaFile(byte[] bytes, String mimeType) {
    }

    /** 本站私有媒体访问路径（只读、需主人会话）。 */
    public static String relativeUrl(String entryId, String mediaId) {
        return "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/" + entryId
            + "/images/" + mediaId;
    }

    /**
     * 为当前主人的某个条目上传一张图片。调用方必须先完成 CSRF 与主人校验；
     * 条目不存在返回 404，非 BOOK/ALBUM 返回 422，格式/大小问题返回 400/413。
     */
    public Mono<UploadedImage> upload(String entryId, String ownerUsername, Part file) {
        Objects.requireNonNull(ownerUsername, "ownerUsername");
        if (!"file".equals(file == null ? null : file.name())) {
            return Mono.error(YuejianApiException.validationFailed("图片上传只接受名为 file 的文件字段"));
        }
        if (!ENTRY_ID_PATTERN.matcher(entryId).matches()) {
            return Mono.error(YuejianApiException.validationFailed("条目 ID 格式不合法"));
        }
        return entries.require(entryId)
            .flatMap(entry -> supported(entry).then(readAndStore(entryId, ownerUsername, file)));
    }

    private Mono<UploadedImage> readAndStore(String entryId, String ownerUsername, Part file) {
        return DataBufferUtils.join(file.content(), YuejianConstants.NOTE_IMAGE_MAX_BYTES + 1)
            .onErrorMap(DataBufferLimitException.class, error -> tooLarge())
            .switchIfEmpty(Mono.error(YuejianApiException.validationFailed("图片文件为空")))
            .flatMap(buffer -> {
                byte[] bytes = new byte[buffer.readableByteCount()];
                try {
                    buffer.read(bytes);
                } finally {
                    DataBufferUtils.release(buffer);
                }
                if (bytes.length == 0) {
                    return Mono.error(YuejianApiException.validationFailed("图片文件为空"));
                }
                if (bytes.length > YuejianConstants.NOTE_IMAGE_MAX_BYTES) {
                    return Mono.error(tooLarge());
                }
                return Mono.fromCallable(() -> validateAndWrite(bytes))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(stored -> persistRecord(entryId, ownerUsername, stored));
            });
    }

    private Mono<UploadedImage> persistRecord(String entryId, String ownerUsername, StoredImage stored) {
        Instant now = Instant.now();
        String mediaId = newMediaId();
        YuejianMedia media = new YuejianMedia();
        Metadata metadata = new Metadata();
        metadata.setName(mediaId);
        media.setMetadata(metadata);
        YuejianMedia.YuejianMediaSpec spec = new YuejianMedia.YuejianMediaSpec();
        spec.setMediaId(mediaId);
        spec.setEntryId(entryId);
        spec.setOwnerUsername(ownerUsername);
        spec.setMimeType(stored.mimeType());
        spec.setByteSize((long) stored.bytes().length);
        spec.setWidth(stored.width());
        spec.setHeight(stored.height());
        spec.setContentHash(stored.hash());
        spec.setStorageKey(stored.storageKey());
        spec.setCreatedAt(now);
        spec.setUpdatedAt(now);
        media.setSpec(spec);
        return client.create(media)
            .doOnError(error -> cleanupNewFile(stored))
            .thenReturn(new UploadedImage(mediaId, entryId, stored.bytes().length,
                stored.mimeType(), stored.width(), stored.height(),
                relativeUrl(entryId, mediaId), now));
    }

    /** 读取图片：条目/记录/归属/物理文件任一不存在或不一致均返回同一个 404。 */
    public Mono<MediaFile> read(String entryId, String mediaId, String ownerUsername) {
        if (entryId == null || mediaId == null || ownerUsername == null
            || !ENTRY_ID_PATTERN.matcher(entryId).matches()
            || !MEDIA_ID_PATTERN.matcher(mediaId).matches()) {
            return Mono.error(imageNotFound());
        }
        return entries.require(entryId)
            .onErrorResume(error -> Mono.empty())
            .filter(PrivateMediaService::isSupported)
            .flatMap(entry -> ExtensionLiveness.<YuejianMedia>liveOnly(
                client.<YuejianMedia>fetch(YuejianMedia.class, mediaId)))
            .filter(media -> media.getSpec() != null
                && entryId.equals(media.getSpec().getEntryId())
                && ownerUsername.equals(media.getSpec().getOwnerUsername())
                && isValidRecord(media.getSpec()))
            .switchIfEmpty(Mono.error(imageNotFound()))
            .flatMap(media -> Mono.fromCallable(() -> readFile(media.getSpec()))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(error -> !(error instanceof YuejianApiException), error -> {
                    log.warn("私有图片文件读取失败：mediaId={} 原因={}", mediaId, error.getClass().getSimpleName());
                    return imageNotFound();
                }));
    }

    private static boolean isValidRecord(YuejianMedia.YuejianMediaSpec spec) {
        String mime = spec.getMimeType();
        if (!YuejianConstants.NOTE_IMAGE_TYPE_PNG.equals(mime)
            && !YuejianConstants.NOTE_IMAGE_TYPE_JPEG.equals(mime)) {
            return false;
        }
        String hash = spec.getContentHash();
        String key = spec.getStorageKey();
        if (hash == null || key == null
            || !MEDIA_ID_PATTERN.matcher(spec.getMediaId() == null ? "" : spec.getMediaId()).matches()
            || !key.matches("[0-9a-f]{2}/[0-9a-f]{64}\\.bin")
            || !key.equals(hash.substring(0, Math.min(2, hash.length())) + "/" + hash + ".bin")
            || !hash.matches("[0-9a-f]{64}")) {
            return false;
        }
        Long size = spec.getByteSize();
        Integer width = spec.getWidth();
        Integer height = spec.getHeight();
        return size != null && size > 0 && size <= YuejianConstants.NOTE_IMAGE_MAX_BYTES
            && width != null && height != null
            && width > 0 && height > 0
            && width <= YuejianConstants.NOTE_IMAGE_MAX_DIMENSION
            && height <= YuejianConstants.NOTE_IMAGE_MAX_DIMENSION
            && (long) width * height <= YuejianConstants.NOTE_IMAGE_MAX_PIXELS;
    }

    private MediaFile readFile(YuejianMedia.YuejianMediaSpec spec) throws IOException {
        Path root = mediaRoot();
        Path path = root.resolve(spec.getStorageKey()).normalize();
        if (!path.startsWith(root) || Files.isSymbolicLink(path)
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw imageNotFound();
        }
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length != spec.getByteSize() || !sha256(bytes).equals(spec.getContentHash())) {
            throw imageNotFound();
        }
        return new MediaFile(bytes, spec.getMimeType());
    }

    private record StoredImage(byte[] bytes, String mimeType, int width, int height,
        String hash, String storageKey, boolean createdNew) {
    }

    /**
     * 校验真实格式并写入内容寻址文件。PNG/JPEG 由文件头 + ImageIO 读取器共同确认，
     * 再完整解码一次以拒绝截断/损坏的文件；尺寸上限在解码前检查，避免大图占用内存。
     */
    private StoredImage validateAndWrite(byte[] bytes) {
        boolean png = hasPngMagic(bytes);
        boolean jpeg = hasJpegMagic(bytes);
        if (!png && !jpeg) {
            throw YuejianApiException.validationFailed("仅支持 PNG 或 JPEG 图片");
        }
        String mime = png ? YuejianConstants.NOTE_IMAGE_TYPE_PNG : YuejianConstants.NOTE_IMAGE_TYPE_JPEG;
        int width;
        int height;
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                throw corrupt();
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw corrupt();
            }
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName();
                boolean formatMatches = png ? "png".equalsIgnoreCase(format)
                    : ("jpeg".equalsIgnoreCase(format) || "jpg".equalsIgnoreCase(format));
                if (!formatMatches) {
                    throw corrupt();
                }
                reader.setInput(input, true, true);
                width = reader.getWidth(0);
                height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    throw corrupt();
                }
                if (width > YuejianConstants.NOTE_IMAGE_MAX_DIMENSION
                    || height > YuejianConstants.NOTE_IMAGE_MAX_DIMENSION
                    || (long) width * height > YuejianConstants.NOTE_IMAGE_MAX_PIXELS) {
                    throw YuejianApiException.validationFailed(
                        "图片尺寸超出限制：每边最多 4096 像素，总计最多 1600 万像素");
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null) {
                    throw corrupt();
                }
            } finally {
                reader.dispose();
            }
        } catch (YuejianApiException e) {
            throw e;
        } catch (Exception e) {
            throw corrupt();
        }

        String hash = sha256(bytes);
        String key = hash.substring(0, 2) + "/" + hash + ".bin";
        Path root = mediaRoot();
        Path dir = root.resolve(hash.substring(0, 2)).normalize();
        Path target = root.resolve(key).normalize();
        if (!dir.startsWith(root) || !target.startsWith(root)) {
            throw YuejianApiException.internal("图片存储路径不合法", new IllegalStateException("storage path escaped root"));
        }
        boolean createdNew = false;
        try {
            Files.createDirectories(dir);
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Path temp = Files.createTempFile(dir, "upload-", ".tmp");
                try {
                    Files.write(temp, bytes, StandardOpenOption.TRUNCATE_EXISTING);
                    Files.move(temp, target);
                    createdNew = true;
                } catch (FileAlreadyExistsException alreadyShared) {
                    createdNew = false;
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        } catch (IOException e) {
            log.error("私有图片写入失败：原因={}", e.getClass().getSimpleName());
            throw YuejianApiException.internal("图片保存失败，请稍后重试", e);
        }
        return new StoredImage(bytes, mime, width, height, hash, key, createdNew);
    }

    private void cleanupNewFile(StoredImage stored) {
        if (!stored.createdNew()) {
            return;
        }
        try {
            Files.deleteIfExists(mediaRoot().resolve(stored.storageKey()));
        } catch (IOException | RuntimeException e) {
            log.warn("私有图片记录创建失败后清理文件失败：原因={}", e.getClass().getSimpleName());
        }
    }

    private Path mediaRoot() {
        Path plugins = pluginsRoot.get();
        if (plugins == null) {
            throw YuejianApiException.internal("图片存储目录不可用", new IllegalStateException("plugins root missing"));
        }
        return plugins.resolve("data").resolve(YuejianConstants.PLUGIN_NAME).resolve("media")
            .toAbsolutePath().normalize();
    }

    private static Mono<Void> supported(YuejianEntry entry) {
        return isSupported(entry) ? Mono.empty()
            : Mono.error(new YuejianApiException(ApiErrorCode.CAPABILITY_UNAVAILABLE,
                "仅 BOOK/ALBUM 支持私人笔记"));
    }

    private static boolean isSupported(YuejianEntry entry) {
        String type = entry == null || entry.getSpec() == null ? null : entry.getSpec().getSourceType();
        return "BOOK".equals(type) || "ALBUM".equals(type);
    }

    private static boolean hasPngMagic(byte[] bytes) {
        if (bytes.length < PNG_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (bytes[i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasJpegMagic(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8
            && (bytes[2] & 0xff) == 0xff;
    }

    private static YuejianApiException corrupt() {
        return YuejianApiException.validationFailed("图片文件已损坏或无法识别，仅支持有效的 PNG 或 JPEG 图片");
    }

    private static YuejianApiException tooLarge() {
        return new YuejianApiException(ApiErrorCode.CONTENT_TOO_LARGE,
            "单张图片不能超过 5 MiB，请压缩后重试");
    }

    private static YuejianApiException imageNotFound() {
        return YuejianApiException.notFound("图片不存在");
    }

    static String newMediaId() {
        byte[] random = new byte[16];
        RANDOM.nextBytes(random);
        return "med_" + HexFormat.of().formatHex(random);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK", e);
        }
    }
}
