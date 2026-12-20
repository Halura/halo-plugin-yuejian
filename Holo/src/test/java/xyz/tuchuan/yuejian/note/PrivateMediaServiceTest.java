package xyz.tuchuan.yuejian.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.stubbing.Answer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.codec.multipart.Part;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.plugin.PluginsRootGetter;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianMedia;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

@DisplayName("私人笔记私有图片：真实格式、大小、归属与存储")
class PrivateMediaServiceTest {

    @TempDir
    Path tempDir;

    private ReactiveExtensionClient client;
    private EntryRepository entries;
    private PrivateMediaService service;
    private final String entryId = "e-" + "a".repeat(64);
    private final String owner = "owner";

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        entries = mock(EntryRepository.class);
        PluginsRootGetter root = () -> tempDir;
        service = new PrivateMediaService(client, entries, root);
        YuejianEntry entry = entry("BOOK");
        when(entries.require(entryId)).thenReturn(Mono.just(entry));
        org.mockito.Mockito.doAnswer(invocation -> Mono.just(invocation.getArgument(0)))
            .when(client).create(any());
    }

    private static YuejianEntry entry(String type) {
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName("e-" + "a".repeat(64));
        entry.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(type);
        entry.setSpec(spec);
        return entry;
    }

    private static YuejianEntry entryOnly(String name) {
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        entry.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType("BOOK");
        entry.setSpec(spec);
        return entry;
    }

    private static Part part(String field, byte[] bytes) {
        Part part = mock(Part.class);
        when(part.name()).thenReturn(field);
        when(part.headers()).thenReturn(new HttpHeaders());
        when(part.content()).thenReturn(Flux.defer(() -> Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(bytes))));
        return part;
    }

    private static byte[] image(String format, int width, int height) throws IOException {
        BufferedImage img = new BufferedImage(width, height,
            "png".equals(format) ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.ORANGE);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(img, format, out)).isTrue();
        return out.toByteArray();
    }

    private YuejianApiException uploadError(Part part, String who) {
        try {
            service.upload(entryId, who, part).block();
            throw new AssertionError("expected upload to fail");
        } catch (YuejianApiException e) {
            return e;
        }
    }

    @Test
    void uploadsPngToPrivatePluginsDirectoryAndReadsOwnBytesBack() throws Exception {
        byte[] png = image("png", 3, 2);
        var uploaded = service.upload(entryId, owner, part("file", png)).block();

        assertThat(uploaded.mimeType()).isEqualTo("image/png");
        assertThat(uploaded.width()).isEqualTo(3);
        assertThat(uploaded.height()).isEqualTo(2);
        assertThat(uploaded.byteSize()).isEqualTo(png.length);
        assertThat(uploaded.mediaId()).matches("med_[0-9a-f]{32}");
        assertThat(uploaded.relativeUrl()).isEqualTo(PrivateMediaService.relativeUrl(entryId, uploaded.mediaId()));
        Path stored = tempDir.resolve("data").resolve("plugin-yuejian").resolve("media")
            .resolve(PrivateMediaService.sha256(png).substring(0, 2))
            .resolve(PrivateMediaService.sha256(png) + ".bin");
        assertThat(stored).exists();
        assertThat(Files.readAllBytes(stored)).isEqualTo(png);
        assertThat(tempDir.resolve("public")).doesNotExist();
        assertThat(uploaded.toString()).doesNotContain("storageKey").doesNotContain(owner);
        assertThat(png.length).isLessThan(1024 * 1024);
        assertThat(Files.size(stored)).isEqualTo(png.length);

        // 数据只落在私有目录；元数据记录绑定 owner/entryId，不回显给前端不必要字段
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<YuejianMedia> captor = org.mockito.ArgumentCaptor.forClass(YuejianMedia.class);
        org.mockito.Mockito.verify(client).create(captor.capture());
        YuejianMedia record = captor.getValue();
        assertThat(record.getMetadata().getName()).isEqualTo(uploaded.mediaId());
        assertThat(record.getSpec().getEntryId()).isEqualTo(entryId);
        assertThat(record.getSpec().getOwnerUsername()).isEqualTo(owner);
        assertThat(record.getSpec().getStorageKey()).matches("[0-9a-f]{2}/[0-9a-f]{64}\\.bin");
        when(client.fetch(YuejianMedia.class, uploaded.mediaId())).thenReturn(Mono.just(record));

        var file = service.read(entryId, uploaded.mediaId(), owner).block();
        assertThat(file.bytes()).isEqualTo(png);
        assertThat(file.mimeType()).isEqualTo("image/png");
    }

    @Test
    void jpegIsDetectedByRealBytesEvenWhenDeclaredAsPngAndFilenameIsIgnored() throws Exception {
        byte[] jpg = image("jpg", 4, 3);
        Part part = mock(Part.class);
        when(part.name()).thenReturn("file");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.IMAGE_PNG);
        headers.set("Content-Disposition", "form-data; name=\"file\"; filename=\"../../evil.svg\"");
        when(part.headers()).thenReturn(headers);
        when(part.content()).thenReturn(Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(jpg)));

        var uploaded = service.upload(entryId, owner, part).block();
        assertThat(uploaded.mimeType()).isEqualTo("image/jpeg");
        assertThat(uploaded.width()).isEqualTo(4);
        assertThat(uploaded.height()).isEqualTo(3);
    }

    @Test
    void rejectsWrongFieldNonBookUnknownEntryAndTooLargeOrTooBigDimensions() throws Exception {
        byte[] png = image("png", 2, 2);
        assertThat(uploadError(part("avatar", png), owner).code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        YuejianEntry noteOnly = entry("NOTE");
        when(entries.require(eq("e-" + "b".repeat(64)))).thenReturn(Mono.just(noteOnly));
        assertThatThrownBy(() -> service.upload("e-" + "b".repeat(64), owner, part("file", png)).block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(e -> assertThat(((YuejianApiException) e).code()).isEqualTo(ApiErrorCode.CAPABILITY_UNAVAILABLE));

        when(entries.require(eq("e-" + "c".repeat(64)))).thenReturn(Mono.error(YuejianApiException.notFound("条目不存在")));
        assertThatThrownBy(() -> service.upload("e-" + "c".repeat(64), owner, part("file", png)).block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(e -> assertThat(((YuejianApiException) e).code()).isEqualTo(ApiErrorCode.NOT_FOUND));

        byte[] tooBig = new byte[YuejianConstants.NOTE_IMAGE_MAX_BYTES + 1];
        assertThat(uploadError(part("file", tooBig), owner).code()).isEqualTo(ApiErrorCode.CONTENT_TOO_LARGE);

        byte[] wide = image("png", 4097, 1);
        assertThat(uploadError(part("file", wide), owner).code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        byte[] tall = image("png", 1, 4097);
        assertThat(uploadError(part("file", tall), owner).code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        // 5000 x 4000 总像素超限（虽然每边都 <= 4096? 这里用 4096x3907 检验边界）
        byte[] pixels = image("png", 4096, 3907);
        assertThat(uploadError(part("file", pixels), owner).code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void rejectsEmptyDisguisedCorruptAndUnsupportedImagesWithoutWritingFiles() throws Exception {
        for (byte[] bad : List.of(
            new byte[0],
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8),
            "<html><img src=x onerror=alert(1)></html>".getBytes(StandardCharsets.UTF_8),
            "%PDF-1.4 not a picture".getBytes(StandardCharsets.UTF_8),
            image("gif", 2, 2),
            "RIFFxxxxWEBPVP8 ".getBytes(StandardCharsets.UTF_8),
            new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0},
            Arrays.copyOf(image("png", 40, 40), image("png", 40, 40).length / 2),
            new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9}
        )) {
            assertThat(uploadError(part("file", bad), owner).code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        assertThat(Files.exists(tempDir.resolve("data").resolve("plugin-yuejian").resolve("media"))).isFalse();
    }

    @Test
    void readRequiresOwnerEntryAndMediaBindingAndLiveRegularFile() throws Exception {
        byte[] png = image("png", 2, 2);
        var uploaded = service.upload(entryId, owner, part("file", png)).block();
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<YuejianMedia> captor = org.mockito.ArgumentCaptor.forClass(YuejianMedia.class);
        org.mockito.Mockito.verify(client).create(captor.capture());
        YuejianMedia record = captor.getValue();
        when(client.fetch(YuejianMedia.class, uploaded.mediaId())).thenReturn(Mono.just(record));
        when(client.fetch(YuejianMedia.class, "med_" + "f".repeat(32))).thenReturn(Mono.empty());

        String otherEntry = "e-" + "d".repeat(64);
        when(entries.require(otherEntry)).thenReturn(Mono.error(YuejianApiException.notFound("条目不存在")));
        when(entries.require(eq("e-" + "b".repeat(64)))).thenReturn(Mono.just(entryOnly("e-" + "b".repeat(64))));
        when(entries.require(eq("e-" + "d".repeat(64)))).thenReturn(Mono.error(YuejianApiException.notFound("条目不存在")));
        assertNotFound(() -> service.read(entryId, uploaded.mediaId(), "other").block());
        assertNotFound(() -> service.read("e-" + "d".repeat(64), uploaded.mediaId(), owner).block());
        assertNotFound(() -> service.read("e-" + "b".repeat(64), uploaded.mediaId(), owner).block());
        assertNotFound(() -> service.read("e-x", uploaded.mediaId(), owner).block());
        assertNotFound(() -> service.read(entryId, "med_x", owner).block());
        assertNotFound(() -> service.read(entryId, "med_" + "f".repeat(32), owner).block());
        assertNotFound(() -> service.read("../e-" + "a".repeat(64), uploaded.mediaId(), owner).block());
        assertNotFound(() -> service.read(entryId, "../../etc/passwd", owner).block());

        record.getMetadata().setDeletionTimestamp(Instant.now());
        assertNotFound(() -> service.read(entryId, uploaded.mediaId(), owner).block());
        record.getMetadata().setDeletionTimestamp(null);
        record.getSpec().setOwnerUsername("someone-else");
        assertNotFound(() -> service.read(entryId, uploaded.mediaId(), owner).block());
        record.getSpec().setOwnerUsername(owner);
        record.getSpec().setEntryId("e-" + "b".repeat(64));
        assertNotFound(() -> service.read(entryId, uploaded.mediaId(), owner).block());
        record.getSpec().setEntryId(entryId);
        record.getSpec().setStorageKey("../../outside.txt");
        assertNotFound(() -> service.read(entryId, uploaded.mediaId(), owner).block());
        record.getSpec().setStorageKey(PrivateMediaService.sha256(png).substring(0, 2) + "/" + PrivateMediaService.sha256(png) + ".bin");
        Path stored = tempDir.resolve("data").resolve("plugin-yuejian").resolve("media").resolve(record.getSpec().getStorageKey());
        Files.delete(stored);
        assertNotFound(() -> service.read(entryId, uploaded.mediaId(), owner).block());
    }

    private static void assertNotFound(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOf(YuejianApiException.class)
            .satisfies(e -> assertThat(((YuejianApiException) e).code()).isEqualTo(ApiErrorCode.NOT_FOUND));
    }

    @Test
    void sharedContentReusesPhysicalFileAndFailedCreateKeepsSharedFile() throws Exception {
        byte[] png = image("png", 2, 2);
        var first = service.upload(entryId, owner, part("file", png)).block();
        org.mockito.Mockito.doReturn(Mono.error(new RuntimeException("db down")))
            .when(client).create(any());
        assertThatThrownBy(() -> service.upload(entryId, owner, part("file", png)).block())
            .isInstanceOf(RuntimeException.class);
        Path stored = tempDir.resolve("data").resolve("plugin-yuejian").resolve("media")
            .resolve(PrivateMediaService.sha256(png).substring(0, 2)).resolve(PrivateMediaService.sha256(png) + ".bin");
        assertThat(stored).exists();
        assertThat(first.mediaId()).matches("med_[0-9a-f]{32}");
    }

    @Test
    void failedCreateCleansUpNewlyWrittenFile() throws Exception {
        org.mockito.Mockito.doReturn(Mono.error(new RuntimeException("db down")))
            .when(client).create(any());
        assertThatThrownBy(() -> service.upload(entryId, owner, part("file", image("png", 2, 2))).block())
            .isInstanceOf(RuntimeException.class);
        Path root = tempDir.resolve("data").resolve("plugin-yuejian").resolve("media");
        try (var files = Files.walk(root)) {
            assertThat(files.filter(Files::isRegularFile).count()).isZero();
        }
    }
}
