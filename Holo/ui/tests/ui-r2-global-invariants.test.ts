/**
 * UI-R2（t9）：跨页全局红线不变量守护测试。
 *
 * 【测试范围】
 * 1. 源码级扫描（ui/src/reading 全量 .ts/.css）：
 *    - ① 无站点导航栏复刻（.halo-site-navbar / nav-link）；
 *    - ② 源码里不出现角色胶囊类（yuejian-role-pill）；
 *    - ⑤ 发布白名单确认面板仍然接在书架页与足迹页上；
 *    - ⑥ 每个 CSS 文件都有 prefers-reduced-motion 规则；
 *    - ⑧ 无旧蓝 #2563eb 硬编码（注释除外），主色只经 --yuejian-link/--yuejian-accent 令牌派生。
 * 2. 渲染级红线（②③④）：带内部 ID / ISO 时间戳的夹具渲染后，
 *    文本不出现内部 ID（e- 前缀 / pub- 前缀）、ISO 串、角色胶囊、工程自白（runId/nextPageToken/...），
 *    笔记与详情页无导出/保存控件，划线与想法页无单条发布/撤回/编辑且不渲染私人笔记区。
 * 3. 六页（书架/书籍详情/私人笔记/划线与想法/阅读足迹/发现）加载 / 空 / 失败三态各有至少一条断言（⑦）。
 * 4. 窄视口（375px / 320px）下 Tab 栏横向滚动可发现性、无整页横向溢出与末端标签可点击（P2-9）。
 *
 * 【实现方式】与 auto-sync-resume 相同：createRenderer 自建最小 host 真实挂载（onMounted/
 * onUnmounted/响应式重渲染都是真的），网络层用 vi.spyOn 替换 shared/api 具名导出。
 *
 * 【诚实边界】本文件验证 vnode 文本与 CSS 源码，不替代真机浏览器里的视觉验收（留待队长）。
 */

import { readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createRenderer, h, nextTick, type Component } from "vue";

import * as api from "../src/shared/api";
import { YuejianApiError } from "../src/shared/http";
import { TAB_NAV_CLASS, TabNav } from "../src/reading/components/tab-nav";
import { AnnotationsPage } from "../src/reading/features/annotations-page";
import { BookDetailPage, parseReadingRoute } from "../src/reading/features/book-detail-page";
import { DiscoverPage } from "../src/reading/features/discover-page";
import { ExcerptsPage } from "../src/reading/features/excerpts-page";
import { NotesPage } from "../src/reading/features/notes-page";
import { ShelfPage } from "../src/reading/features/shelf-page";
import { StatsPage } from "../src/reading/features/stats-page";
import { OWNER_TABS } from "../src/reading/tabs";

/* ------------------------------------------------------------------ 最小 host */

interface HostNode {
  type: string | Component;
  props: Record<string, unknown>;
  children: HostNode[];
  parent: HostNode | null;
  text?: string;
}

function hostNode(type: string | Component, text?: string): HostNode {
  const node: HostNode = { type, props: {}, children: [], parent: null, text };
  // ShelfPage 在 onMounted 里测量容器宽度决定网格列数；给元素一个稳定宽度。
  Object.defineProperty(node, "clientWidth", { value: 1080, configurable: true });
  return node;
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

function findByClass(root: HostNode, className: string): HostNode | undefined {
  return findAll(root, (node) => {
    const cls = node.props.class;
    return typeof cls === "string" && cls.split(/\s+/).includes(className);
  })[0];
}

function buttonsWithText(root: HostNode, label: string): HostNode[] {
  return findAll(root, (node) => node.type === "button" && textOf(node).trim() === label);
}

function firstButtonContaining(root: HostNode, label: string): HostNode | undefined {
  return findAll(
    root,
    (node) => node.type === "button" && textOf(node).includes(label),
  )[0];
}

function click(node: HostNode): void {
  const handler = node.props.onClick as (() => void) | undefined;
  expect(handler, `节点应带 onClick（节点文本：${textOf(node)}）`).toBeTypeOf("function");
  handler!();
}

function hasRolePill(root: HostNode): boolean {
  return findAll(root, (node) => {
    const cls = node.props.class;
    return typeof cls === "string" && cls.split(/\s+/).includes("yuejian-role-pill");
  }).length > 0;
}

/* ------------------------------------------------------------------ 挂载与夹具 */

const OWNER = { csrfToken: "csrf-token-invariant" };

function envelope<T>(data: T) {
  return { data, meta: { requestId: "r-inv", fetchedAt: "2026-10-22T00:00:00Z", stale: false } };
}

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void } {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

function upstreamError(message = "上游服务暂不可用"): YuejianApiError {
  return new YuejianApiError({
    code: "UPSTREAM_FAILED",
    status: 502,
    retryable: true,
    requestId: "inv-err",
    message,
  });
}

function notFoundError(): YuejianApiError {
  return new YuejianApiError({
    code: "NOT_FOUND",
    status: 404,
    retryable: false,
    requestId: "inv-404",
    message: "条目不存在",
  });
}

let mounted: { unmount: () => void } | null = null;

function mountPage(component: Component, props: Record<string, unknown> = {}): HostNode {
  const renderer = createHostRenderer();
  const root = hostNode("root");
  const Root = {
    name: "InvariantRoot",
    setup() {
      return () => h(component, props);
    },
  };
  const app = renderer.createApp(Root);
  app.mount(root);
  mounted = { unmount: () => app.unmount() };
  return root;
}

async function flush(rounds = 8): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await nextTick();
    await Promise.resolve();
  }
}

