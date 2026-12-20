import { beforeEach, describe, expect, it, vi } from "vitest";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import {
  BACKEND_HTML_SAFETY_TAGS,
  BANNED_RICHTEXT_EXTENSIONS,
  CONFLICT_PANEL_TITLE,
  CONFLICT_SAFE_HINT_CONFLICT,
  CONFLICT_SAFE_HINT_TOMBSTONE,
  ENTRY_BOOK_TITLE_LOADING,
  ENTRY_BOOK_TITLE_PLACEHOLDER,
  NOTE_TOMBSTONE_MESSAGE,
  conflictSafeHint,
  entryBookTitleDisplay,
  extractEntryBookMeta,
  noteBookTitleCandidate,
  buildExtensionsKitOptions,
  detectImageInFiles,
  detectImageInHtml,
  getEntryIdFromQuery,
  usePrivateNoteEditor,
  validateExtensionsOptions,
  WHITELISTED_RICHTEXT_FORMATS,
} from "../src/console/private-note-editor-logic";
import * as api from "../src/shared/api";
import { YuejianApiError } from "../src/shared/http";

describe("Console 笔记编辑器逻辑测试 (F05-6 / F05-8 / F-2 格式白名单)", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  describe("ExtensionsKit 扩展配置与 Schema/白名单自洽 (F05-8 & F-2)", () => {
    it("buildExtensionsKitOptions 必须显式禁用所有媒体/外嵌及样式扩展", () => {
      const options = buildExtensionsKitOptions();

      // Q7: 图片、相册、音视频、上传等必须为 false
      expect(options.image).toBe(false);
      expect(options.gallery).toBe(false);
      expect(options.video).toBe(false);
      expect(options.audio).toBe(false);
      expect(options.upload).toBe(false);
      expect(options.iframe).toBe(false);

      // F-1 核心根因：figure 节点 content 表达式强依赖 (image|video|audio)
      expect(options.figure).toBe(false);

      // F-2 格式白名单：禁止产生 style 属性或未被 HtmlSafety 允许的扩展
      expect(options.color).toBe(false);
      expect(options.fontSize).toBe(false);
      expect(options.highlight).toBe(false);
      expect(options.textAlign).toBe(false);
      expect(options.align).toBe(false);
      expect(options.formatBrush).toBe(false);
      expect(options.textStyle).toBe(false);
      expect(options.blockPosition).toBe(false);
      expect(options.indent).toBe(false);
      expect(options.details).toBe(false);
      expect(options.columns).toBe(false);
      expect(options.taskList).toBe(false);

      // 验证全部 BANNED_RICHTEXT_EXTENSIONS 均已被禁用
      for (const banned of BANNED_RICHTEXT_EXTENSIONS) {
        expect(options[banned]).toBe(false);
      }

      // paragraph 必须禁用 getToolbarItems 以移除行高 (lineHeight) 按钮
      const paragraphConfig = options.paragraph as { getToolbarItems?: () => unknown[] };
      expect(typeof paragraphConfig.getToolbarItems).toBe("function");
      expect(paragraphConfig.getToolbarItems?.()).toEqual([]);
    });

    it("validateExtensionsOptions 验证：只要存在未禁用的违规项或行高未被禁用则报错", () => {
      // 合法配置
      const validOptions = buildExtensionsKitOptions();
      const validRes = validateExtensionsOptions(validOptions);
      expect(validRes.valid).toBe(true);
      expect(validRes.errors).toHaveLength(0);

      // 模拟 F-1 缺陷状态（关了 image 但忘了关 figure）
      const brokenOptions = {
        ...validOptions,
        figure: true,
      };
      const brokenRes = validateExtensionsOptions(brokenOptions);
      expect(brokenRes.valid).toBe(false);
      expect(brokenRes.errors.some((e) => e.includes("figure 必须同时被禁用"))).toBe(true);

      // 模拟 F-2 违规状态（开启了 color 或 fontSize 等）
      const colorOptions = {
        ...validOptions,
        color: true,
      };
      const colorRes = validateExtensionsOptions(colorOptions);
      expect(colorRes.valid).toBe(false);
      expect(colorRes.errors.some((e) => e.includes("color 未被禁用"))).toBe(true);

      // 模拟 paragraph 行高未被禁用的状态
      const lineOptions = {
        ...validOptions,
        paragraph: { getToolbarItems: () => [{ title: "lineHeight" }] },
      };
      const lineRes = validateExtensionsOptions(lineOptions);
      expect(lineRes.valid).toBe(false);
      expect(lineRes.errors.some((e) => e.includes("行高下拉工具栏项"))).toBe(true);
    });

    it("buildExtensionsKitOptions 应过滤 customOptions 中企图启用的禁止项与行高", () => {
      const options = buildExtensionsKitOptions({
        customOptions: {
          image: true,
          figure: true,
          color: true,
          heading: { levels: [1, 2, 3] },
          paragraph: { test: 123 },
        },
      });

      // 即使 customOptions 传入 true，也必须被白名单安全防护强行覆盖为 false
      expect(options.image).toBe(false);
      expect(options.figure).toBe(false);
      expect(options.color).toBe(false);
      expect(options.heading).toEqual({ levels: [1, 2, 3] });
      const pCfg = options.paragraph as { test?: number; getToolbarItems?: () => unknown[] };
      expect(pCfg.test).toBe(123);
      expect(pCfg.getToolbarItems?.()).toEqual([]);
    });

    it("WHITELISTED_RICHTEXT_FORMATS 允许格式标签必须全部落在服务端 HtmlSafety 白名单内", () => {
      const allowedSafetyTags = new Set(BACKEND_HTML_SAFETY_TAGS);

      for (const format of WHITELISTED_RICHTEXT_FORMATS) {
        for (const tag of format.tags) {
          expect(
            allowedSafetyTags.has(tag as (typeof BACKEND_HTML_SAFETY_TAGS)[number]),
            `格式 ${format.name} (${format.extension}) 产出的标签 <${tag}> 不在服务端 HtmlSafety 白名单内`,
          ).toBe(true);
        }
      }
    });

    it("全部可用格式保存时必须产出合法白名单 HTML 且绝不包含 style 属性", async () => {
      const saveSpy = vi.spyOn(api, "savePrivateNote").mockResolvedValue({
        data: {
          entryId: "book-fmt",
          exists: true,
          title: "格式测试",
          bodyHtml: "",
          markdown: "",
          revision: "2",
          updatedAt: "2026-10-25T12:00:00Z",
        },
        meta: { timestamp: "2026-10-25T12:00:00Z", requestId: "req-fmt" },
      });

      // 15 种受支持的富文本格式 HTML 样本
      const formatSamples: Record<string, string> = {
        段落: "<p>这是一段普通段落内容。</p>",
        标题: "<h1>一级标题</h1><h2>二级标题</h2><h3>三级标题</h3>",
        粗体: "<p>测试<strong>加粗强调</strong>文本。</p>",
        斜体: "<p>测试<em>斜体强调</em>文本。</p>",
        下划线: "<p>测试<u>下划线</u>文本。</p>",
        删除线: "<p>测试<s>删除线</s>文本。</p>",
        行内代码: "<p>测试<code>const x = 1;</code>行内代码。</p>",
        代码块: '<pre><code class="language-typescript">function add(a: number): number { return a + 1; }</code></pre>',
        引用: "<blockquote><p>这是一段块级引用内容。</p></blockquote>",
        无序列表: "<ul><li><p>无序项 1</p></li><li><p>无序项 2</p></li></ul>",
        有序列表: "<ol><li><p>有序项 1</p></li><li><p>有序项 2</p></li></ol>",
        上角标: "<p>E = mc<sup>2</sup></p>",
        下角标: "<p>H<sub>2</sub>O</p>",
        表格: "<table><thead><tr><th>姓名</th><th>得分</th></tr></thead><tbody><tr><td>张三</td><td>100</td></tr></tbody></table>",
        链接: '<p><a href="https://example.com" title="示例">示例网站</a></p>',
      };

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-fmt";
      controller.revision.value = "1";

      for (const [fmtName, sampleHtml] of Object.entries(formatSamples)) {
        controller.bodyHtml.value = sampleHtml;
        const ok = await controller.save();
        expect(ok).toBe(true);

        const lastCall = saveSpy.mock.calls[saveSpy.mock.calls.length - 1];
        const sentPayload = lastCall[1];
        expect(sentPayload.bodyHtml).toBe(sampleHtml);
        // 断言发送的内容绝不包含 style 属性，保证不会被服务端静默剥离
        expect(sentPayload.bodyHtml).not.toMatch(/\bstyle\s*=/i);
        expect(sentPayload.bodyHtml).not.toMatch(/<mark\b/i);
        expect(sentPayload.bodyHtml).not.toMatch(/<details\b/i);
      }
    });
  });

  describe("URL query / hash 自动选定 entryId (观察项 ①)", () => {
    it("getEntryIdFromQuery 应支持从 search 与 hash 提取 entryId", () => {
      expect(getEntryIdFromQuery("?entryId=book-abc")).toBe("book-abc");
      expect(getEntryIdFromQuery("?foo=bar&entryId=book-xyz&other=1")).toBe("book-xyz");
      expect(getEntryIdFromQuery("", "#/yuejian/notes?entryId=hash-123")).toBe("hash-123");
      expect(getEntryIdFromQuery("?other=val")).toBeNull();
      expect(getEntryIdFromQuery("")).toBeNull();
      expect(getEntryIdFromQuery("?entryId=")).toBeNull();
    });

    it("controller.initFromQuery 存在 entryId 时应自动加载条目笔记并匹配元数据", async () => {
      const getSpy = vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-auto",
          exists: true,
          title: "自动载入标题",
          bodyHtml: "<p>自动载入正文</p>",
          markdown: "自动载入正文",
          revision: "2",
        },
        meta: { timestamp: "2026-10-25T12:00:00Z", requestId: "req-auto" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.searchResults.value = [
        { entryId: "book-auto", title: "书架书名", author: "书架作者" },
      ];

      const loadedId = await controller.initFromQuery("?entryId=book-auto");

      expect(loadedId).toBe("book-auto");
      expect(getSpy).toHaveBeenCalledWith("book-auto", { csrfToken: "csrf-test" });
      expect(controller.selectedEntryId.value).toBe("book-auto");
      expect(controller.entryTitle.value).toBe("书架书名");
      expect(controller.entryAuthor.value).toBe("书架作者");
      expect(controller.bodyHtml.value).toBe("<p>自动载入正文</p>");
    });
  });

  describe("导出请求头规范 (观察项 ③)", () => {
    it("exportPrivateNoteHtml 必须使用 Accept: text/html 请求头", async () => {
      const fetchSpy = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
        new Response("<html><body>笔记</body></html>", {
          status: 200,
          headers: {
            "Content-Type": "text/html;charset=utf-8",
            "Content-Disposition": 'attachment; filename="note-1.html"',
          },
        }),
      );

      await api.exportPrivateNoteHtml("book-exp", { csrfToken: "csrf-test" });

      expect(fetchSpy).toHaveBeenCalled();
      const [, init] = fetchSpy.mock.calls[0];
      const headers = init?.headers as Headers;
      expect(headers.get("Accept")).toBe("text/html");
    });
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

    it("F-3 保护：二次确认覆盖流程（点覆盖先进入确认状态，取消则退回原状且不发请求）", async () => {
      const saveSpy = vi.spyOn(api, "savePrivateNote");

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "本地待确认标题";
      controller.bodyHtml.value = "<p>本地待确认正文</p>";
      controller.conflict.value = true;
      controller.isTombstone.value = false;

      // 1. 用户点击「保留我的输入并覆盖服务端」，触发二次确认
      controller.requestOverwriteConfirmation();
      expect(controller.confirmingOverwrite.value).toBe(true);

      // 2. 用户在二次确认步骤点击「取消」
      controller.cancelOverwrite();
      expect(controller.confirmingOverwrite.value).toBe(false);
      expect(saveSpy).not.toHaveBeenCalled();
      expect(controller.title.value).toBe("本地待确认标题");
      expect(controller.bodyHtml.value).toBe("<p>本地待确认正文</p>");
    });

    it("F-3 保护：墓碑冲突（isTombstone=true）时禁止触发二次确认与覆盖执行", async () => {
      const saveSpy = vi.spyOn(api, "savePrivateNote");

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.conflict.value = true;
      controller.isTombstone.value = true;

      // 尝试触发二次确认，必须被阻断
      controller.requestOverwriteConfirmation();
      expect(controller.confirmingOverwrite.value).toBe(false);

      // 即使直接调用 overwriteServerVersion，也必须被拒绝并保持墓碑提示
      const ok = await controller.overwriteServerVersion();
      expect(ok).toBe(false);
      expect(saveSpy).not.toHaveBeenCalled();
      expect(controller.conflictMessage.value).toBe("笔记正在删除，请稍后重试");
    });

    it("F-3 保护：覆墓碑场景（服务端笔记已被删除 exists=false），覆盖必须失败且严禁复活/重建笔记", async () => {
      // 模拟服务端笔记已被清理或处于墓碑中（exists=false）
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: false,
          revision: null,
        },
        meta: { timestamp: "2026-10-25T12:07:00Z", requestId: "req-tombstone" },
      });

      const saveSpy = vi.spyOn(api, "savePrivateNote");

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "尝试覆盖的本地标题";
      controller.bodyHtml.value = "<p>尝试覆盖的本地正文</p>";
      controller.conflict.value = true;
      controller.confirmingOverwrite.value = true;

      const ok = await controller.overwriteServerVersion();

      expect(ok).toBe(false);
      // 核心断言：绝对不能调用 savePrivateNote 以 expectedRevision=null 复活重建已被删除的笔记！
      expect(saveSpy).not.toHaveBeenCalled();
      expect(controller.conflict.value).toBe(true);
      expect(controller.isTombstone.value).toBe(true);
      expect(controller.conflictMessage.value).toBe("笔记正在删除，请稍后重试");
      expect(controller.confirmingOverwrite.value).toBe(false);
      // 核心断言：覆盖被拒时用户输入完整保留，不丢输入
      expect(controller.title.value).toBe("尝试覆盖的本地标题");
      expect(controller.bodyHtml.value).toBe("<p>尝试覆盖的本地正文</p>");
    });

    it("F-3 保护：覆墓碑场景（PUT 阶段抛出墓碑 409），覆盖失败并提示，用户输入依然保留", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          revision: "8",
        },
        meta: { timestamp: "2026-10-25T12:08:00Z", requestId: "req-rev-8" },
      });

      // 并发删除导致保存时命中墓碑跳过
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: true,
          requestId: "req-concurrent-delete",
          message: "笔记正在删除，请稍后重试",
        }),
      );

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "并发被删的本地标题";
      controller.bodyHtml.value = "<p>并发被删的本地正文</p>";
      controller.conflict.value = true;

      const ok = await controller.overwriteServerVersion();

      expect(ok).toBe(false);
      expect(controller.conflict.value).toBe(true);
      expect(controller.isTombstone.value).toBe(true);
      expect(controller.conflictMessage.value).toContain("笔记正在删除");
      // 覆盖被拒时不丢输入
      expect(controller.title.value).toBe("并发被删的本地标题");
      expect(controller.bodyHtml.value).toBe("<p>并发被删的本地正文</p>");
    });

    it("F-3 保护：retrySave 在墓碑冲突后支持稍后重试", async () => {
      const saveSpy = vi.spyOn(api, "savePrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-123",
          exists: true,
          title: "重试成功的标题",
          bodyHtml: "<p>重试成功的正文</p>",
          revision: "10",
        },
        meta: { timestamp: "2026-10-25T12:09:00Z", requestId: "req-retry-ok" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-123";
      controller.title.value = "重试成功的标题";
      controller.bodyHtml.value = "<p>重试成功的正文</p>";
      controller.conflict.value = true;
      controller.isTombstone.value = true;
      controller.conflictMessage.value = "笔记正在删除，请稍后重试";

      const ok = await controller.retrySave();

      expect(ok).toBe(true);
      expect(saveSpy).toHaveBeenCalled();
      expect(controller.conflict.value).toBe(false);
      expect(controller.isTombstone.value).toBe(false);
      expect(controller.revision.value).toBe("10");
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

    it("未选择条目时粘贴图片文件会提示先选条目并阻止默认粘贴", () => {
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
      expect(controller.imageBlockedMessage.value).toBe("请先选择书籍条目，再上传图片");

      controller.clearImageBlocked();
      expect(controller.imageBlockedMessage.value).toBe("");
    });

    it("未选择条目时拖入图片文件同样提示先选条目并阻止默认拖入", () => {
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
      expect(controller.imageBlockedMessage.value).toBe("请先选择书籍条目，再上传图片");
    });
  });

  describe("D-1 初始化不标脏与 409 中性标题收紧", () => {
    it("409 面板标题必须精确等于「保存未完成」，严禁包含错误码或状态图标", () => {
      expect(CONFLICT_PANEL_TITLE).toBe("保存未完成");
      expect(CONFLICT_PANEL_TITLE).not.toContain("409");
      expect(CONFLICT_PANEL_TITLE).not.toContain("VERSION_CONFLICT");
      expect(CONFLICT_PANEL_TITLE).not.toContain("⚠️");
    });

    it("D-1：打开页面通过 URL 自动载入条目内容（不做任何输入）时 dirty 必须保持 false", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-d1",
          exists: true,
          title: "现有标题",
          bodyHtml: "<p>现有正文内容</p>",
          markdown: "现有正文内容",
          revision: "3",
        },
        meta: { timestamp: "2026-10-25T12:00:00Z", requestId: "req-d1" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.searchResults.value = [
        { entryId: "book-d1", title: "D-1 测试书目", author: "测试作者" },
      ];

      // 模拟打开页面通过 query 初始化载入
      const loaded = await controller.initFromQuery("?entryId=book-d1");

      expect(loaded).toBe("book-d1");
      expect(controller.selectedEntryId.value).toBe("book-d1");
      expect(controller.bodyHtml.value).toBe("<p>现有正文内容</p>");
      // 核心断言：纯加载未输入时，不应显示未保存
      expect(controller.dirty.value).toBe(false);
    });

    it("D-1：切换到新空条目（无笔记）时，初始化后 dirty 必须保持 false", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
        data: {
          entryId: "book-empty",
          exists: false,
          title: "",
          bodyHtml: "",
          markdown: "",
          revision: null,
        },
        meta: { timestamp: "2026-10-25T12:00:00Z", requestId: "req-d1-empty" },
      });

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      await controller.selectEntry("book-empty");

      expect(controller.selectedEntryId.value).toBe("book-empty");
      expect(controller.noteExists.value).toBe(false);
      expect(controller.bodyHtml.value).toBe("");
      expect(controller.dirty.value).toBe(false);
    });

    it("D-1：onEditorContentChange 在同步中（isSyncing=true）或加载中（loading=true）调用时严禁标脏", () => {
      const controller = usePrivateNoteEditor();
      controller.bodyHtml.value = "<p>初始内容</p>";
      controller.dirty.value = false;

      // 1. 同步中触发（模拟 setContent 触发 onUpdate）
      controller.isSyncing.value = true;
      controller.onEditorContentChange("<p>TipTap 格式化后的初始内容</p>");
      expect(controller.dirty.value).toBe(false);
      expect(controller.bodyHtml.value).toBe("<p>初始内容</p>");
      controller.isSyncing.value = false;

      // 2. 加载中触发
      controller.loading.value = true;
      controller.onEditorContentChange("<p>加载中内容</p>");
      expect(controller.dirty.value).toBe(false);
      controller.loading.value = false;
    });

    it("D-1：仅当用户实际输入导致 onEditorContentChange 时才标记 dirty=true", () => {
      const controller = usePrivateNoteEditor();
      controller.bodyHtml.value = "<p>原正文</p>";
      controller.dirty.value = false;

      // 用户正常输入（非 syncing 非 loading）
      controller.onEditorContentChange("<p>用户编辑后的正文</p>");

      expect(controller.bodyHtml.value).toBe("<p>用户编辑后的正文</p>");
      expect(controller.dirty.value).toBe(true);
    });
  });

  describe("墓碑冲突精确匹配判定契约 (F05-8 / t50)", () => {
    it("NOTE_TOMBSTONE_MESSAGE 必须逐字等于后端 NoteMessages.TOMBSTONE_MESSAGE 常量", () => {
      expect(NOTE_TOMBSTONE_MESSAGE).toBe("笔记正在删除，请稍后重试");
    });

    it("save：当 409 消息精确等于 NOTE_TOMBSTONE_MESSAGE 时判定进入墓碑态（isTombstone=true）", async () => {
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: true,
          requestId: "req-tombstone-exact",
          message: NOTE_TOMBSTONE_MESSAGE,
        }),
      );

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-exact-tombstone";
      controller.revision.value = "1";

      const ok = await controller.save();

      expect(ok).toBe(false);
      expect(controller.conflict.value).toBe(true);
      expect(controller.isTombstone.value).toBe(true);
      expect(controller.conflictMessage.value).toBe(NOTE_TOMBSTONE_MESSAGE);
    });

    it("save：当 409 消息为变体或包含删除关键词时，不再误判为墓碑态（isTombstone=false，不依赖 includes 与 retryable）", async () => {
      // 测试各变体文案（即使包含“删除”字样，retryable 为 true）
      const variantMessages = [
        "笔记正在删除",
        "笔记正在删除中...",
        "笔记已被删除，请重新读取",
        "存在删除墓碑",
        "已删除对象无法修改",
      ];

      for (const msg of variantMessages) {
        vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
          new YuejianApiError({
            code: "VERSION_CONFLICT",
            status: 409,
            retryable: true,
            requestId: "req-variant-test",
            message: msg,
          }),
        );

        const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
        controller.selectedEntryId.value = "book-variant";
        controller.revision.value = "1";

        const ok = await controller.save();

        expect(ok).toBe(false);
        expect(controller.conflict.value).toBe(true);
        // 精确匹配：必须为 false！
        expect(controller.isTombstone.value).toBe(false);
        expect(controller.conflictMessage.value).toBe(msg);
      }
    });

    it("save：普通 VERSION_CONFLICT（retryable=true）绝不进入墓碑态", async () => {
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: true,
          requestId: "req-normal-conflict",
          message: "笔记已被其他请求更新，请重新读取",
        }),
      );

      const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      controller.selectedEntryId.value = "book-normal-conflict";
      controller.revision.value = "3";

      const ok = await controller.save();

      expect(ok).toBe(false);
      expect(controller.conflict.value).toBe(true);
      expect(controller.isTombstone.value).toBe(false);
      expect(controller.conflictMessage.value).toBe("笔记已被其他请求更新，请重新读取");
    });

    it("overwriteServerVersion：再次冲突时仅精确匹配 NOTE_TOMBSTONE_MESSAGE 才置 isTombstone=true", async () => {
      vi.spyOn(api, "getPrivateNote").mockResolvedValue({
        data: {
          entryId: "book-ov-test",
          exists: true,
          revision: "5",
        },
        meta: { timestamp: "2026-10-25T12:00:00Z", requestId: "req-get" },
      });

      // 1. 精确匹配 -> isTombstone = true
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: true,
          requestId: "req-ov-tomb",
          message: NOTE_TOMBSTONE_MESSAGE,
        }),
      );

      const c1 = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      c1.selectedEntryId.value = "book-ov-test";
      const ok1 = await c1.overwriteServerVersion();
      expect(ok1).toBe(false);
      expect(c1.isTombstone.value).toBe(true);

      // 2. 普通冲突文案 -> isTombstone = false
      vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: true,
          requestId: "req-ov-normal",
          message: "笔记已被其他请求修改，请重新读取",
        }),
      );

      const c2 = usePrivateNoteEditor({ csrfToken: "csrf-test" });
      c2.selectedEntryId.value = "book-ov-test";
      const ok2 = await c2.overwriteServerVersion();
      expect(ok2).toBe(false);
      expect(c2.isTombstone.value).toBe(false);
    });
  });
});

