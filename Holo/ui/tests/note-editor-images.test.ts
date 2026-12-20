import { beforeEach, describe, expect, it, vi } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import {
  PRIVATE_IMAGE_MAX_BYTES,
  classifyImageHtml,
  imageUploadErrorMessage,
  isAllowedImageSrc,
  isSupportedImageFile,
  normalizePrivateImageAttrs,
  privateImageMarkup,
  usePrivateNoteEditor,
} from "../src/console/private-note-editor-logic";
vi.mock("@halo-dev/richtext-editor", () => ({
  Node: { create: (options: Record<string, unknown>) => options },
  mergeAttributes: (...attrs: Record<string, unknown>[]) => Object.assign({}, ...attrs),
}));
import { createPrivateImageNode, safeImageRenderAttributes } from "../src/console/private-note-image-node";
import * as api from "../src/shared/api";
import type { PrivateNoteImage } from "../src/shared/contract";
import { RequestAbortedError, YuejianApiError } from "../src/shared/http";

const ENTRY_A = "e-" + "a".repeat(64);
const ENTRY_B = "e-" + "b".repeat(64);
const PRIVATE_URL = "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/" + ENTRY_A + "/images/med_" + "c".repeat(32);

function fakeFile(name: string, type: string): File {
  return new File([new Uint8Array([1, 2, 3])], name, { type });
}

function uploaded(entryId = ENTRY_A, url = PRIVATE_URL): PrivateNoteImage {
  return {
    mediaId: "med_" + "c".repeat(32), entryId, relativeUrl: url, width: 320, height: 240,
    mimeType: "image/png", byteSize: 100, createdAt: "2026-12-20T00:00:00Z",
  };
}

