/**
 * F06 验证：划线与想法页的「缓存优先」行为。
 *
 * 【测试范围】
 * 1. 进入页面只读本地：`listNotebooks` → 选书/恢复选择 → `listEntryAnnotations`，全程**不调** `submitSyncRun`。
 * 2. 同一页面会话内重建组件（相当于切 tab 后回来）能恢复选书/kind/页码，并直接渲染缓存正文。
 * 3. 卸载时取消在途请求（token 的 AbortSignal 变为 aborted）。
 * 4. 快速切书：先发的慢响应不得写入后选的书（写入前复核 entryId+kind）。
 * 5. 未缓存 + 远端计数>0 → 显式显示“尚未缓存/不完整”，并提供「抓取本书笔记」按钮。
 * 6. 显式抓取只提交 `components: ["ANNOTATIONS"]`；上游失败时旧缓存保留 + 失败提示。
 * 7. notebooks 与 annotations 分页都能请求下一页（不只看到第一页）。
 *
 * 【实现方式】
 * - 用 `createRenderer` 自建最小 host（Node 环境无 DOM），因此是**真实挂载**：onUnmounted、
 *   响应式重渲染、AbortSignal 取消都是真的；不是只调 setup() 模拟。
 * - 网络层用 `vi.spyOn` 替代 `shared/api` 的具名导出，记录每次调用的参数（相当于网络记录）。
 *
 * 【诚实边界】
 * - 本测试证明前端**不发**额外同步请求、并且只在用户点击时提交，且 components 参数只含 ANNOTATIONS；
 *   但它不证明真实 Halo/微信读书上游的行为，也不证明重启后数据库里数据仍在（那是 T0/T8 实例验收）。
 * - “页面重建”用重新 mount 模拟（真实场景是 panel.ts 的 key 重建）；不覆盖浏览器刷新后的跨会话恢复，
 *   也不存储任何内容到 localStorage/sessionStorage（本页没有写存储）。
 */

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createRenderer, h, nextTick, type Component } from "vue";

import * as api from "../src/shared/api";
import { YuejianApiError } from "../src/shared/http";
import { AnnotationsPage } from "../src/reading/features/annotations-page";
import { ExcerptsPage } from "../src/reading/features/excerpts-page";

/* ------------------------------------------------------------------ 最小 host */

interface HostNode {
  type: string | Component;
  props: Record<string, unknown>;
  children: HostNode[];
  parent: HostNode | null;
  text?: string;
}

function hostNode(type: string | Component, text?: string): HostNode {
  return { type, props: {}, children: [], parent: null, text };
}

function createHostRenderer() {
  return createRenderer<HostNode, HostNode>({
    patchProp(el, key, _prev, next) {
      el.props[key] = next;
    },
    insert(child, parent, anchor) {
      child.parent = parent;
      const index = anchor ? parent.children.indexOf(anchor) : -1;
      if (index >= 0) {
        parent.children.splice(index, 0, child);
      } else {
        parent.children.push(child);
      }
    },
    remove(child) {
      const parent = child.parent;
      if (!parent) {
        return;
      }
      const index = parent.children.indexOf(child);
      if (index >= 0) {
        parent.children.splice(index, 1);
      }
      child.parent = null;
    },
    createElement(type) {
      return hostNode(type as string | Component);
    },
    createText(text) {
      return hostNode("#text", String(text));
    },
    createComment(text) {
      return hostNode("#comment", String(text));
    },
    setText(node, text) {
      node.text = String(text);
    },
    setElementText(node, text) {
      node.children = [];
      node.text = String(text);
    },
    parentNode(node) {
      return node.parent;
    },
    nextSibling(node) {
      const parent = node.parent;
      if (!parent) {
        return null;
      }
      const index = parent.children.indexOf(node);
      return index >= 0 ? (parent.children[index + 1] ?? null) : null;
    },
  });
}

function walk(node: HostNode, visit: (node: HostNode) => void): void {
  visit(node);
  node.children.forEach((child) => walk(child, visit));
}