describe("BL-02 冲突面板文案：删除中只留一次核心说明 + 一句保留输入", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  // 组件模板文件（用于防止重复文案/内部术语回归；不引入任何 DOM 测试依赖）
  const templatePath = fileURLToPath(
    new URL("../src/console/PrivateNoteEditor.vue", import.meta.url),
  );

  it("删除中的保留提示就是「已保留您的输入」，不含内部术语与重试引导", () => {
    const hint = conflictSafeHint(true);

    expect(hint).toBe(CONFLICT_SAFE_HINT_TOMBSTONE);
    expect(hint).toContain("已保留您的输入");
    expect(hint).not.toContain("墓碑");
    expect(hint).not.toContain("清理");
    expect(hint).not.toContain("稍后重试");
    expect(hint).not.toContain("请选择处理方式");
  });

  it("删除中面板合计只有一次「删除/稍后重试」说明，且不含「墓碑」「清理」", () => {
    // 面板实际渲染的两段文本：服务端核心说明（原样一次）+ 保留输入提示
    const rendered = [NOTE_TOMBSTONE_MESSAGE, conflictSafeHint(true)];
    const text = rendered.join(" ");

    expect(rendered.filter((t) => t.trim().length > 0)).toHaveLength(2);
    expect(text.match(/笔记正在删除，请稍后重试/g)).toHaveLength(1);
    expect(text.match(/删除/g)).toHaveLength(1);
    expect(text).not.toContain("墓碑");
    expect(text).not.toContain("清理");
  });

  it("普通版本冲突仍保留完整提示与操作引导（不改动其安全流程文案）", () => {
    const hint = conflictSafeHint(false);

    expect(hint).toBe(CONFLICT_SAFE_HINT_CONFLICT);
    expect(hint).toContain("已完整保留您在编辑器中输入的所有修改");
    expect(hint).toContain("请选择处理方式");
    expect(hint).not.toContain("墓碑");
  });

  it("真实删除中 409 进入冲突态后：正文标题仍在内存、dirty 不变、无覆盖入口", async () => {
    vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: true,
        requestId: "req-bl02-tombstone",
        message: NOTE_TOMBSTONE_MESSAGE,
      }),
    );

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    controller.selectedEntryId.value = "bl02-tombstone-entry";
    controller.title.value = "BL-02 本地标题";
    controller.bodyHtml.value = "<p>BL-02 本地正文</p>";
    controller.revision.value = "1";
    controller.dirty.value = true;

    const ok = await controller.save();

    expect(ok).toBe(false);
    expect(controller.conflict.value).toBe(true);
    expect(controller.isTombstone.value).toBe(true);
    // 面板合计只剩一次删除中说明
    const panel = [controller.conflictMessage.value, conflictSafeHint(controller.isTombstone.value)].join(" ");
    expect(panel.match(/笔记正在删除，请稍后重试/g)).toHaveLength(1);
    expect(panel).not.toContain("墓碑");
    // 输入不丢
    expect(controller.title.value).toBe("BL-02 本地标题");
    expect(controller.bodyHtml.value).toBe("<p>BL-02 本地正文</p>");
    expect(controller.dirty.value).toBe(true);
    // 删除中不提供覆盖入口
    controller.requestOverwriteConfirmation();
    expect(controller.confirmingOverwrite.value).toBe(false);
  });

  it("组件模板不再内联重复文案或内部术语（防回归）", () => {
    const vue = readFileSync(templatePath, "utf8");

    expect(vue).not.toContain("墓碑");
    expect(vue).not.toContain("清理墓碑");
    expect(vue).not.toContain("此条目笔记已被删除");
    expect(vue).not.toContain("笔记正在删除清理中");
    // 保留输入提示只有一个出口
    expect(vue.match(/conflictSafeHint\(/g)).toHaveLength(1);
  });
});