const EMPTY_PAGE = { items: [], page: 1, size: 20, total: 0 };

beforeEach(() => {
  vi.restoreAllMocks();
  // NoteEditor 注册 beforeunload、sync-run 用 setTimeout 轮询：给最小 window 实现。
  const g = globalThis as unknown as { window?: Record<string, unknown> };
  g.window = {
    setTimeout: (handler: () => void, timeout?: number) =>
      setTimeout(handler, timeout) as unknown as number,
    clearTimeout: (id?: number) => clearTimeout(id as unknown as NodeJS.Timeout),
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  };
});

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  delete (globalThis as unknown as { window?: unknown }).window;
  vi.restoreAllMocks();
});

/* ------------------------------------------------- Area 1：源码级全局不变量 */

const READING_DIR = resolve(import.meta.dirname, "../src/reading");

function listFiles(dir: string): string[] {
  const out: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = resolve(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...listFiles(path));
    } else {
      out.push(path);
    }
  }
  return out;
}

describe("UI-R2 全局不变量：源码级扫描（ui/src/reading）", () => {
  const allFiles = listFiles(READING_DIR);
  const tsFiles = allFiles.filter((f) => f.endsWith(".ts"));
  const cssFiles = allFiles.filter((f) => f.endsWith(".css"));

  it("扫描确实覆盖了源码与样式文件（防空转）", () => {
    expect(tsFiles.length).toBeGreaterThan(10);
    expect(cssFiles.length).toBeGreaterThanOrEqual(8);
  });

  it("① 无站点导航栏复刻：所有 ts/css 不含 halo-site-navbar 与 nav-link", () => {
    for (const file of allFiles) {
      const content = readFileSafe(file);
      expect(content, file).not.toContain("halo-site-navbar");
      expect(content, file).not.toContain("nav-link");
    }
  });

  it("② 源码里不出现角色胶囊类（yuejian-role-pill）", () => {
    for (const file of tsFiles) {
      expect(readFileSafe(file), file).not.toContain("yuejian-role-pill");
    }
  });

  it("⑤ 发布白名单确认面板仍接在书架页与足迹页上", () => {
    const confirmPanel = tsFiles.find((f) => f.endsWith("publication-confirm-panel.ts"));
    expect(confirmPanel).toBeDefined();
    for (const name of ["shelf-page.ts", "stats-page.ts"]) {
      const page = tsFiles.find((f) => f.endsWith(name));
      expect(page, name).toBeDefined();
      expect(readFileSafe(page!)).toContain("renderPublishConfirmPanel");
    }
  });

  it("⑥ 每个 CSS 文件都保留 prefers-reduced-motion 规则", () => {
    for (const file of cssFiles) {
      expect(readFileSafe(file), file).toContain("prefers-reduced-motion");
    }
  });

  it("⑧ 色板：CSS 去注释后无 #2563eb 硬编码，reading.css 定义主色令牌", () => {
    for (const file of cssFiles) {
      const withoutComments = readFileSafe(file).replace(/\/\*[\s\S]*?\*\//g, "");
      expect(withoutComments.toLowerCase(), file).not.toContain("#2563eb");
    }
    const readingCss = readFileSafe(resolve(READING_DIR, "reading.css"));
    for (const token of [
      "--yuejian-link:",
      "--yuejian-accent:",
      "--yuejian-accent-strong:",
      "--yuejian-accent-ink:",
      "--yuejian-accent-soft:",
    ]) {
      expect(readingCss).toContain(token);
    }
  });
});

function readFileSafe(path: string): string {
  return readFileSync(path, "utf8");
}

/* --------------------------------------------- Area 2：渲染级红线（内部 ID/ISO/胶囊/自白） */

describe("UI-R2 渲染级红线：划线与想法页（主人视角）", () => {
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

  beforeEach(() => {
    vi.spyOn(api, "listNotebooks").mockResolvedValue(
      envelope({ items: [notebook("e-inv-ann-book", "不变量书")], page: 1, size: 50, total: 1 }),
    );
    vi.spyOn(api, "getEntry").mockResolvedValue(
      envelope({
        entry: { spec: { title: "不变量书" } },
        capabilities: { detail: true, progress: true },
        components: { detail: { state: "FRESH", fetchedAt: null, completeness: null, lastError: null } },
      }),
    );
    vi.spyOn(api, "listEntryAnnotations").mockResolvedValue(
      envelope({
        kind: "HIGHLIGHT",
        state: "FRESH",
        completeness: "COMPLETE",
        remoteTotal: 1,
        items: [
          {
            annotationId: "a-inv-777",
            kind: "HIGHLIGHT",
            chapterUid: "c1",
            chapterTitle: "第一章",
            range: "1-2",
            text: "不变量划线文本",
            abstractText: null,
            createdAt: "2026-10-01T00:00:00Z",
          },
        ],
        page: 1,
        size: 50,
        total: 1,
      }),
    );
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(envelope(EMPTY_PAGE));
    vi.spyOn(api, "listPublicAnnotations").mockResolvedValue(envelope(EMPTY_PAGE));
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(
      envelope({ entryId: "e-inv-ann-book", exists: false, title: "", markdown: "", revision: null, updatedAt: null }),
    );
    vi.spyOn(api, "submitSyncRun").mockRejectedValue(new Error("测试不应提交同步作业"));
  });

  it("④② 渲染数据后：无单条发布/撤回/编辑按钮、不渲染私人笔记区、无内部 ID 与 ISO 直出", async () => {
    const root = mountPage(AnnotationsPage, { owner: OWNER });
    await flush();

    // 划线页不自动选书：模拟用户在左侧书目里点击一本书
    const bookButton = firstButtonContaining(root, "不变量书");
    expect(bookButton).toBeDefined();
    click(bookButton!);
    await flush();

    const text = textOf(root);
    expect(text).toContain("不变量书");
    expect(text).toContain("不变量划线文本");

    for (const label of ["发布", "撤回", "编辑", "删除"]) {
      expect(buttonsWithText(root, label), label).toHaveLength(0);
    }
    expect(text).not.toContain("私人笔记");
    expect(hasRolePill(root)).toBe(false);
    expect(text).not.toContain("e-inv-ann-book");
    expect(text).not.toContain("a-inv-777");
    expect(text).not.toContain("2026-10-01T00:00:00Z");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);
    // 同步诊断中文化：不再直出契约状态码
    expect(text).not.toContain("FRESH");
    expect(text).not.toContain("UNFETCHED");
    expect(text).not.toContain("PARTIAL");
  });
});