function textOf(node: HostNode): string {
  const parts: string[] = [];
  const collect = (current: HostNode): void => {
    if (current.type === "#comment") {
      return;
    }
    if (current.type === "#text") {
      if (current.text) {
        parts.push(current.text);
      }
      return;
    }
    if (current.children.length === 0 && typeof current.text === "string" && current.text) {
      parts.push(current.text);
      return;
    }
    current.children.forEach(collect);
  };
  collect(node);
  return parts.join(" ");
}

function findAll(root: HostNode, predicate: (node: HostNode) => boolean): HostNode[] {
  const found: HostNode[] = [];
  walk(root, (node) => {
    if (predicate(node)) {
      found.push(node);
    }
  });
  return found;
}

function buttonsByText(root: HostNode, label: string): HostNode[] {
  return findAll(root, (node) => node.type === "button" && textOf(node).trim() === label);
}

function click(node: HostNode): void {
  const handler = node.props.onClick as (() => void) | undefined;
  expect(handler, `节点应带 onClick（节点文本：${textOf(node)}）`).toBeTypeOf("function");
  handler!();
}

/* ------------------------------------------------------------------ 测试夹具 */

const OWNER = { csrfToken: "csrf-token-t8" };

function envelope<T>(data: T) {
  return { data, meta: { requestId: "r-t8", fetchedAt: "2026-10-22T00:00:00Z", stale: false } };
}

function notebook(entryId: string, title: string) {
  return {
    entryId,
    bookId: "bid-" + entryId,
    title,
    author: "作者",
    coverUrl: null,
    highlightCount: 2,
    thoughtCount: 1,
    bookmarkCount: null,
    inShelf: true,
  };
}

function notebooksPage(items: ReturnType<typeof notebook>[], page = 1, total = items.length) {
  return envelope({ items, page, size: 50, total });
}

function annotation(annotationId: string, text: string) {
  return {
    annotationId,
    kind: "HIGHLIGHT" as const,
    chapterUid: "c1",
    chapterTitle: "第一章",
    range: "1-2",
    text,
    abstractText: null,
    createdAt: "2026-10-01T00:00:00Z",
  };
}

function annotationsPage(params: {
  items: ReturnType<typeof annotation>[];
  state?: "FRESH" | "UNFETCHED";
  remoteTotal?: number | null;
  completeness?: "COMPLETE" | "PARTIAL" | null;
  page?: number;
  total?: number;
}) {
  return envelope({
    kind: "HIGHLIGHT" as const,
    state: params.state ?? "FRESH",
    completeness: params.completeness ?? "COMPLETE",
    remoteTotal: params.remoteTotal ?? params.items.length,
    items: params.items,
    page: params.page ?? 1,
    size: 50,
    total: params.total ?? params.items.length,
  });
}

function entryDetail(entryId: string) {
  return envelope({
    entry: { spec: { title: "书-" + entryId } },
    capabilities: { detail: true, progress: true },
    components: { detail: { state: "FRESH", fetchedAt: null, completeness: null, lastError: null } },
  });
}

function emptyPublications() {
  return envelope({ items: [], page: 1, size: 20, total: 0 });
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

/** 多轮刷新：vue 的调度 + 页面里串行的 await 都需要被跑完。 */
async function flush(rounds = 8): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await nextTick();
    await Promise.resolve();
  }
}

/* ------------------------------------------------------------------ 测试主体 */