describe("BL-03 书名/作者展示与深链补取（三种名称严格区分）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  const emptyNote = (entryId: string) => ({
    data: {
      entryId,
      exists: false,
      title: "",
      bodyHtml: "",
      markdown: "",
      revision: null,
    },
    meta: { timestamp: "2026-11-03T00:00:00Z", requestId: "req-empty" },
  });

  const entryDetail = (entry: Record<string, unknown>) => ({
    data: { entry, capabilities: { detail: true }, components: {} },
    meta: { timestamp: "2026-11-03T00:00:00Z", requestId: "req-entry" },
  });

  function deferred<T>() {
    let resolve!: (value: T) => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<T>((res, rej) => {
      resolve = res;
      reject = rej;
    });
    return { promise, resolve, reject };
  }

  it("entryBookTitleDisplay 永不把 entryId 当标题：未知给占位、加载中给提示", () => {
    expect(entryBookTitleDisplay("三体")).toBe("三体");
    expect(entryBookTitleDisplay("  三体  ")).toBe("三体");
    expect(entryBookTitleDisplay("")).toBe(ENTRY_BOOK_TITLE_PLACEHOLDER);
    expect(entryBookTitleDisplay("", true)).toBe(ENTRY_BOOK_TITLE_LOADING);
    // 空书名永远不等于任何 entryId
    expect(entryBookTitleDisplay("", false)).not.toContain("e-");
  });

  it("extractEntryBookMeta 只读 title/author 两个字符串字段（兼容 spec 包裹与扁平两种形状）", () => {
    // 实测形状：data.entry = {apiVersion,kind,metadata,spec}
    expect(
      extractEntryBookMeta({
        apiVersion: "yuejian.tuchuan.xyz/v1alpha1",
        kind: "YuejianEntry",
        metadata: { name: "e-abc" },
        spec: { title: " 书名 ", author: " 作者 ", sourceId: "x", intro: "长文本" },
      }),
    ).toEqual({ bookTitle: "书名", author: "作者" });
    // 扁平形状也兼容
    expect(extractEntryBookMeta({ title: " 书名 ", author: " 作者 ", sourceId: "x" })).toEqual({
      bookTitle: "书名",
      author: "作者",
    });
    expect(extractEntryBookMeta({ spec: { title: "", author: null } })).toEqual({ bookTitle: "", author: "" });
    expect(extractEntryBookMeta(null)).toEqual({ bookTitle: "", author: "" });
    // entryId / metadata.name 之类的字段不得被当成书名
    expect(extractEntryBookMeta({ id: "e-abc", name: "x", metadata: { name: "e-abc" } })).toEqual({
      bookTitle: "",
      author: "",
    });
  });

  it("noteBookTitleCandidate 只接受 bookTitle；笔记 title 不冒充书名", () => {
    expect(noteBookTitleCandidate({ bookTitle: "黑暗森林" })).toBe("黑暗森林");
    expect(noteBookTitleCandidate({ bookTitle: "", title: "我的读书笔记" } as never)).toBe("");
    expect(noteBookTitleCandidate(null)).toBe("");
  });

  it("搜索结果合并：书名来自书架 title 或笔记 bookTitle，笔记 title 与 entryId 都不当书名", async () => {
    vi.spyOn(api, "listShelf").mockResolvedValueOnce({
      data: {
        items: [
          { entryId: "e-full", title: "三体", author: "刘慈欣" },
          { entryId: "e-noauthor", title: "无作者的书" },
        ],
      },
      meta: { timestamp: "2026-11-03T00:00:00Z", requestId: "req-shelf" },
    } as never);
    vi.spyOn(api, "listPrivateNotes").mockResolvedValueOnce({
      data: {
        items: [
          // 有 bookTitle：书名可用
          { entryId: "e-noteonly", revision: "1", title: "我的笔记标题", bookTitle: "笔记里的书名" },
          // 只有笔记标题、没有 bookTitle：书名必须留空（占位），不得用笔记标题
          { entryId: "e-titleonly", revision: "1", title: "只有笔记标题" },
          // 与书架重复：bookTitle 优先，作者缺省时用笔记作者补齐
          { entryId: "e-noauthor", revision: "2", title: "笔记标题", bookTitle: "笔记侧书名", author: "补来的作者" },
        ],
      },
      meta: { timestamp: "2026-11-03T00:00:00Z", requestId: "req-notes" },
    } as never);

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    await controller.searchEntries();

    const byId = Object.fromEntries(controller.searchResults.value.map((i) => [i.entryId, i]));
    expect(byId["e-full"].title).toBe("三体");
    expect(byId["e-full"].author).toBe("刘慈欣");
    expect(byId["e-noauthor"].title).toBe("笔记侧书名"); // bookTitle 优先
    expect(byId["e-noauthor"].author).toBe("补来的作者"); // 缺省时才补作者
    expect(byId["e-noteonly"].title).toBe("笔记里的书名");
    expect(byId["e-titleonly"].title).toBe(""); // 笔记标题不冒充书名
    expect(byId["e-titleonly"].title).not.toBe("只有笔记标题");
    // 任何候选都不把 entryId 当书名
    for (const item of controller.searchResults.value) {
      expect(item.title).not.toBe(item.entryId);
    }
  });

  it("深链 entryId 不在前 20 条搜索结果里：用既有 getEntry 补取书名与作者", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e-deep") as never);
    const getEntrySpy = vi
      .spyOn(api, "getEntry")
      .mockResolvedValueOnce(entryDetail({ title: "深链书名", author: "深链作者" }) as never);

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    controller.searchResults.value = []; // 前 20 条里没有这个 entryId
    const loaded = await controller.initFromQuery("?entryId=e-deep");

    expect(loaded).toBe("e-deep");
    expect(getEntrySpy).toHaveBeenCalledWith("e-deep", { csrfToken: "csrf-test" }, expect.anything());
    expect(getEntrySpy).toHaveBeenCalledTimes(1); // 单条补取，不扫全部分页
    expect(controller.entryTitle.value).toBe("深链书名");
    expect(controller.entryAuthor.value).toBe("深链作者");
    expect(controller.entryMetaLoading.value).toBe(false);
  });

  it("已有搜索结果元数据时不再发补取请求", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e-known") as never);
    const getEntrySpy = vi.spyOn(api, "getEntry");

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    controller.searchResults.value = [{ entryId: "e-known", title: "已知书名", author: "已知作者" }];
    await controller.initFromQuery("?entryId=e-known");

    expect(getEntrySpy).not.toHaveBeenCalled();
    expect(controller.entryTitle.value).toBe("已知书名");
  });

  it("补取失败时显示诚实占位、不弹错、不动正在编辑的内容", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "e-missing",
        exists: true,
        title: "笔记标题仍在",
        bodyHtml: "<p>正文仍在</p>",
        markdown: "正文仍在",
        revision: "7",
      },
      meta: { timestamp: "2026-11-03T00:00:00Z", requestId: "req-1" },
    } as never);
    vi.spyOn(api, "getEntry").mockRejectedValueOnce(new Error("404 条目不存在"));

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    await controller.selectEntry("e-missing");

    expect(controller.entryTitle.value).toBe("");
    expect(entryBookTitleDisplay(controller.entryTitle.value, controller.entryMetaLoading.value)).toBe(
      ENTRY_BOOK_TITLE_PLACEHOLDER,
    );
    expect(controller.entryMetaLoading.value).toBe(false);
    // 不弹错盖住编辑区
    expect(controller.errorMessage.value).toBe("");
    // 正在编辑的内容不受影响
    expect(controller.title.value).toBe("笔记标题仍在");
    expect(controller.bodyHtml.value).toBe("<p>正文仍在</p>");
    expect(controller.revision.value).toBe("7");
    expect(controller.dirty.value).toBe(false);
  });

  it("A→B 快速切换：A 的迟到元数据不得写进 B", async () => {
    const aMeta = deferred<never>();
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(emptyNote("e-any") as never);
    vi.spyOn(api, "getEntry").mockImplementationOnce(() => aMeta.promise as never);
    vi.spyOn(api, "getEntry").mockResolvedValueOnce(entryDetail({ title: "B 的书名", author: "B 作者" }) as never);

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });

    const pendingA = controller.selectEntry("e-A"); // A 的补取挂起
    await controller.selectEntry("e-B"); // 切到 B，B 立即补取完成
    expect(controller.entryTitle.value).toBe("B 的书名");

    aMeta.resolve(entryDetail({ title: "A 的迟到书名", author: "A 作者" }) as never);
    await pendingA;

    expect(controller.selectedEntryId.value).toBe("e-B");
    expect(controller.entryTitle.value).toBe("B 的书名"); // A 的迟到结果被丢弃
    expect(controller.entryAuthor.value).toBe("B 作者");
  });

  it("补取期间用户的输入不被覆盖（附属显示请求不碰编辑区）", async () => {
    const metaPromise = deferred<never>();
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e-typing") as never);
    vi.spyOn(api, "getEntry").mockImplementationOnce(() => metaPromise.promise as never);

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    const pending = controller.selectEntry("e-typing");

    // 先让笔记加载阶段完成（补取仍挂起），再模拟用户输入
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(controller.loading.value).toBe(false);
    controller.title.value = "用户正在输入的标题";
    controller.bodyHtml.value = "<p>用户正在输入的正文</p>";
    controller.dirty.value = true;

    metaPromise.resolve(entryDetail({ title: "补取到的书名", author: "补取到的作者" }) as never);
    await pending;

    expect(controller.entryTitle.value).toBe("补取到的书名");
    expect(controller.title.value).toBe("用户正在输入的标题");
    expect(controller.bodyHtml.value).toBe("<p>用户正在输入的正文</p>");
    expect(controller.dirty.value).toBe(true);
  });

  it("四类数据：①书名作者齐全 ②缺作者 ③缺书名 ④只有私人笔记记录", async () => {
    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });

    // ① 齐全
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e1") as never);
    await controller.selectEntry("e1", { title: "完整书名", author: "完整作者" });
    expect(entryBookTitleDisplay(controller.entryTitle.value, controller.entryMetaLoading.value)).toBe("完整书名");
    expect(controller.entryAuthor.value).toBe("完整作者");

    // ② 缺作者
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e2") as never);
    await controller.selectEntry("e2", { title: "只有书名" });
    expect(entryBookTitleDisplay(controller.entryTitle.value, controller.entryMetaLoading.value)).toBe("只有书名");
    expect(controller.entryAuthor.value).toBe("");

    // ③ 缺书名：补取也拿不到
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e3") as never);
    vi.spyOn(api, "getEntry").mockResolvedValueOnce(entryDetail({ author: "只有作者" }) as never);
    await controller.selectEntry("e3");
    expect(entryBookTitleDisplay(controller.entryTitle.value, controller.entryMetaLoading.value)).toBe(
      ENTRY_BOOK_TITLE_PLACEHOLDER,
    );
    expect(controller.entryAuthor.value).toBe("只有作者");

    // ④ 只有私人笔记记录（无书架条目）：书名来自 bookTitle
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(emptyNote("e4") as never);
    vi.spyOn(api, "getEntry").mockRejectedValueOnce(new Error("条目不存在"));
    await controller.selectEntry("e4", { title: "笔记里记下的书名" });
    expect(controller.entryTitle.value).toBe("笔记里记下的书名");
    expect(entryBookTitleDisplay(controller.entryTitle.value, false)).not.toBe("e4");
  });

  it("保存与导出仍针对正确的 entryId（切书后不串 ID）", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(emptyNote("e-any") as never);
    vi.spyOn(api, "getEntry").mockResolvedValue(entryDetail({ title: "书名" }) as never);
    const saveSpy = vi.spyOn(api, "savePrivateNote").mockResolvedValueOnce(emptyNote("e-target") as never);

    const controller = usePrivateNoteEditor({ csrfToken: "csrf-test" });
    await controller.selectEntry("e-target");
    controller.title.value = "无标题";
    await controller.save();

    expect(saveSpy).toHaveBeenCalledTimes(1);
    expect(saveSpy.mock.calls[0][0]).toBe("e-target");
  });
});
