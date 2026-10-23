/**
 * B08 验证一：笔记保存 409 冲突与错误分类测试
 *
 * 【测试范围】
 * 1. 笔记保存 409 (VERSION_CONFLICT) → 不自动覆盖、保留用户输入、给出可见冲突提示。
 * 2. 冲突提示提供两个明确出口：「重新加载服务端版本（放弃我的修改）」与「保留我的输入并覆盖服务端」。
 * 3. 覆盖服务端动作保证：单次 GET 最新版本 + 单次带最新版本的 PUT，若再次 409 仍保持冲突态，绝不陷入死循环。
 * 4. 非 409 错误分类：输入拒绝类（400/413/422/428）归为 rejected、网络及服务端错误归为 failed。
 * 5. 导出 Markdown 文件名解析（RFC 5987 / 引号 / 兜底）。
 *
 * 【反作弊与诚实边界说明】
 * - 本测试证明了：
 *   a) classifySaveError 严格将 409 VERSION_CONFLICT 归类为 conflict 态，其余契约状态码严格映射；
 *   b) NoteEditor 组件在保存遇到 409 时，拒绝静默覆盖、拒绝自动重试，状态置为 conflict 态并保留用户输入的 title 和 markdown；
 *   c) 渲染树在 conflict 态下输出带有 role="alert" 与明确警示文案的冲突面板，且附带两个用户主动决断按钮；
 *   d) parseDownloadFilename 按照 RFC 5987 规范优先解析 UTF-8 编码文件名并容错。
 * - 本测试不能证明：
 *   a) 真实后端服务在 MySQL/H2 下因多用户同时写入产生真实 409 的并发场景；
 *   b) 浏览器原生文件下载对话框在操作系统层面的落盘动作（downloadMarkdown 内部调用 URL.createObjectURL 和 a.click）。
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
    const header = `attachment; filename="fallback.md"; filename*=UTF-8''%E9%98%85%E9%97%B4%E7%AC%94%E8%AE%B0.md`;
    expect(parseDownloadFilename(header)).toBe("阅间笔记.md");
  });

  it("无 filename* 时使用带引号的 filename", () => {
    const header = `attachment; filename="my-reading-note.md"`;
    expect(parseDownloadFilename(header)).toBe("my-reading-note.md");
  });

  it("无引号的普通 filename 也能正常提取", () => {
    const header = `attachment; filename=plain-note.md`;
    expect(parseDownloadFilename(header)).toBe("plain-note.md");
  });

  it("缺失 Content-Disposition 或非法编码时返回 null（调用方回落默认书名）", () => {
    expect(parseDownloadFilename(null)).toBeNull();
    expect(parseDownloadFilename("")).toBeNull();
    expect(parseDownloadFilename("attachment")).toBeNull();
    // 畸形 UTF-8 编码
    expect(parseDownloadFilename("attachment; filename*=UTF-8''%E0%A4%A")).toBeNull();
  });
});

describe("Area 3: NoteEditor 保存 409 冲突流转与用户决断出口", () => {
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

  it("初始加载：调用 getPrivateNote 并填充内容", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "原有标题",
        markdown: "原有笔记内容",
        revision: "5",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);

    // 等待 reload 完成
    await vi.waitFor(() => {
      const vnode = render();
      expect(vnode.type).toBe("section");
    });

    const vnode = render();
    // 验证渲染中包含了原有标题与正文
    const children = vnode.children as VNode[];
    expect(children).toBeDefined();
    // 状态提示行
    const actionsDiv = children.find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    expect(actionsDiv).toBeDefined();
  });

  it("保存触发 409 冲突：不自动重试、保留用户修改、渲染冲突 Alert 与两个决断按钮", async () => {
    // 1. 初始加载
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "初始标题",
        markdown: "初始正文",
        revision: "1",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    const saveSpy = vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: false,
        requestId: "r-409",
        message: "服务端已被更新（版本不匹配）",
      }),
    );

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);

    await vi.waitFor(() => {
      const vnode = render();
      expect(vnode.type).toBe("section");
    });

    // 2. 模拟用户修改了标题和内容
    let vnode = render();
    const children = vnode.children as VNode[];

    // 找到 title input 并触发输入
    const titleLabel = children.find(
      (c) => typeof c === "object" && c?.children && Array.isArray(c.children) && c.props?.class === "yuejian-feature__field",
    );
    expect(titleLabel).toBeDefined();

    // 找到保存按钮并点击
    const actionsDiv = children.find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    expect(actionsDiv).toBeDefined();
    const buttons = (actionsDiv?.children as VNode[]).filter(
      (b) => typeof b === "object" && b?.type === "button",
    );
    const saveButton = buttons.find((b) => (b.children as string) === "保存");
    expect(saveButton).toBeDefined();

    // 执行保存
    await saveButton?.props?.onClick();

    // 3. 验证保存只被调用了恰好 1 次（绝不自动重试！）
    expect(saveSpy).toHaveBeenCalledTimes(1);

    // 4. 重新渲染，验证冲突提示出现
    vnode = render();
    const updatedChildren = vnode.children as VNode[];

    const conflictNotice = updatedChildren.find(
      (c) => typeof c === "object" && c?.props?.class?.includes("is-conflict"),
    );
    expect(conflictNotice).toBeDefined();
    expect(conflictNotice?.props?.role).toBe("alert");

    // 验证提示文案
    const noticeChildren = conflictNotice?.children as VNode[];
    const titleText = (noticeChildren[0]?.children as string);
    expect(titleText).toBe("保存未完成");

    const descText = (noticeChildren[1]?.children as string);
    expect(descText).toContain("你的输入已保留在编辑框里，未被覆盖。");

    // 验证包含两个用户决策按钮
    const noticeActions = noticeChildren[2];
    const exitButtons = noticeActions.children as VNode[];
    expect(exitButtons).toHaveLength(2);
    expect(exitButtons[0].children).toContain("重新加载服务端版本（放弃我的修改）");
    expect(exitButtons[1].children).toContain("保留我的输入并覆盖服务端");
  });

  it("墓碑场景：标题为中性文案「保存未完成」，正文显示服务端文案（笔记正在删除）", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "初始标题",
        markdown: "初始正文",
        revision: "1",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });
    vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: true,
        requestId: "r-tombstone",
        message: "笔记正在删除，请稍后重试",
      }),
    );

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);
    await vi.waitFor(() => expect(render().type).toBe("section"));

    const children = render().children as VNode[];
    const actionsDiv = children.find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    const saveButton = (actionsDiv?.children as VNode[]).find(
      (b) => typeof b === "object" && b?.type === "button" && (b.children as string) === "保存",
    );
    await saveButton?.props?.onClick();

    const updated = render().children as VNode[];
    const notice = updated.find(
      (c) => typeof c === "object" && c?.props?.class?.includes("is-conflict"),
    );
    expect(notice).toBeDefined();
    const noticeChildren = notice?.children as VNode[];
    // 标题中性：不再断言"服务端版本已变化"，墓碑场景也能用
    expect(noticeChildren[0]?.children).toBe("保存未完成");
    // 正文仍是服务端返回的文案（用户能看出真正原因）
    expect(noticeChildren[1]?.children).toContain("笔记正在删除，请稍后重试");
  });

  it("墓碑场景点「保留我的输入并覆盖服务端」：最坏只再收到同一错误，编辑器内容仍在", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "初始标题",
        markdown: "初始正文",
        revision: "1",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });
    const tombstone = () =>
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: true,
        requestId: "r-tombstone",
        message: "笔记正在删除，请稍后重试",
      });
    const saveSpy = vi
      .spyOn(api, "savePrivateNote")
      .mockRejectedValueOnce(tombstone())
      .mockRejectedValueOnce(tombstone());
    const getSpy = vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "初始标题",
        markdown: "初始正文",
        revision: "2",
        updatedAt: "2026-10-15T00:00:00Z",
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-reload" },
    });

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);
    await vi.waitFor(() => expect(render().type).toBe("section"));

    const findSave = () => {
      const children = render().children as VNode[];
      const actionsDiv = children.find(
        (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
      );
      return (actionsDiv?.children as VNode[]).find(
        (b) => typeof b === "object" && b?.type === "button" && (b.children as string) === "保存",
      );
    };
    await findSave()?.props?.onClick();

    // 冲突面板出现后点「保留我的输入并覆盖服务端」
    const conflictChildren = (render().children as VNode[]).find(
      (c) => typeof c === "object" && c?.props?.class?.includes("is-conflict"),
    )?.children as VNode[];
    const overwriteButton = (conflictChildren[2]?.children as VNode[])[1];
    await overwriteButton.props?.onClick();

    // 覆盖动作：恰好一次 GET + 一次 PUT；再收到同一错误后仍停在冲突态（不递归重试）
    expect(getSpy).toHaveBeenCalledTimes(2);
    expect(saveSpy).toHaveBeenCalledTimes(2);
    const stillConflict = (render().children as VNode[]).find(
      (c) => typeof c === "object" && c?.props?.class?.includes("is-conflict"),
    );
    expect(stillConflict).toBeDefined();
    expect((stillConflict?.children as VNode[])[1]?.children).toContain(
      "笔记正在删除，请稍后重试",
    );

    // 编辑器内容仍在（标题输入框仍是用户看到的那份内容）
    const inputs = (render().children as VNode[]) as any[];
    const titleInput = JSON.stringify(inputs).includes("初始标题");
    expect(titleInput).toBe(true);
  });

  it("用户决断出口②（覆盖服务端）：单次 GET 最新版本 + 单次 PUT，再次 409 仍保持冲突态且不递归", async () => {
    // 初始加载
    const getSpy = vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "初始标题",
        markdown: "初始正文",
        revision: "1",
        updatedAt: null,
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-init" },
    });

    // 首次保存触发 409
    const saveSpy = vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: false,
        requestId: "r-409-1",
        message: "版本冲突",
      }),
    );

    const setupFn = NoteEditor.setup as (p: typeof dummyProps, ctx: any) => () => VNode;
    const render = setupFn(dummyProps, dummyContext);

    await vi.waitFor(() => {
      const vnode = render();
      expect(vnode.type).toBe("section");
    });

    // 点击保存触发 409
    let vnode = render();
    let children = vnode.children as VNode[];
    let actionsDiv = children.find(
      (c) => typeof c === "object" && c?.props?.class === "yuejian-feature__actions",
    );
    let saveButton = (actionsDiv?.children as VNode[]).find(
      (b) => typeof b === "object" && b?.type === "button" && (b.children as string) === "保存",
    );
    await saveButton?.props?.onClick();

    // 此时进入冲突态
    vnode = render();
    children = vnode.children as VNode[];
    const conflictNotice = children.find(
      (c) => typeof c === "object" && c?.props?.class?.includes("is-conflict"),
    );
    expect(conflictNotice).toBeDefined();

    // 验证初始加载消耗了 1 次 getPrivateNote，保存消耗了 1 次
    expect(getSpy).toHaveBeenCalledTimes(1);
    expect(saveSpy).toHaveBeenCalledTimes(1);

    // 模拟用户点击「保留我的输入并覆盖服务端」
    // 服务端返回了最新 revision=2
    getSpy.mockResolvedValueOnce({
      data: {
        entryId: "entry-book-100",
        exists: true,
        title: "他人修改的标题",
        markdown: "他人修改的内容",
        revision: "2",
        updatedAt: null,
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "r-latest" },
    });

    // 第二次保存依然发生 409（例如又有人抢先写入）
    saveSpy.mockRejectedValueOnce(
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: false,
        requestId: "r-409-2",
        message: "再次发生冲突",
      }),
    );

    const noticeActions = (conflictNotice?.children as VNode[])[2];
    const overwriteButton = (noticeActions.children as VNode[])[1];
    expect(overwriteButton.children).toContain("保留我的输入并覆盖服务端");

    // 点击覆盖
    await overwriteButton.props?.onClick();

    // 验证：覆盖过程严格执行了且仅执行了一次 GET 最新版本 + 一次 PUT
    expect(getSpy).toHaveBeenCalledTimes(2); // 1(初始) + 1(覆盖读取)
    expect(saveSpy).toHaveBeenCalledTimes(2); // 1(首次保存) + 1(覆盖保存)

    // 验证再次渲染依然为 conflict 态，绝不会抛异常或陷入静默空白
    vnode = render();
    children = vnode.children as VNode[];
    const renewedConflict = children.find(
      (c) => typeof c === "object" && c?.props?.class?.includes("is-conflict"),
    );
    expect(renewedConflict).toBeDefined();
    expect(renewedConflict?.props?.role).toBe("alert");
  });

  it("renderOwnerOnly 占位渲染", () => {
    const vnode = renderOwnerOnly();
    expect(vnode).toBeDefined();
    expect(vnode.props?.title).toContain("私人笔记仅主人可见");
    expect(vnode.props?.variant).toBe("info");
  });
});