function envelope(data: unknown) {
  return { data, meta: { timestamp: "2026-12-20T00:00:00Z", requestId: "req-img" } } as never;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

describe("私人笔记图片地址白名单（与后端 HtmlSafety 同规则）", () => {
  it("接受安全 http/https 外链与本站私有媒体路径", () => {
    expect(isAllowedImageSrc("https://cdn.example.com/a.png")).toBe(true);
    expect(isAllowedImageSrc("http://cdn.example.com/a.jpg?w=1")).toBe(true);
    expect(isAllowedImageSrc(PRIVATE_URL)).toBe(true);
  });

  it("拒绝危险协议、协议相对地址、凭据、公开附件与其他相对路径", () => {
    for (const bad of [
      "", " ", "javascript:alert(1)", "data:image/png;base64,iVBORw0KGgo=", "blob:https://x/1",
      "file:///etc/passwd", "//evil.example/x.png", "\\\\evil.example\\x.png",
      "/upload/2026/12/a.png", "/apis/api.yuejian.tuchuan.xyz/v1alpha1/public-files/x",
      "https://user:pass@cdn.example.com/a.png", "https://cdn.example.com/a b.png",
      "https://cdn.example.com\\a.png", "https://cdn.example.com/\"x", " https://cdn.example.com/a.png",
      "https://cdn.example.com/a.png\u000a", "ftp://cdn.example.com/a.png", "https:///nohost.png",
      PRIVATE_URL + "?x=1", PRIVATE_URL.replace("med_", "med-"), PRIVATE_URL.replace("e-", "e-x"),
      "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/" + ENTRY_A + "/images/med_" + "Z".repeat(32),
    ]) {
      expect(isAllowedImageSrc(bad), bad).toBe(false);
    }
    expect(isAllowedImageSrc(null)).toBe(false);
    expect(isAllowedImageSrc(123)).toBe(false);
  });

  it("输出图片标签只含白名单属性，无 style/事件", () => {
    expect(privateImageMarkup({ src: "https://cdn.example.com/a.png", alt: "图\"<>&", width: 600, height: 400 }))
      .toBe('<img src="https://cdn.example.com/a.png" alt="图&quot;&lt;&gt;&amp;" width="600" height="400">');
    expect(privateImageMarkup({ src: "javascript:alert(1)" })).toBe("");
    expect(normalizePrivateImageAttrs({ src: "https://cdn.example.com/a.png", width: 0, height: 99999 }))
      .toEqual({ src: "https://cdn.example.com/a.png" });
    expect(normalizePrivateImageAttrs({ src: PRIVATE_URL, width: 4096, height: 1, title: "t" }))
      .toEqual({ src: PRIVATE_URL, width: 4096, height: 1, title: "t" });
  });

  it("自建图片节点：图名/内联原子属性、只解析 img[src] 且非法 src 不解析、renderHTML 仅输出安全属性", () => {
    const node = createPrivateImageNode() as {
      name: string; inline: boolean; atom: boolean;
      addAttributes: () => Record<string, { parseHTML: (el: Element) => unknown }>;
      parseHTML: () => { tag: string; getAttrs: (el: Element) => false | null }[];
      renderHTML: (ctx: { node: { attrs: Record<string, unknown> } }) => unknown;
    };
    expect(node.name).toBe("yuejianImage");
    expect(node.inline).toBe(true);
    expect(node.atom).toBe(true);
    const fakeEl = (src: string | null) => ({ getAttribute: (name: string) => (name === "src" ? src : name === "width" ? "0" : null) }) as unknown as Element;
    expect(node.parseHTML()).toHaveLength(1);
    expect(node.parseHTML()[0].tag).toBe("img[src]");
    expect(node.parseHTML()[0].getAttrs(fakeEl("javascript:alert(1)"))).toBe(false);
    expect(node.parseHTML()[0].getAttrs(fakeEl("https://cdn.example.com/a.png"))).toBeNull();
    expect(node.parseHTML()[0].getAttrs(fakeEl(PRIVATE_URL))).toBeNull();
    const attrs = node.addAttributes();
    expect(Object.keys(attrs).sort()).toEqual(["alt", "height", "src", "title", "width"]);
    expect(attrs.width.parseHTML(fakeEl("https://cdn.example.com/a.png"))).toBeNull();
    expect(node.renderHTML({ node: { attrs: { src: "https://cdn.example.com/a.png", width: 100, height: 50, alt: "图" } } }))
      .toEqual(["img", { src: "https://cdn.example.com/a.png", alt: "图", width: "100", height: "50" }]);
    const unsafe = node.renderHTML({ node: { attrs: { src: "javascript:alert(1)" } } });
    expect(JSON.stringify(unsafe)).not.toContain("javascript:");
    expect(JSON.stringify(node.renderHTML({ node: { attrs: { src: "https://cdn.example.com/a.png", style: "x", onclick: "x" } } })))
      .not.toContain("style").not.toContain("onclick");
    expect(PRIVATE_IMAGE_MAX_BYTES).toBeGreaterThan(0);
  });

  it("节点渲染属性同样过滤：src 非法时不输出 img，宽度非整数或越界被忽略", () => {
    expect(safeImageRenderAttributes({ src: "https://cdn.example.com/a.png", alt: "a", width: "640", height: "0", style: "x", onclick: "x" }))
      .toEqual({ src: "https://cdn.example.com/a.png", alt: "a", width: "640" });
    expect(safeImageRenderAttributes({ src: "javascript:alert(1)" })).toBeNull();
    expect(safeImageRenderAttributes({ src: PRIVATE_URL })).toEqual({ src: PRIVATE_URL });
  });

  it("本地文件仅 PNG/JPEG 可直接上传，其余图片格式明确提示", () => {
    expect(isSupportedImageFile({ type: "image/png", name: "a.png" })).toBe(true);
    expect(isSupportedImageFile({ type: "image/jpeg", name: "a.jpg" })).toBe(true);
    expect(isSupportedImageFile({ type: "", name: "a.JPEG" })).toBe(true);
    expect(isSupportedImageFile({ type: "image/gif", name: "a.gif" })).toBe(false);
    expect(isSupportedImageFile({ type: "image/webp", name: "a.webp" })).toBe(false);
    expect(isSupportedImageFile({ type: "image/svg+xml", name: "a.svg" })).toBe(false);
    expect(isSupportedImageFile({ type: "text/plain", name: "a.txt" })).toBe(false);
  });

  it("粘贴 HTML：安全外链/私有地址放行，data: 与危险地址/公开附件被拦截", () => {
    expect(classifyImageHtml("<p>纯文本</p>")).toEqual({ hasImage: false, blocked: false, message: "" });
    expect(classifyImageHtml('<p><img src="https://cdn.example.com/a.png"></p>').blocked).toBe(false);
    expect(classifyImageHtml('<p><img src="' + PRIVATE_URL + '"></p>').blocked).toBe(false);
    for (const bad of [
      '<img src="data:image/png;base64,iVBORw0KGgo=">',
      '<img src="javascript:alert(1)">',
      '<img src="/upload/2026/a.png">',
      '<img src="//evil.example/a.png">',
      '<img src="https://user:pass@evil.example/a.png">',
      "<img>",
    ]) {
      const verdict = classifyImageHtml(bad);
      expect(verdict.hasImage, bad).toBe(true);
      expect(verdict.blocked, bad).toBe(true);
      expect(verdict.message).not.toBe("");
    }
    expect(classifyImageHtml('<img src="https://cdn.example.com/a.png?a=1&amp;b=2">').blocked).toBe(false);
  });

  it("上传错误映射为可读提示并区分取消（不弹提示）", () => {
    const err = (code: string, message: string, status = 400) => new YuejianApiError({ code: code as never, status, retryable: false, requestId: null, message });
    expect(imageUploadErrorMessage(new RequestAbortedError())).toBe("");
    expect(imageUploadErrorMessage(err("CONTENT_TOO_LARGE", "单张图片不能超过 5 MiB，请压缩后重试", 413))).toContain("5 MiB");
    expect(imageUploadErrorMessage(err("VALIDATION_FAILED", "仅支持 PNG 或 JPEG 图片"))).toContain("PNG");
    expect(imageUploadErrorMessage(err("CSRF_REJECTED", "x", 403))).toContain("刷新页面");
    expect(imageUploadErrorMessage(err("OWNER_REQUIRED", "x", 403))).toContain("主人");
    expect(imageUploadErrorMessage(err("CLIENT_NETWORK", "x", 0))).toContain("x");
    expect(imageUploadErrorMessage("oops")).toBe("图片上传失败，请稍后重试");
    expect(imageUploadErrorMessage(new Error("fail"))).toBe("fail");
    expect(PRIVATE_IMAGE_MAX_BYTES).toBe(5 * 1024 * 1024);
  });
});

describe("图片上传：multipart 请求与编辑器插入", () => {
  beforeEach(() => vi.restoreAllMocks());

  it("multipart 请求不手设 Content-Type、不 JSON 序列化，带 CSRF、同源 Cookie、manual redirect", async () => {
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(new Response(
      JSON.stringify(envelope(uploaded())), { status: 201, headers: { "Content-Type": "application/json" } }));
    const file = new File([new Uint8Array([1, 2, 3])], "测试.png", { type: "image/png" });
    await api.uploadPrivateNoteImage(ENTRY_A, file, { csrfToken: "csrf-1" });
    const [url, init] = fetchSpy.mock.calls[0];
    expect(url).toBe("/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/" + ENTRY_A + "/images");
    expect(init?.method).toBe("POST");
    expect(init?.credentials).toBe("same-origin");
    expect(init?.redirect).toBe("manual");
    expect((init?.body as FormData).get("file")).toBeInstanceOf(File);
    expect(((init?.body as FormData).get("file") as File).name).toBe("测试.png");
    const headers = init?.headers as Headers;
    expect(headers.get("X-Yuejian-CSRF")).toBe("csrf-1");
    expect(headers.get("Content-Type")).toBeNull();
    expect(typeof init?.body).not.toBe("string");
  });

  it("multipart 错误按插件错误信封规范化（413/400/401）", async () => {
    for (const [status, code] of [[413, "CONTENT_TOO_LARGE"], [400, "VALIDATION_FAILED"], [401, "LOGIN_REQUIRED"]] as const) {
      vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(new Response(JSON.stringify({
        error: { code, message: "msg-" + code, retryable: false, requestId: "r" },
      }), { status, headers: { "Content-Type": "application/json" } }));
      await expect(api.uploadPrivateNoteImage(ENTRY_A, fakeFile("a.png", "image/png"), { csrfToken: "t" }))
        .rejects.toMatchObject({ code, status, message: "msg-" + code });
    }
  });

  it("multipart 遇到登录 302/opaque 响应视为 LOGIN_REQUIRED，不当作成功", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce({ ok: false, status: 0, type: "opaqueredirect" } as Response);
    await expect(api.uploadPrivateNoteImage(ENTRY_A, fakeFile("a.png", "image/png"), { csrfToken: "t" }))
      .rejects.toMatchObject({ code: "LOGIN_REQUIRED", status: 302 });
  });

  it("选中条目后插入安全外链/私有图片：标记 dirty、无 style/事件属性、不合法提示且不插入", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(envelope({
      entryId: ENTRY_A, exists: true, title: "t", bodyHtml: "<p>前</p>", markdown: "", revision: "1",
    }));
    vi.spyOn(api, "getEntry").mockResolvedValue(envelope({ entry: { title: "书", author: "人" } }));
    const controller = usePrivateNoteEditor({ csrfToken: "csrf-1" });
    await controller.selectEntry(ENTRY_A, { title: "书" });
    expect(await controller.insertImage({ src: PRIVATE_URL, width: 320, height: 240 })).toBe(true);
    expect(controller.bodyHtml.value).toBe('<p>前</p><img src="' + PRIVATE_URL + '" width="320" height="240">');
    expect(controller.dirty.value).toBe(true);
    expect(controller.bodyHtml.value).not.toMatch(/style=|onerror|class=/);
    expect(await controller.insertImage({ src: "data:image/png;base64,xxx" })).toBe(false);
    expect(controller.imageBlockedMessage.value).toContain("不安全");
    expect(controller.bodyHtml.value).not.toContain("data:image");
  });

  it("上传本地 PNG：成功后才插入私有地址并标脏，地址仅来自服务端返回且不涉及 /upload/", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(envelope({ entryId: ENTRY_A, exists: true, title: "", bodyHtml: "", markdown: "", revision: null }));
    vi.spyOn(api, "getEntry").mockResolvedValue(envelope({ entry: { title: "书" } }));
    const up = vi.spyOn(api, "uploadPrivateNoteImage").mockImplementation(async (entryId, file) => {
      expect(entryId).toBe(ENTRY_A);
      return envelope(uploaded(entryId, PRIVATE_URL.replace(ENTRY_A, entryId)));
    });
    const controller = usePrivateNoteEditor({ csrfToken: "csrf-1" });
    await controller.selectEntry(ENTRY_A, { title: "书" });
    // 富文本注入器可接管插入（返回 true 时不直接改 bodyHtml，由编辑器回调写入）
    let gotHtml = "";
    controller.setImageInserter((html) => { gotHtml = html; return true; });
    await controller.uploadImageFiles([fakeFile("我的 图.png", "image/png")]);
    expect(up).toHaveBeenCalledTimes(1);
    expect(gotHtml).toBe('<img src="' + PRIVATE_URL + '" alt="我的 图" width="320" height="240">');
    expect(controller.dirty.value).toBe(true);
    expect(controller.uploadingImageCount.value).toBe(0);
    expect(controller.bodyHtml.value).not.toContain("/upload/");
  });

  it("不支持格式的图片不上传并提示；PNG/JPEG 以外（GIF等）不会插入", async () => {
    const up = vi.spyOn(api, "uploadPrivateNoteImage");
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    controller.selectedEntryId.value = ENTRY_A;
    await controller.uploadImageFiles([fakeFile("a.gif", "image/gif"), fakeFile("a.webp", "image/webp")]);
    expect(up).not.toHaveBeenCalled();
    expect(controller.imageBlockedMessage.value).toContain("仅支持 PNG 或 JPEG");
    expect(controller.bodyHtml.value).toBe("");
  });

  it("上传失败（413/400/网络/取消）保留正文、不插入、且解除上传中状态", async () => {
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    controller.selectedEntryId.value = ENTRY_A;
    controller.bodyHtml.value = "<p>已有内容</p>";
    vi.spyOn(api, "uploadPrivateNoteImage").mockRejectedValueOnce(new YuejianApiError({
      code: "CONTENT_TOO_LARGE", status: 413, retryable: false, requestId: null, message: "单张图片不能超过 5 MiB，请压缩后重试",
    }));
    await controller.uploadImageFiles([fakeFile("big.png", "image/png")]);
    expect(controller.bodyHtml.value).toBe("<p>已有内容</p>");
    expect(controller.imageBlockedMessage.value).toContain("5 MiB");
    expect(controller.uploadingImageCount.value).toBe(0);

    vi.spyOn(api, "uploadPrivateNoteImage").mockRejectedValueOnce(new YuejianApiError({
      code: "VALIDATION_FAILED", status: 400, retryable: false, requestId: null, message: "仅支持 PNG 或 JPEG 图片",
    }));
    await controller.uploadImageFiles([fakeFile("fake.png", "image/png")]);
    expect(controller.bodyHtml.value).toBe("<p>已有内容</p>");
    expect(controller.imageBlockedMessage.value).toBe("仅支持 PNG 或 JPEG 图片");
    expect(controller.uploadingImageCount.value).toBe(0);

    vi.spyOn(api, "uploadPrivateNoteImage").mockRejectedValueOnce(new RequestAbortedError());
    await controller.uploadImageFiles([fakeFile("a.png", "image/png")]);
    expect(controller.uploadingImageCount.value).toBe(0);
  });

  it("预检超过 5 MiB 的本地文件不发请求", async () => {
    const up = vi.spyOn(api, "uploadPrivateNoteImage");
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    controller.selectedEntryId.value = ENTRY_A;
    await controller.uploadImageFiles([{ name: "huge.png", type: "image/png", size: PRIVATE_IMAGE_MAX_BYTES + 1 } as unknown as File]);
    expect(up).not.toHaveBeenCalled();
    expect(controller.imageBlockedMessage.value).toContain("5 MiB");
  });

  it("上传中禁止保存与覆盖（含重试），输入保留且不发保存请求", async () => {
    const saveSpy = vi.spyOn(api, "savePrivateNote");
    const pending = deferred<never>();
    vi.spyOn(api, "uploadPrivateNoteImage").mockReturnValue(pending.promise as never);
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    controller.selectedEntryId.value = ENTRY_A;
    controller.bodyHtml.value = "<p>正文</p>";
    const task = controller.uploadImageFiles([fakeFile("a.png", "image/png")]);
    expect(controller.uploadingImageCount.value).toBe(1);
    expect(await controller.save()).toBe(false);
    expect(controller.errorMessage.value).toBe("图片仍在上传，请稍候再保存");
    expect(await controller.retrySave()).toBe(false);
    expect(await controller.overwriteServerVersion()).toBe(false);
    expect(saveSpy).not.toHaveBeenCalled();
    expect(controller.bodyHtml.value).toBe("<p>正文</p>");
    pending.reject(new RequestAbortedError());
    await task;
    expect(controller.uploadingImageCount.value).toBe(0);
  });

  it("粘贴/拖入图片文件：立即阻止默认行为、支持格式走异步上传并在成功后插入", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(envelope({ entryId: ENTRY_A, exists: true, title: "", bodyHtml: "", markdown: "", revision: null }));
    vi.spyOn(api, "getEntry").mockResolvedValue(envelope({ entry: { title: "书" } }));
    const up = vi.spyOn(api, "uploadPrivateNoteImage").mockResolvedValue(envelope(uploaded()));
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    await controller.selectEntry(ENTRY_A, { title: "书" });
    const ev = { preventDefault: vi.fn(), clipboardData: { files: [fakeFile("paste.png", "image/png")], getData: () => "" } } as unknown as ClipboardEvent;
    expect(controller.handlePaste(ev)).toBe(true);
    expect(ev.preventDefault).toHaveBeenCalled();
    await vi.waitFor(() => expect(controller.dirty.value).toBe(true));
    expect(up).toHaveBeenCalledTimes(1);
    expect(controller.bodyHtml.value).toContain('<img src="' + PRIVATE_URL + '"');
    expect(controller.uploadingImageCount.value).toBe(0);

    const drop = { preventDefault: vi.fn(), dataTransfer: { files: [fakeFile("drop.jpg", "image/jpeg")], getData: () => "" } } as unknown as DragEvent;
    const did = controller.handleDrop(drop);
    expect(did).toBe(true);
    expect(drop.preventDefault).toHaveBeenCalled();
    await vi.waitFor(() => expect(up).toHaveBeenCalledTimes(2));
  });

  it("粘贴危险 HTML 图片立即提示并阻止；安全外链交给编辑器解析（不阻止）", () => {
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    controller.selectedEntryId.value = ENTRY_A;
    const bad = { preventDefault: vi.fn(), clipboardData: { files: [], getData: () => '<img src="data:image/png;base64,xxx">' } } as unknown as ClipboardEvent;
    expect(controller.handlePaste(bad)).toBe(true);
    expect(bad.preventDefault).toHaveBeenCalled();
    expect(controller.imageBlockedMessage.value).toContain("data: 内嵌图片");
    const good = { preventDefault: vi.fn(), clipboardData: { files: [], getData: () => '<img src="https://cdn.example.com/a.png">' } } as unknown as ClipboardEvent;
    expect(controller.handlePaste(good)).toBe(false);
    expect(good.preventDefault).not.toHaveBeenCalled();
    expect(controller.insertImage({ src: "https://cdn.example.com/a.png" })).toBe(true);
  });

  it("切换条目时取消在途上传：A 的迟到结果不插入 B，也不解除 B 的上传状态", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue(envelope({ entry: { title: "书" } }));
    vi.spyOn(api, "getPrivateNote").mockImplementation(async (entryId: string) => envelope({ entryId, exists: true, title: "", bodyHtml: "", markdown: "", revision: null }));
    const pending = deferred<never>();
    const up = vi.spyOn(api, "uploadPrivateNoteImage").mockImplementation(async (entryId: string, _file: File, _owner, token) => {
      if (entryId === ENTRY_A) {
        // 模拟 A 请求已发出后、取消前就忽略了 AbortSignal 并迟到返回成功
        return pending.promise;
      }
      expect(token?.signal.aborted).toBe(false);
      return envelope(uploaded(entryId, PRIVATE_URL.replace(ENTRY_A, ENTRY_B)));
    });
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    await controller.selectEntry(ENTRY_A, { title: "书" });
    const first = controller.uploadImageFiles([fakeFile("a.png", "image/png")]);
    expect(controller.uploadingImageCount.value).toBe(1);
    await controller.selectEntry(ENTRY_B, { title: "书" });
    await controller.uploadImageFiles([fakeFile("b.png", "image/png")]);
    expect(up).toHaveBeenCalledTimes(2);
    expect(controller.bodyHtml.value).toContain(ENTRY_B);
    const before = controller.bodyHtml.value;
    pending.resolve(envelope(uploaded(ENTRY_A)));
    await first;
    expect(controller.bodyHtml.value).toBe(before);
    expect(controller.bodyHtml.value).not.toContain(ENTRY_A + "/images");
    expect(controller.uploadingImageCount.value).toBe(0);
  });

  it("取消上传后：卸载/重载场景不写入结果，并清除上传中计数", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue(envelope({ entry: { title: "书" } }));
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(envelope({ entryId: ENTRY_A, exists: true, title: "", bodyHtml: "<p>服务端</p>", markdown: "", revision: "1" }));
    const pending = deferred<never>();
    vi.spyOn(api, "uploadPrivateNoteImage").mockReturnValue(pending.promise as never);
    const controller = usePrivateNoteEditor({ csrfToken: "t" });
    await controller.selectEntry(ENTRY_A, { title: "书" });
    const task = controller.uploadImageFiles([fakeFile("a.png", "image/png")]);
    expect(controller.uploadingImageCount.value).toBe(1);
    controller.cancelImageUploads();
    expect(controller.uploadingImageCount.value).toBe(0);
    pending.resolve(envelope(uploaded()));
    await task;
    expect(controller.bodyHtml.value).toBe("<p>服务端</p>");
    expect(controller.dirty.value).toBe(false);
    expect(controller.uploadingImageCount.value).toBe(0);
  });

  it("源码守护：仍禁用宿主持久图片/上传扩展，自建节点通过 customExtensions 注入，Vue 只保留一层粘贴/拖拽处理并支持卸载取消", () => {
    const root = resolve(import.meta.dirname, "..");
    const vue = readFileSync(resolve(root, "src/console/PrivateNoteEditor.vue"), "utf8");
    const node = readFileSync(resolve(root, "src/console/private-note-image-node.ts"), "utf8");
    expect(vue).toContain('createPrivateImageNode()');
    expect(vue).toContain("customExtensions:");
    expect(vue).toContain("accept=\"image/png,image/jpeg\"");
    expect(vue).not.toContain("本批次不支持");
    expect((vue.match(/@paste=/g) ?? []).length).toBe(0);
    expect((vue.match(/@drop=/g) ?? []).length).toBe(0);
    expect(vue).toContain("onBeforeUnmount");
    expect(vue).toContain("cancelImageUploads");
    expect(vue).not.toContain("ImageView");
    expect(node).not.toContain("Attachment");
    expect(node).not.toContain("/upload/");
    expect(node).not.toContain("attachmentId");
    expect(node).not.toContain("fetch(");
    expect(node).toContain('name: "yuejianImage"');
    expect(node).not.toContain("addNodeView");
  });
});
