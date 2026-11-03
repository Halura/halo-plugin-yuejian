/**
 * F05-7 验证：Reading 前台笔记改为只读模式
 *
 * 【测试范围】
 * 1. 纯函数：classifySaveError 异常分类、parseDownloadFilename 导出文件名解析。
 * 2. NoteEditor 只读特性：
 *    - 仅读取 GET O/private-notes/{entryId}，展示 bodyHtml 与标题；
 *    - 不渲染 textarea / input 输入控件，不渲染「保存」按钮；
 *    - 严禁调用 savePrivateNote（无 PUT 请求）；
 *    - 渲染「去 Console 编辑」链接，且 href 包含 entryId 参数；
 *    - 导出按钮文案为「导出 HTML」，点击后落盘 .html 并提示「已导出 HTML 文件。」；
 *    - 笔记未创建（exists=false）时，显示暂无笔记提示与去 Console 引导，禁用导出。
 * 3. renderOwnerOnly 访客占位渲染。
 */

import { describe, expect, it, vi, beforeEach } from "vitest";
import type { VNode } from "vue";
import {
  classifySaveError,
  NoteEditor,
  parseDownloadFilename,
  renderOwnerOnly,
} from "../src/reading/features/note-editor";
import { YuejianApiError } from "../src/shared/http";
import * as api from "../src/shared/api";

describe("Area 3: classifySaveError 错误归类（纯函数）", () => {
  it("409 VERSION_CONFLICT 必须归为 conflict，严禁进入自动重试", () => {
    const error = new YuejianApiError({
      code: "VERSION_CONFLICT",
      status: 409,
      retryable: false,
      requestId: "req-conflict",
      message: "服务端已被其它会话修改",
    });

    const outcome = classifySaveError(error);
    expect(outcome).toEqual({
      kind: "conflict",
      message: "服务端已被其它会话修改",
    });
  });

  it("输入类与前置条件错误（400/413/422/428）归为 rejected，不可自动重试", () => {
    const rejectedCodes = [
      "VERSION_REQUIRED",
      "VALIDATION_FAILED",
      "CONTENT_TOO_LARGE",
      "CAPABILITY_UNAVAILABLE",
    ] as const;

    for (const code of rejectedCodes) {
      const error = new YuejianApiError({
        code,
        status: code === "VERSION_REQUIRED" ? 428 : code === "CONTENT_TOO_LARGE" ? 413 : 400,
        retryable: false,
        requestId: `req-${code}`,
        message: `错误：${code}`,
      });
      const outcome = classifySaveError(error);
      expect(outcome.kind).toBe("rejected");
      if (outcome.kind === "rejected") {
        expect(outcome.message).toBe(`错误：${code}`);
      }
    }
  });

  it("服务端或上游可重试错误归为 failed 且 retryable 继承自契约", () => {
    const error = new YuejianApiError({
      code: "UPSTREAM_TIMEOUT",
      status: 504,
      retryable: true,
      requestId: "req-504",
      message: "网关超时",
    });
    const outcome = classifySaveError(error);
    expect(outcome).toEqual({
      kind: "failed",
      message: "网关超时",
      retryable: true,
    });
  });

  it("未知异常/JavaScript 原生 Error 兜底为可重试的 failed 态", () => {
    const outcome = classifySaveError(new TypeError("Network down"));
    expect(outcome).toEqual({
      kind: "failed",
      message: "保存失败，请稍后重试",
      retryable: true,
    });
  });
});

describe("Area 3: parseDownloadFilename 文件名解析（RFC 5987 优先）", () => {
  it("RFC 5987 filename* 优先级高于普通 filename，并正确解码 UTF-8 编码", () => {
    const header = `attachment; filename="fallback.html"; filename*=UTF-8''%E9%98%85%E9%97%B4%E7%AC%94%E8%AE%B0.html`;
    expect(parseDownloadFilename(header)).toBe("阅间笔记.html");
  });

  it("无 filename* 时使用带引号的 filename", () => {
    const header = `attachment; filename="my-reading-note.html"`;
    expect(parseDownloadFilename(header)).toBe("my-reading-note.html");
  });

  it("无引号的普通 filename 也能正常提取", () => {
    const header = `attachment; filename=plain-note.html`;
    expect(parseDownloadFilename(header)).toBe("plain-note.html");
  });

  it("缺失 Content-Disposition 或非法编码时返回 null（调用方回落默认书名）", () => {
    expect(parseDownloadFilename(null)).toBeNull();
    expect(parseDownloadFilename("")).toBeNull();
    expect(parseDownloadFilename("attachment")).toBeNull();
    expect(parseDownloadFilename("attachment; filename*=UTF-8''%E0%A4%A")).toBeNull();
  });
});