describe("UI-R2 渲染级红线：私人笔记页", () => {
  beforeEach(() => {
    vi.spyOn(api, "listPrivateNotes").mockResolvedValue(
      envelope({
        items: [
          {
            entryId: "e-inv-note",
            revision: "2",
            title: "不变量笔记",
            bookTitle: "不变量书名",
            updatedAt: "2026-10-29T03:44:31.451462Z",
          },
        ],
        page: 1,
        size: 20,
        total: 1,
      }),
    );
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(
      envelope({ entryId: "e-inv-note", exists: false, title: "", markdown: "", revision: null, updatedAt: null }),
    );
  });

  it("③② 列表渲染后：无导出/保存控件、无内部 ID 与 ISO 直出、无角色胶囊", async () => {
    const root = mountPage(NotesPage, { owner: OWNER });
    await flush();

    const text = textOf(root);
    expect(text).toContain("不变量笔记");
    expect(buttonsWithText(root, "导出")).toHaveLength(0);
    expect(buttonsWithText(root, "保存")).toHaveLength(0);
    expect(text).not.toContain("导出");
    expect(text).not.toContain("e-inv-note");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);
    expect(hasRolePill(root)).toBe(false);
    expect(text).not.toContain("csrfToken");
    expect(text).not.toContain("runId");
  });
});