describe("F06：划线与想法页缓存优先", () => {
  let app: ReturnType<ReturnType<typeof createHostRenderer>["createApp"]> | null = null;
  let root: HostNode;

  function mountPage(): HostNode {
    const renderer = createHostRenderer();
    root = hostNode("root");
    const Root = {
      name: "TestRoot",
      setup() {
        return () => h(AnnotationsPage as Component, { owner: OWNER });
      },
    };
    app = renderer.createApp(Root);
    app.mount(root);
    return root;
  }

  beforeEach(async () => {
    vi.restoreAllMocks();
    // window 的最小实现：NoteEditor 会注册 beforeunload，sync-run 用 setTimeout 轮询。
    const g = globalThis as unknown as { window?: Record<string, unknown> };
    g.window = {
      setTimeout: (handler: () => void, timeout?: number) =>
        setTimeout(handler, timeout) as unknown as number,
      clearTimeout: (id?: number) => clearTimeout(id as unknown as NodeJS.Timeout),
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
    };

    vi.spyOn(api, "listNotebooks").mockResolvedValue(
      notebooksPage([notebook("e-1", "书一"), notebook("e-2", "书二")]),
    );
    vi.spyOn(api, "getEntry").mockImplementation(async (entryId: string) => entryDetail(entryId));
    vi.spyOn(api, "listEntryAnnotations").mockResolvedValue(
      annotationsPage({ items: [annotation("a-1", "cached-highlight-e1")] }),
    );
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(emptyPublications());
    vi.spyOn(api, "listPublicAnnotations").mockResolvedValue(emptyPublications());
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(
      envelope({
        entryId: "e-1",
        exists: false,
        title: "",
        markdown: "",
        revision: null,
        updatedAt: null,
      }),
    );
  });

  afterEach(() => {
    app?.unmount();
    app = null;
    vi.restoreAllMocks();
  });

  it("进入页面只读本地 GET，不发任何同步请求", async () => {
    const submit = vi.spyOn(api, "submitSyncRun");

    mountPage();
    await flush();

    expect(api.listNotebooks).toHaveBeenCalledTimes(1);
    expect(api.listNotebooks).toHaveBeenCalledWith({ page: 1, size: 50, q: undefined }, OWNER, expect.anything());
    expect(api.listEntryAnnotations).not.toHaveBeenCalled();
    expect(submit).not.toHaveBeenCalled();

    const bookButton = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    )[0];
    expect(bookButton).toBeDefined();
    click(bookButton);
    await flush();

    expect(api.listEntryAnnotations).toHaveBeenCalledTimes(1);
    expect(api.listEntryAnnotations).toHaveBeenCalledWith(
      "e-1",
      { kind: "HIGHLIGHT", page: 1, size: 50 },
      OWNER,
      expect.anything(),
    );
    expect(textOf(root)).toContain("cached-highlight-e1");
    expect(submit).not.toHaveBeenCalled();

    // UI-R2（t6）：卡片带三重区分钩子（新视觉类 + 旧断言类），页面保持纯查看
    const cards = findAll(
      root,
      (node) =>
        typeof node.props.class === "string" &&
        node.props.class.includes("yuejian-annotations__card"),
    );
    expect(cards).toHaveLength(1);
    expect(cards[0].props.class).toContain("is-highlight");
    expect(cards[0].props.class).toContain("yuejian-feature__annotation");
    const kindTags = findAll(
      root,
      (node) =>
        typeof node.props.class === "string" &&
        node.props.class.includes("yuejian-annotations__kind"),
    );
    expect(kindTags).toHaveLength(1);
    expect(kindTags[0].props.class).toContain("is-highlight");

    const pageText = textOf(root);
    expect(pageText).not.toContain("私人笔记");
    expect(pageText).not.toContain("去 Console 编辑");
    const allButtons = findAll(root, (node) => node.type === "button").map((btn) =>
      textOf(btn).trim(),
    );
    for (const forbidden of ["发布", "撤回", "编辑", "删除"]) {
      expect(allButtons.join(" ")).not.toContain(forbidden);
    }
  });

  it("切 tab 后重建页面：恢复上次选书并直接渲染缓存（仍无同步请求）", async () => {
    const submit = vi.spyOn(api, "submitSyncRun");

    // 第一次进入 + 选中 e-1（上一次测试已建立 lastSelection，这里再点一次确保确定）。
    mountPage();
    await flush();
    const firstBook = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    )[0];
    click(firstBook);
    await flush();
    const callsBeforeRemount = vi.mocked(api.listEntryAnnotations).mock.calls.length;

    // 模拟 panel.ts 用 key 重建：卸载后重新挂载（同一模块会话，lastSelection 仍在）。
    app?.unmount();
    app = null;
    mountPage();
    await flush();

    expect(api.listEntryAnnotations).toHaveBeenCalledTimes(callsBeforeRemount + 1);
    expect(vi.mocked(api.listEntryAnnotations).mock.calls.at(-1)?.[0]).toBe("e-1");
    expect(textOf(root)).toContain("cached-highlight-e1");
    expect(submit).not.toHaveBeenCalled();
  });

  it("卸载时取消在途请求（AbortSignal 变 aborted）", async () => {
    const pending = deferred<ReturnType<typeof annotationsPage>>();
    let capturedSignal: AbortSignal | undefined;
    vi.spyOn(api, "listEntryAnnotations").mockImplementation(async (...args: unknown[]) => {
      capturedSignal = (args[3] as { signal?: AbortSignal } | undefined)?.signal;
      return pending.promise;
    });

    mountPage();
    await flush();
    const secondBook = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    )[1];
    click(secondBook);
    await flush(2);

    expect(capturedSignal).toBeDefined();
    app?.unmount();
    app = null;

    expect(capturedSignal?.aborted).toBe(true);
  });

  it("快速切书：先发的慢响应不会写进后选的书", async () => {
    const slow = deferred<ReturnType<typeof annotationsPage>>();
    vi.spyOn(api, "listEntryAnnotations").mockImplementation(async (entryId: string) => {
      if (entryId === "e-1") {
        return slow.promise;
      }
      return annotationsPage({ items: [annotation("a-b", "cached-highlight-e2")] });
    });

    mountPage();
    await flush();
    const books = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    );
    click(books[0]); // e-1：慢
    await flush(2);
    // 先确认慢请求真的发出去了（否则下面的“旧响应不覆盖”就是空断言）。
    expect(api.listEntryAnnotations).toHaveBeenCalledWith(
      "e-1",
      expect.anything(),
      OWNER,
      expect.anything(),
    );
    click(books[1]); // e-2：快
    await flush(4);
    expect(textOf(root)).toContain("cached-highlight-e2");

    // 慢响应现在才回来：不得覆盖 e-2 的内容。
    slow.resolve(annotationsPage({ items: [annotation("a-a", "cached-highlight-e1")] }));
    await flush(6);

    expect(textOf(root)).toContain("cached-highlight-e2");
    expect(textOf(root)).not.toContain("cached-highlight-e1");
  });

  it("未缓存且远端计数>0：显示“尚未缓存/不完整”并提供显式抓取按钮", async () => {
    vi.spyOn(api, "listEntryAnnotations").mockResolvedValue(
      annotationsPage({ items: [], state: "UNFETCHED", remoteTotal: 3, completeness: "PARTIAL" }),
    );
    const submit = vi.spyOn(api, "submitSyncRun");

    mountPage();
    await flush();
    const books = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    );
    click(books[0]);
    await flush();

    const text = textOf(root);
    expect(text).toContain("尚未缓存");
    expect(text).toContain("远端已知 3 条");
    // 诊断条只显示中文：不直出 PARTIAL/UNFETCHED 等契约内部取值
    expect(text).toContain("完整性：部分");
    expect(text).toContain("同步状态：尚未缓存");
    expect(text).toContain("不完整");
    expect(text).not.toContain("PARTIAL");
    expect(text).not.toContain("UNFETCHED");
    expect(buttonsByText(root, "抓取本书笔记")).toHaveLength(1);
    expect(submit).not.toHaveBeenCalled();
  });

  it("显式抓取只提交 ANNOTATIONS；上游失败时保留旧缓存并给失败提示", async () => {
    vi.spyOn(api, "submitSyncRun").mockResolvedValue(
      envelope({ runId: "run-t8", created: true, kind: "BOOK", state: "QUEUED" }),
    );
    const getRun = vi.spyOn(api, "getSyncRun").mockResolvedValue(
      envelope({
        runId: "run-t8",
        kind: "BOOK",
        entryId: "e-1",
        trigger: "MANUAL",
        state: "FAILED",
        startedAt: null,
        finishedAt: null,
        message: "上游超时",
        components: [{ name: "ANNOTATIONS", itemCount: 0, state: "FAILED", message: "上游超时" }],
        retryable: true,
        retryHint: null,
      }),
    );

    mountPage();
    await flush();
    const books = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    );
    click(books[0]);
    await flush();
    expect(textOf(root)).toContain("cached-highlight-e1");

    click(buttonsByText(root, "抓取本书笔记")[0]);
    // sync-run 的轮询间隔是 1500ms（真实定时器），等它跑完一轮。
    await new Promise((resolve) => setTimeout(resolve, 1700));
    await flush(8);

    expect(api.submitSyncRun).toHaveBeenCalledTimes(1);
    expect(api.submitSyncRun).toHaveBeenCalledWith(
      { kind: "BOOK", entryId: "e-1", components: ["ANNOTATIONS"] },
      OWNER,
      expect.anything(),
    );
    expect(getRun).toHaveBeenCalled();
    // 上游失败：缓存正文仍在，并出现失败提示。
    expect(textOf(root)).toContain("cached-highlight-e1");
    expect(textOf(root)).toContain("上游同步未完全成功");
    expect(textOf(root)).toContain("上游超时");
  }, 10_000);

  it("R2-04：同步状态消息与提交报错屏蔽 SKILL_UPGRADE_REQUIRED 与原始错误码", async () => {
    vi.spyOn(api, "submitSyncRun")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "UPSTREAM_FAILED",
          status: 502,
          retryable: true,
          requestId: "r-ann-fail",
          message: "上游抓取暂不可用",
        }),
      )
      .mockResolvedValueOnce(
        envelope({ runId: "run-r204", created: true, kind: "BOOK", state: "QUEUED" }),
      );
    vi.spyOn(api, "getSyncRun").mockResolvedValue(
      envelope({
        runId: "run-r204",
        kind: "BOOK",
        entryId: "e-1",
        trigger: "MANUAL",
        state: "FAILED",
        startedAt: null,
        finishedAt: null,
        message: "微信读书 Skill 有新版本，请升级 skill（SKILL.md / upgrade_url）",
        components: [{ name: "ANNOTATIONS", itemCount: 0, state: "FAILED", message: "SKILL_UPGRADE_REQUIRED" }],
        retryable: true,
        retryHint: null,
      }),
    );

    mountPage();
    await flush();
    const books = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    );
    click(books[0]);
    await flush();

    // 第一次触发：提交报错剥离（UPSTREAM_FAILED）
    click(buttonsByText(root, "抓取本书笔记")[0]);
    await flush(6);
    const submitErrText = textOf(root);
    expect(submitErrText).toContain("上游抓取暂不可用");
    expect(submitErrText).not.toContain("UPSTREAM_FAILED");

    // 第二次触发：轮询终态消息命中 Skill 升级特征时映射为通用服务不可用提示
    click(buttonsByText(root, "抓取本书笔记")[0]);
    await new Promise((resolve) => setTimeout(resolve, 1700));
    await flush(8);

    const runErrText = textOf(root);
    expect(runErrText).toContain("上游同步未完全成功：微信读书服务暂时不可用，请稍后重试。本地缓存已保留，可稍后重试。");
    expect(runErrText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(runErrText).not.toContain("SKILL.md");
    expect(runErrText).not.toContain("upgrade_url");
    expect(runErrText).not.toContain("。。");
  }, 10_000);

  it("notebooks 与 annotations 分页都能请求下一页", async () => {
    vi.spyOn(api, "listNotebooks").mockResolvedValue(
      notebooksPage([notebook("e-1", "书一")], 1, 120),
    );
    vi.spyOn(api, "listEntryAnnotations").mockResolvedValue(
      annotationsPage({ items: [annotation("a-1", "cached-highlight-e1")], page: 1, total: 120 }),
    );

    mountPage();
    await flush();
    const books = findAll(root, (node) =>
      typeof node.props.class === "string" && node.props.class.includes("yuejian-feature__list-item"),
    );
    click(books[0]);
    await flush();

    const nextButtons = buttonsByText(root, "下一页");
    expect(nextButtons.length).toBeGreaterThanOrEqual(2);

    click(nextButtons[0]); // 笔记本分页
    await flush();
    expect(api.listNotebooks).toHaveBeenLastCalledWith(
      { page: 2, size: 50, q: undefined },
      OWNER,
      expect.anything(),
    );

    const nextAfter = buttonsByText(root, "下一页");
    click(nextAfter[nextAfter.length - 1]); // 单书笔记分页
    await flush();
    expect(api.listEntryAnnotations).toHaveBeenLastCalledWith(
      "e-1",
      { kind: "HIGHLIGHT", page: 2, size: 50 },
      OWNER,
      expect.anything(),
    );
  });
});

