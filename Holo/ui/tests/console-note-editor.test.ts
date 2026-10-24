import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  detectImageInFiles,
  detectImageInHtml,
  usePrivateNoteEditor,
} from "../src/console/private-note-editor-logic";
import * as api from "../src/shared/api";
import { YuejianApiError } from "../src/shared/http";

describe("Console 笔记编辑器逻辑测试 (F05-6)", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  describe("图片阻断判定纯函数 (Q7 限制)", () => {
    it("detectImageInFiles 应正确识别常见图片 MIME 类型与后缀", () => {
      const pngFile = { type: "image/png", name: "test.png" } as File;
      const jpegFile = { type: "image/jpeg", name: "photo.jpg" } as File;
      const webpFile = { type: "", name: "picture.webp" } as File;
      const txtFile = { type: "text/plain", name: "notes.txt" } as File;
      const pdfFile = { type: "application/pdf", name: "doc.pdf" } as File;

      expect(detectImageInFiles([pngFile])).toBe(true);
      expect(detectImageInFiles([jpegFile])).toBe(true);
      expect(detectImageInFiles([webpFile])).toBe(true);
      expect(detectImageInFiles([txtFile])).toBe(false);
      expect(detectImageInFiles([pdfFile])).toBe(false);
      expect(detectImageInFiles([])).toBe(false);
      expect(detectImageInFiles(null)).toBe(false);
    });

    it("detectImageInHtml 应正确识别包含 <img> 标签或 data:image 数据", () => {
      expect(detectImageInHtml('<p>正常段落</p><img src="test.jpg" />')).toBe(true);
      expect(detectImageInHtml('<p>正常段落</p><IMG SRC="test.jpg">')).toBe(true);
      expect(detectImageInHtml('<p style="background: url(data:image/png;base64,xxx)">')).toBe(true);
      expect(detectImageInHtml("<p>纯文本没有任何图片标签</p><b>加粗</b>")).toBe(false);
      expect(detectImageInHtml("")).toBe(false);
    });
  });

  describe("笔记加载与保存流程", () => {
    it("选择条目时应成功读取笔记详情并填充 HTML 内容", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          title: "测试标题",
          bodyHtml: "<p>测试富文本内容</p>",
          markdown: "测试富文本内容",
          revision: "5",
          updatedAt: "2026-10-25T12:00:00Z",
        },
        meta: { timestamp: "2026-10-25T12:00:00Z", requestId: "req-1" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      await controller.selectEntry("book-123", { title: "书名 123", author: "作者 A" });

      expect(controller.selectedEntryId.value).toBe("book-123");
      expect(controller.entryTitle.value).toBe("书名 123");
      expect(controller.title.value).toBe("测试标题");
      expect(controller.bodyHtml.value).toBe("<p>测试富文本内容</p>");
      expect(controller.revision.value).toBe("5");
      expect(controller.noteExists.value).toBe(true);
      expect(controller.dirty.value).toBe(false);
    });

    it("保存成功时应发送 bodyHtml 并更新 revision 和状态提示", async () => {
      const saveSpy = vi.spyOn(api, "savePrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          title: "新标题",
          bodyHtml: "<h2>更新后的正文</h2>",
          markdown: "更新后的正文",
          revision: "6",
          updatedAt: "2026-10-25T12:01:00Z",
        },
        meta: { timestamp: "2026-10-25T12:01:00Z", requestId: "req-2" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "新标题";
      controller.bodyHtml.value = "<h2>更新后的正文</h2>";
      controller.revision.value = "5";

      const ok = await controller.save();

      expect(ok).toBe(true);
      expect(saveSpy).toHaveBeenCalledWith(
        "book-123",
        {
          title: "新标题",
          bodyHtml: "<h2>更新后的正文</h2>",
          expectedRevision: "5",
        },
        { csrfToken: "csrf-test" },
      );
      expect(controller.revision.value).toBe("6");
      expect(controller.statusMessage.value).toContain("保存成功");
      expect(controller.dirty.value).toBe(false);
    });
  });

  describe("409 版本冲突处理 (VERSION_CONFLICT 与墓碑)", () => {
    it("遇到 409 冲突时必须保留用户输入，进入 conflict 态并显示提示", async () => {
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: false,
          requestId: "req-409",
          message: "版本不匹配（当前版本：7）",
        }),
      );

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "我的本地修改标题";
      controller.bodyHtml.value = "<p>我的本地修改正文</p>";
      controller.revision.value = "5";

      const ok = await controller.save();

      expect(ok).toBe(false);
      expect(controller.conflict.value).toBe(true);
      expect(controller.conflictMessage.value).toBe("版本不匹配（当前版本：7）");
      // 验证未被清空或静默覆盖
      expect(controller.title.value).toBe("我的本地修改标题");
      expect(controller.bodyHtml.value).toBe("<p>我的本地修改正文</p>");
    });

    it("遇到墓碑 409（笔记正在删除）时识别墓碑提示", async () => {
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: false,
          requestId: "req-409-tomb",
          message: "笔记正在删除，请稍后重试",
        }),
      );

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.revision.value = "1";

      const ok = await controller.save();

      expect(ok).toBe(false);
      expect(controller.conflict.value).toBe(true);
      expect(controller.isTombstone.value).toBe(true);
      expect(controller.conflictMessage.value).toContain("笔记正在删除");
    });

    it("reloadServerVersion 应重新拉取服务端版本并覆盖本地编辑", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          title: "服务端最新标题",
          bodyHtml: "<p>服务端最新正文</p>",
          markdown: "服务端最新正文",
          revision: "7",
        },
        meta: { timestamp: "2026-10-25T12:05:00Z", requestId: "req-latest" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "我的本地未保存修改";
      controller.bodyHtml.value = "<p>我的本地未保存正文</p>";
      controller.conflict.value = true;

      await controller.reloadServerVersion();

      expect(controller.conflict.value).toBe(false);
      expect(controller.title.value).toBe("服务端最新标题");
      expect(controller.bodyHtml.value).toBe("<p>服务端最新正文</p>");
      expect(controller.revision.value).toBe("7");
      expect(controller.statusMessage.value).toContain("已重新加载服务端版本");
    });

    it("overwriteServerVersion 流程：先拉取最新 revision 再带最新 revision PUT 保存用户输入", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          title: "他人修改的标题",
          bodyHtml: "<p>他人修改的正文</p>",
          markdown: "他人修改的正文",
          revision: "8",
        },
        meta: { timestamp: "2026-10-25T12:06:00Z", requestId: "req-latest-rev" },
      });

      const saveSpy = vi.spyOn(api, "savePrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          title: "我要保留的本地标题",
          bodyHtml: "<p>我要保留的本地正文</p>",
          markdown: "我要保留的本地正文",
          revision: "9",
        },
        meta: { timestamp: "2026-10-25T12:06:01Z", requestId: "req-overwrite" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "我要保留的本地标题";
      controller.bodyHtml.value = "<p>我要保留的本地正文</p>";
      controller.revision.value = "5"; // 旧 revision
      controller.conflict.value = true;

      const ok = await controller.overwriteServerVersion();

      expect(ok).toBe(true);
      expect(saveSpy).toHaveBeenCalledWith(
        "book-123",
        {
          title: "我要保留的本地标题",
          bodyHtml: "<p>我要保留的本地正文</p>",
          expectedRevision: "8", // 携带服务端最新版本覆盖
        },
        { csrfToken: "csrf-test" },
      );
      expect(controller.conflict.value).toBe(false);
      expect(controller.revision.value).toBe("9");
      expect(controller.statusMessage.value).toContain("已保留当前输入并成功覆盖服务端版本");
    });
  });

  describe("413 正文超限与图片阻断提示", () => {
    it("遇到 413 CONTENT_TOO_LARGE 时应保留用户输入并在界面显示错误提示", async () => {
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "CONTENT_TOO_LARGE",
          status: 413,
          retryable: false,
          requestId: "req-413",
          message: "正文长度超出 512 KiB 上限",
        }),
      );

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.bodyHtml.value = "<p>超长正文内容...</p>";

      const ok = await controller.save();

      expect(ok).toBe(false);
      expect(controller.errorMessage.value).toContain("正文长度超出 512 KiB 上限");
      expect(controller.bodyHtml.value).toBe("<p>超长正文内容...</p>");
    });

    it("粘贴包含图片时应阻断并展示『本批次不支持图片』提示", () => {
      const controller = usePrivateNoteEditor();

      const mockEvent = {
        preventDefault: vi.fn(),
        clipboardData: {
          files: [{ type: "image/png", name: "paste.png" } as unknown as File],
          getData: vi.fn().mockReturnValue(""),
        },
      } as unknown as ClipboardEvent;

      const blocked = controller.handlePaste(mockEvent);

      expect(blocked).toBe(true);
      expect(mockEvent.preventDefault).toHaveBeenCalled();
      expect(controller.imageBlockedMessage.value).toBe("本批次不支持图片");

      controller.clearImageBlocked();
      expect(controller.imageBlockedMessage.value).toBe("");
    });

    it("拖拽图片文件进入时应阻断并展示『本批次不支持图片』提示", () => {
      const controller = usePrivateNoteEditor();

      const mockEvent = {
        preventDefault: vi.fn(),
        dataTransfer: {
          files: [{ type: "image/jpeg", name: "drop.jpg" } as unknown as File],
          getData: vi.fn().mockReturnValue(""),
        },
      } as unknown as DragEvent;

      const blocked = controller.handleDrop(mockEvent);

      expect(blocked).toBe(true);
      expect(mockEvent.preventDefault).toHaveBeenCalled();
      expect(controller.imageBlockedMessage.value).toBe("本批次不支持图片");
    });
  });
});