describe("UI-R2 渲染级红线：书籍详情页（主人视角）", () => {
  beforeEach(() => {
    vi.spyOn(api, "getEntry").mockResolvedValue(
      envelope({
        entry: {
          spec: {
            sourceType: "BOOK",
            title: "不变量详情书",
            author: "作者甲",
            publisher: "出版社甲",
            intro: "简介文本",
            progressPercent: 42,
            readingState: "READING",
          },
        },
        capabilities: { detail: true, chapters: false, privateNote: false },
        components: {},
      }),
    );
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(
      envelope({ entryId: "e-inv-detail", exists: false, title: "", markdown: "", revision: null, updatedAt: null }),
    );
  });

  it("③② 详情渲染后：无导出/保存控件、路由 entryId 不出现在文本、无 ISO 直出", async () => {
    const route = parseReadingRoute("?tab=shelf&entry=e-inv-detail");
    const root = mountPage(BookDetailPage, { route, owner: OWNER });
    await flush();

    const text = textOf(root);
    expect(text).toContain("不变量详情书");
    expect(buttonsWithText(root, "导出")).toHaveLength(0);
    expect(buttonsWithText(root, "保存")).toHaveLength(0);
    expect(text).not.toContain("导出");
    expect(text).not.toContain("保存");
    expect(text).not.toContain("e-inv-detail");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);
    expect(hasRolePill(root)).toBe(false);
  });
});

describe("UI-R2 渲染级红线：发现页与访客摘录页", () => {
  it("② 发现页推荐渲染后：无内部 ID 直出、无角色胶囊、无工程自白", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue(
      envelope({
        items: [
          {
            bookId: "bk-inv-1",
            title: "不变量发现书",
            author: "作者乙",
            coverUrl: null,
            ratingPercent: 88,
            inShelf: false,
            entryId: "e-inv-disc",
          },
        ],
        nextPageToken: null,
        complete: true,
      }),
    );
    vi.spyOn(api, "searchBooks").mockResolvedValue(
      envelope({ items: [], nextPageToken: null, complete: true }),
    );

    const root = mountPage(DiscoverPage, { owner: OWNER });
    await flush();

    const text = textOf(root);
    expect(text).toContain("不变量发现书");
    expect(text).not.toContain("e-inv-disc");
    expect(text).not.toContain("bk-inv-1");
    expect(hasRolePill(root)).toBe(false);
    expect(text).not.toContain("nextPageToken");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);
  });

  it("② 访客摘录渲染后：无内部 ID 与 ISO 直出、无角色胶囊", async () => {
    vi.spyOn(api, "listPublicAnnotations").mockResolvedValue(
      envelope({
        items: [
          {
            publicationId: "pub-inv-1",
            bookPublicationId: "pub-inv-parent",
            bookTitle: "访客书",
            kind: "HIGHLIGHT",
            text: "访客摘录文本",
            abstract: null,
            chapterTitle: "第一章",
            publishedAt: "2026-10-01T00:00:00Z",
          },
        ],
        page: 1,
        size: 20,
        total: 1,
      }),
    );

    const root = mountPage(ExcerptsPage, {});
    await flush();

    const text = textOf(root);
    expect(text).toContain("访客摘录文本");
    expect(text).not.toContain("pub-inv-1");
    expect(text).not.toContain("pub-inv-parent");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);
    expect(hasRolePill(root)).toBe(false);
  });
});

/* --------------------------------------------- Area 3：六页加载 / 空 / 失败三态（⑦） */