/* --------------------------------------------------------------- UI-R2（t6）：访客摘录 */

describe("UI-R2（t6）：访客摘录只走 P 组，且保持三重区分与纯查看", () => {
  let app: ReturnType<ReturnType<typeof createHostRenderer>["createApp"]> | null = null;
  let root: HostNode;

  afterEach(() => {
    app?.unmount();
    app = null;
    vi.restoreAllMocks();
  });

  it("只调用 P 组 listPublicAnnotations，渲染划线/想法两类卡片，时间不直出 ISO", async () => {
    const publicSpy = vi.spyOn(api, "listPublicAnnotations").mockResolvedValue(
      envelope({
        items: [
          {
            publicationId: "pub-h",
            bookPublicationId: "pub-book",
            bookTitle: "书甲",
            kind: "HIGHLIGHT" as const,
            text: "公开划线内容",
            abstract: null,
            chapterTitle: "第一章",
            publishedAt: "2026-10-01T00:00:00Z",
          },
          {
            publicationId: "pub-t",
            bookPublicationId: "pub-book",
            bookTitle: "书甲",
            kind: "THOUGHT" as const,
            text: "公开想法内容",
            abstract: "引用的公开原文",
            chapterTitle: "第二章",
            publishedAt: "2026-10-02T00:00:00Z",
          },
        ],
        page: 1,
        size: 20,
        total: 2,
      }) as never,
    );
    const ownerOnlySpies = [
      vi.spyOn(api, "listNotebooks"),
      vi.spyOn(api, "getEntry"),
      vi.spyOn(api, "listEntryAnnotations"),
      vi.spyOn(api, "submitSyncRun"),
      vi.spyOn(api, "getPrivateNote"),
      vi.spyOn(api, "listOwnerPublications"),
    ];

    const renderer = createHostRenderer();
    root = hostNode("root");
    const Root = {
      name: "ExcerptsTestRoot",
      setup() {
        return () => h(ExcerptsPage as Component);
      },
    };
    app = renderer.createApp(Root);
    app.mount(root);
    await flush();

    expect(publicSpy).toHaveBeenCalledTimes(1);
    for (const spy of ownerOnlySpies) {
      expect(spy).not.toHaveBeenCalled();
    }

    const text = textOf(root);
    expect(text).toContain("公开划线内容");
    expect(text).toContain("公开想法内容");
    expect(text).toContain("引用的公开原文");
    expect(text).toContain("划线");
    expect(text).toContain("想法");
    // 时间本地化：不直出后端 ISO 串
    expect(text).not.toContain("2026-10-01T00:00:00Z");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);

    const cards = findAll(
      root,
      (node) =>
        typeof node.props.class === "string" &&
        node.props.class.includes("yuejian-annotations__card"),
    );
    expect(cards).toHaveLength(2);
    expect(cards[0].props.class).toContain("is-highlight");
    expect(cards[1].props.class).toContain("is-thought");

    const kinds = findAll(
      root,
      (node) =>
        typeof node.props.class === "string" &&
        node.props.class.includes("yuejian-annotations__kind"),
    );
    expect(kinds).toHaveLength(2);

    // 纯查看：没有任何发布/撤回/编辑按钮
    const buttonTexts = findAll(root, (node) => node.type === "button").map((btn) =>
      textOf(btn).trim(),
    );
    for (const forbidden of ["发布", "撤回", "编辑", "删除"]) {
      expect(buttonTexts.join(" ")).not.toContain(forbidden);
    }
  });
});