describe("Area 3: NoteEditor 前台只读与 Console 引导 (F05-7)", () => {
  const dummyOwner = { csrfToken: "csrf-token-123" };
  const dummyProps = {
    entryId: "entry-book-100",
    owner: dummyOwner,
    bookTitle: "人类简史",
  };
  const dummyContext = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };

  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("初始加载：调用 getPrivateNote 并只读展示 bodyHtml 与标题", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "原有标题",
        bodyHtml: "<p>服务端净化的富文本笔记内容</p>",
        markdown: "原有笔记内容",
        revision: "5",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);

    await vi.waitFor(() => {
      const vnode = render();
      expect(vnode.type).toBe("section");
    });

    const vnode = render();
    const serialized = JSON.stringify(vnode);

    expect(serialized).toContain("原有标题");
    expect(serialized).toContain("服务端净化的富文本笔记内容");
    expect(serialized).toContain("版本 5");
  });

  it("只读保证：不渲染任何输入表单（textarea/input），不渲染保存按钮，绝不调用 savePrivateNote (无 PUT)", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "初始标题",
        bodyHtml: "<p>初始正文</p>",
        markdown: "初始正文",
        revision: "1",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    const saveSpy = vi.spyOn(api, "savePrivateNote");

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);

    await vi.waitFor(() => {
      expect(render().type).toBe("section");
    });

    const vnode = render();
    const children = vnode.children as VNode[];

    // 验证不存在 textarea 或 text input 元素
    const hasTextarea = JSON.stringify(children).includes('"type":"textarea"');
    const hasTextInput = JSON.stringify(children).includes('"type":"text"');
    expect(hasTextarea).toBe(false);
    expect(hasTextInput).toBe(false);

    // 验证操作栏不存在「保存」按钮
    const actionsDiv = children.find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    expect(actionsDiv).toBeDefined();
    const buttons = (actionsDiv?.children as VNode[]).filter(
      (b) => typeof b === "object" && b?.type === "button",
    );
    const saveButton = buttons.find((b) => (b.children as string) === "保存");
    expect(saveButton).toBeUndefined();

    // 验证 savePrivateNote 绝对未被调用
    expect(saveSpy).not.toHaveBeenCalled();
  });

  it("引导 Console：渲染「去 Console 编辑」链接，且 href 包含 entryId 参数", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "标题",
        bodyHtml: "<p>正文</p>",
        markdown: "正文",
        revision: "1",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);
    await vi.waitFor(() => expect(render().type).toBe("section"));

    const children = render().children as VNode[];
    const actionsDiv = children.find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    const actionLinks = (actionsDiv?.children as VNode[]).filter(
      (b) => typeof b === "object" && b?.type === "a",
    );
    const consoleLink = actionLinks.find((a) => (a.children as string) === "去 Console 编辑");
    expect(consoleLink).toBeDefined();
    expect(consoleLink?.props?.href).toBe("/console/yuejian/notes?entryId=entry-book-100");
    expect(consoleLink?.props?.target).toBe("_blank");
  });

  it("导出 HTML：按钮文案为「导出 HTML」，点击后落盘并提示「已导出 HTML 文件。」", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "我的书评",
        bodyHtml: "<p>精彩内容</p>",
        markdown: "精彩内容",
        revision: "3",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    const exportSpy = vi.spyOn(api, "exportPrivateNoteMarkdown").mockResolvedValueOnce({
      status: 200,
      text: "<html><body><p>精彩内容</p></body></html>",
      contentDisposition: 'attachment; filename="note-entry-book-100.html"',
      contentType: "text/html;charset=utf-8",
    });

    // 模拟 URL.createObjectURL 与 DOM 操作
    globalThis.URL.createObjectURL = vi.fn().mockReturnValue("blob:test");
    globalThis.URL.revokeObjectURL = vi.fn();

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);
    await vi.waitFor(() => expect(render().type).toBe("section"));

    const actionsDiv = (render().children as VNode[]).find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    const exportButton = (actionsDiv?.children as VNode[]).find(
      (b) => typeof b === "object" && b?.type === "button" && (b.children as string) === "导出 HTML",
    );
    expect(exportButton).toBeDefined();

    // 点击导出
    await exportButton?.props?.onClick();

    expect(exportSpy).toHaveBeenCalledWith("entry-book-100", dummyOwner, expect.anything());

    const updated = render();
    expect(JSON.stringify(updated)).toContain("已导出 HTML 文件。");
  });

  it("未创建笔记（exists=false）时：展示暂无笔记提示，提供 Console 链接，禁用导出按钮", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-empty",
        exists: false,
        title: "",
        bodyHtml: "",
        markdown: "",
        revision: null,
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-empty" },
    });

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn({ ...dummyProps, entryId: "entry-book-empty" }, dummyContext);
    await vi.waitFor(() => expect(render().type).toBe("section"));

    const serialized = JSON.stringify(render());
    expect(serialized).toContain("当前书籍尚未创建私人笔记。如需记录，请前往 Console 编辑。");
    expect(serialized).toContain("尚未创建笔记");

    const actionsDiv = (render().children as VNode[]).find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    const exportButton = (actionsDiv?.children as VNode[]).find(
      (b) => typeof b === "object" && b?.type === "button" && (b.children as string) === "导出 HTML",
    );
    expect(exportButton?.props?.disabled).toBe(true);
  });

  it("renderOwnerOnly 占位渲染", () => {
    const vnode = renderOwnerOnly();
    expect(vnode).toBeDefined();
    expect(vnode.props?.title).toContain("私人笔记仅主人可见");
    expect(vnode.props?.variant).toBe("info");
  });
});

describe("BL-04 笔记状态行：时间点按本地时区显示并标注时区（D2=A）", () => {
  const dummyOwner = { csrfToken: "csrf-test" };
  const dummyProps = { entryId: "entry-book-100", owner: dummyOwner, bookTitle: "人类简史" };
  const dummyContext = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };

  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("状态行显示「最后更新 + 本地时间（时区）」，不再直出后端 ISO 串", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "标题",
        bodyHtml: "<p>正文</p>",
        markdown: "正文",
        revision: "3",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-bl04" },
    });

    const setupFn = NoteEditor.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);

    await vi.waitFor(() => {
      expect(render().type).toBe("section");
    });

    const serialized = JSON.stringify(render());
    expect(serialized).toContain("最后更新");
    // 形如 2026-10-15 08:00（GMT+8）：带时区标注
    expect(serialized).toMatch(/最后更新\s*\d{4}-\d{2}-\d{2}\s\d{2}:\d{2}（(GMT[+-]?\d+|本地时区)）/);
    // 不直出后端 ISO 串
    expect(serialized).not.toContain("最后更新 2026-10-15T00:00:00Z");
  });
});