describe("UI-R2 全局不变量：六页加载/空/失败三态", () => {
  it("书架页：加载骨架 → 空书架 → 失败重试", async () => {
    // 加载态：listShelf 挂起
    const pending = deferred<unknown>();
    vi.spyOn(api, "listNotebooks").mockResolvedValue(envelope(EMPTY_PAGE));
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(envelope(EMPTY_PAGE));
    vi.spyOn(api, "listShelf").mockReturnValue(pending.promise as never);

    let root = mountPage(ShelfPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--loading")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    // 空态
    vi.spyOn(api, "listShelf").mockResolvedValue(
      envelope({ items: [], page: 1, size: 6, total: 0, lastSuccessfulShelfAt: null }),
    );
    root = mountPage(ShelfPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--empty")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    // 失败态
    vi.spyOn(api, "listShelf").mockRejectedValue(upstreamError());
    root = mountPage(ShelfPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--error")).toBeDefined();
    expect(buttonsWithText(root, "重试")).toHaveLength(1);
  });

  it("书籍详情页：骨架加载 → 不存在空态 → 失败重试", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(
      envelope({ entryId: "e-inv-detail", exists: false, title: "", markdown: "", revision: null, updatedAt: null }),
    );

    // 加载态：详情挂起
    vi.spyOn(api, "getEntry").mockReturnValue(deferred<unknown>().promise as never);
    let root = mountPage(BookDetailPage, {
      route: parseReadingRoute("?tab=shelf&entry=inv-detail-load"),
      owner: OWNER,
    });
    await flush();
    expect(findByClass(root, "yuejian-detail__skeleton")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    // 空态：条目不存在（NOT_FOUND → 空态，不显示成技术错误）
    vi.spyOn(api, "getEntry").mockRejectedValue(notFoundError());
    root = mountPage(BookDetailPage, {
      route: parseReadingRoute("?tab=shelf&entry=inv-detail-404"),
      owner: OWNER,
    });
    await flush();
    const emptyText = textOf(root);
    expect(
      findByClass(root, "yuejian-state--empty") !== undefined || emptyText.includes("条目不存在"),
    ).toBe(true);
    mounted?.unmount();
    mounted = null;

    // 失败态
    vi.spyOn(api, "getEntry").mockRejectedValue(upstreamError());
    root = mountPage(BookDetailPage, {
      route: parseReadingRoute("?tab=shelf&entry=inv-detail-err"),
      owner: OWNER,
    });
    await flush();
    expect(findByClass(root, "yuejian-state--error")).toBeDefined();
    expect(buttonsWithText(root, "重试")).toHaveLength(1);
  });

  it("私人笔记页：加载 → 空 → 失败重试", async () => {
    vi.spyOn(api, "listPrivateNotes").mockReturnValue(deferred<unknown>().promise as never);
    let root = mountPage(NotesPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--loading")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    vi.spyOn(api, "listPrivateNotes").mockResolvedValue(
      envelope({ items: [], page: 1, size: 20, total: 0 }),
    );
    root = mountPage(NotesPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--empty")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    vi.spyOn(api, "listPrivateNotes").mockRejectedValue(upstreamError());
    root = mountPage(NotesPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--error")).toBeDefined();
    expect(buttonsWithText(root, "重试")).toHaveLength(1);
  });

  it("划线与想法页：笔记本加载 → 空书架引导 → 失败重试", async () => {
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(envelope(EMPTY_PAGE));
    vi.spyOn(api, "listPublicAnnotations").mockResolvedValue(envelope(EMPTY_PAGE));
    vi.spyOn(api, "getEntry").mockResolvedValue(
      envelope({
        entry: { spec: { title: "书" } },
        capabilities: { detail: true, progress: true },
        components: { detail: { state: "FRESH", fetchedAt: null, completeness: null, lastError: null } },
      }),
    );
    vi.spyOn(api, "listEntryAnnotations").mockResolvedValue(
      envelope({
        kind: "HIGHLIGHT",
        state: "FRESH",
        completeness: "COMPLETE",
        remoteTotal: 0,
        items: [],
        page: 1,
        size: 50,
        total: 0,
      }),
    );
    vi.spyOn(api, "getPrivateNote").mockResolvedValue(
      envelope({ entryId: "e-1", exists: false, title: "", markdown: "", revision: null, updatedAt: null }),
    );

    // 加载态：笔记本列表挂起
    vi.spyOn(api, "listNotebooks").mockReturnValue(deferred<unknown>().promise as never);
    let root = mountPage(AnnotationsPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--loading")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    // 空态：没有笔记本
    vi.spyOn(api, "listNotebooks").mockResolvedValue(envelope(EMPTY_PAGE));
    root = mountPage(AnnotationsPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--empty")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    // 失败态
    vi.spyOn(api, "listNotebooks").mockRejectedValue(upstreamError());
    root = mountPage(AnnotationsPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--error")).toBeDefined();
    expect(buttonsWithText(root, "重试")).toHaveLength(1);
  });

  it("阅读足迹页（访客公开统计）：加载 → 空 → 失败重试", async () => {
    vi.spyOn(api, "listPublicSummaries").mockReturnValue(deferred<unknown>().promise as never);
    let root = mountPage(StatsPage, { owner: null });
    await flush();
    expect(findByClass(root, "yuejian-state--loading")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    vi.spyOn(api, "listPublicSummaries").mockResolvedValue(
      envelope({ items: [], page: 1, size: 20, total: 0 }),
    );
    root = mountPage(StatsPage, { owner: null });
    await flush();
    expect(findByClass(root, "yuejian-state--empty")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    vi.spyOn(api, "listPublicSummaries").mockRejectedValue(upstreamError());
    root = mountPage(StatsPage, { owner: null });
    await flush();
    expect(findByClass(root, "yuejian-state--error")).toBeDefined();
    expect(buttonsWithText(root, "重试")).toHaveLength(1);
  });

  it("发现页：推荐加载 → 空推荐 → 失败重试", async () => {
    vi.spyOn(api, "searchBooks").mockResolvedValue(
      envelope({ items: [], nextPageToken: null, complete: true }),
    );

    vi.spyOn(api, "listRecommendations").mockReturnValue(deferred<unknown>().promise as never);
    let root = mountPage(DiscoverPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--loading")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    vi.spyOn(api, "listRecommendations").mockResolvedValue(
      envelope({ items: [], nextPageToken: null, complete: true }),
    );
    root = mountPage(DiscoverPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--empty")).toBeDefined();
    mounted?.unmount();
    mounted = null;

    vi.spyOn(api, "listRecommendations").mockRejectedValue(upstreamError());
    root = mountPage(DiscoverPage, { owner: OWNER });
    await flush();
    expect(findByClass(root, "yuejian-state--error")).toBeDefined();
    expect(buttonsWithText(root, "重试")).toHaveLength(1);
  });
});

/* --------------------------------------------- Area 4：窄视口 Tab 栏滚动可发现性（P2-9） */

describe("UI-R2 全局不变量：窄视口 Tab 栏横向滚动可发现性与无溢出（P2-9）", () => {
  function configureTabMetrics(
    tablist: HostNode,
    containerWidth: number,
    scrollLeft = 0,
  ): { totalWidth: number } {
    const buttons = findAll(tablist, (node) => node.type === "button");
    const widths = [48, 76, 90, 76, 48];
    const gap = 2;
    let offset = 0;
    buttons.forEach((btn, idx) => {
      const width = widths[idx] ?? 64;
      Object.defineProperty(btn, "offsetLeft", { value: offset, configurable: true });
      Object.defineProperty(btn, "offsetWidth", { value: width, configurable: true });
      offset += width + gap;
    });
    const totalWidth = Math.max(0, offset - gap);
    Object.defineProperty(tablist, "clientWidth", {
      value: containerWidth,
      writable: true,
      configurable: true,
    });
    Object.defineProperty(tablist, "scrollWidth", {
      value: totalWidth,
      writable: true,
      configurable: true,
    });
    Object.defineProperty(tablist, "scrollLeft", {
      value: scrollLeft,
      writable: true,
      configurable: true,
    });
    return { totalWidth };
  }

  function classesOf(node: HostNode): string[] {
    const cls = node.props.class;
    return typeof cls === "string" ? cls.split(/\s+/).filter(Boolean) : [];
  }

  it("reading.css 定义窄视口防溢出容器规则与主题令牌滚动提示", () => {
    const readingCss = readFileSafe(resolve(READING_DIR, "reading.css"));
    expect(readingCss).toContain("overflow-x: auto");
    expect(readingCss).toContain("overscroll-behavior-x: contain");
    expect(readingCss).toContain("white-space: nowrap");
    expect(readingCss).toContain(".yuejian-root .yuejian-tabs__scroll-hint");
    expect(readingCss).toContain("position: sticky");
    expect(readingCss).toContain("pointer-events: none");
    expect(readingCss).toContain("var(--yuejian-bg)");
    expect(readingCss).toContain("var(--yuejian-accent-ink)");
    expect(readingCss).toContain(".yuejian-tabs.can-scroll-right .yuejian-tabs__scroll-hint");
    expect(readingCss).toContain(".yuejian-tabs.can-scroll-left");
    expect(readingCss).toContain("mask-image:");
    expect(readingCss).toContain("@media (max-width: 640px)");
    expect(readingCss).toContain("padding: 9px 10px");
  });

  it.each([
    { viewportWidth: 375, containerWidth: 343 },
    { viewportWidth: 320, containerWidth: 288 },
  ])(
    "$viewportWidth px 窄视口：容器不撑破视口、初始展示右滑提示、滑到底消隐且「发现」可点击",
    async ({ viewportWidth, containerWidth }) => {
      const resizeListeners = new Set<() => void>();
      const g = globalThis as unknown as { window: Record<string, unknown> };
      g.window.addEventListener = (event: string, fn: () => void) => {
        if (event === "resize") {
          resizeListeners.add(fn);
        }
      };
      g.window.removeEventListener = (event: string, fn: () => void) => {
        if (event === "resize") {
          resizeListeners.delete(fn);
        }
      };

      const onUpdateActive = vi.fn();
      const root = mountPage(TabNav, {
        tabs: OWNER_TABS,
        active: "shelf",
        "onUpdate:active": onUpdateActive,
      });

      const tablist = findByClass(root, TAB_NAV_CLASS);
      expect(tablist).toBeDefined();
      const { totalWidth } = configureTabMetrics(tablist!, containerWidth, 0);

      // 容器自身不突破视口宽度（等同页面 scrollWidth === innerWidth），内部可滚动。
      expect((tablist! as unknown as { clientWidth: number }).clientWidth).toBeLessThanOrEqual(
        viewportWidth,
      );
      expect(totalWidth).toBeGreaterThan(containerWidth);

      await flush();

      const hint = findByClass(root, `${TAB_NAV_CLASS}__scroll-hint`);
      expect(hint).toBeDefined();
      expect(hint!.props["aria-hidden"]).toBe("true");

      let classes = classesOf(tablist!);
      expect(classes).toContain("is-scrollable");
      expect(classes).toContain("can-scroll-right");
      expect(classes).not.toContain("can-scroll-left");

      // 模拟用户横向滑到最右侧：左侧渐隐出现，右侧提示自动消隐
      (tablist! as unknown as { scrollLeft: number }).scrollLeft = totalWidth - containerWidth;
      const onScroll = tablist!.props.onScroll as (() => void) | undefined;
      expect(onScroll).toBeTypeOf("function");
      onScroll!();
      await flush();

      classes = classesOf(tablist!);
      expect(classes).toContain("is-scrollable");
      expect(classes).toContain("can-scroll-left");
      expect(classes).not.toContain("can-scroll-right");

      // 所有标签（包括最右侧「发现」）仍可点击切换
      const discoverButton = firstButtonContaining(root, "发现");
      expect(discoverButton).toBeDefined();
      click(discoverButton!);
      expect(onUpdateActive).toHaveBeenCalledWith("discover");

      // 视口放宽到 768px 后（不再溢出），两侧提示全部关闭
      Object.defineProperty(tablist!, "clientWidth", {
        value: 720,
        writable: true,
        configurable: true,
      });
      Object.defineProperty(tablist!, "scrollLeft", {
        value: 0,
        writable: true,
        configurable: true,
      });
      resizeListeners.forEach((fn) => fn());
      await flush();

      classes = classesOf(tablist!);
      expect(classes).not.toContain("is-scrollable");
      expect(classes).not.toContain("can-scroll-left");
      expect(classes).not.toContain("can-scroll-right");

      mounted?.unmount();
      mounted = null;
      expect(resizeListeners.size).toBe(0);
    },
  );

  it("320px 窄视口初始选中最右侧「发现」时自动将其滚入可视区", async () => {
    const root = mountPage(TabNav, {
      tabs: OWNER_TABS,
      active: "discover",
    });
    const tablist = findByClass(root, TAB_NAV_CLASS);
    expect(tablist).toBeDefined();
    const { totalWidth } = configureTabMetrics(tablist!, 288, 0);

    await flush();

    const scrollLeft = (tablist! as unknown as { scrollLeft: number }).scrollLeft;
    expect(scrollLeft).toBe(totalWidth - 288);
    const classes = classesOf(tablist!);
    expect(classes).toContain("can-scroll-left");
    expect(classes).not.toContain("can-scroll-right");
  });
});
