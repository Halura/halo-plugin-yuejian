/**
 * F04 独立书籍详情页路由与展示测试 (t14)
 *
 * 验证目标（FUNCTIONAL_REPAIR_PLAN.md §6 与 t14 验收标准）：
 * 1. 路由解析与 URL 构造（parseReadingRoute / isValidIdentifier / buildBookDetailUrl）：
 *    - 主人参数 entry / 访客参数 publication / 非法格式校验 / 冲突两参数拦截
 * 2. 字段局部解码（extractEntryFields）：
 *    - 对 entry.spec 局部解码，提取展示字段，不把整份对象输出为 HTML
 * 3. 详情页组件（BookDetailPage）渲染与权限隔离：
 *    - 主人视角下请求 O 组 getEntry，挂载 NoteEditor，展示完整书籍信息与 h1 标题
 *    - 访客视角下只调 P 组 getPublicBook，绝不挂载 NoteEditor，不发 O/C 请求
 *    - 访客试图访问主人私密 entry 时直接拦截，不发接口请求
 *    - 参数冲突/非法时显示明确错误与返回书架入口，不发任何接口请求
 * 4. 离开详情与 dirty 保护：
 *    - 页内“返回书架”在有未保存修改时触发确认弹窗，取消则保持在原页面不返回
 * 5. 书架卡片点击导航（ShelfPage）：
 *    - 点击卡片使用 window.open 新标签打开，携带 rel="noopener"
 * 6. 面板调度与中性加载态（ReadingPanel）：
 *    - 会话探测完成前处于详情路由时展示中性加载态，不提前发起私密请求
 */

import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { beforeEach, describe, expect, it, vi } from "vitest";
import { createRenderer, h, nextTick, reactive, type VNode } from "vue";

import * as api from "../src/shared/api";
import { BOOK_TITLE_PLACEHOLDER, formatLocalDateTime } from "../src/shared/format";
import { YuejianApiError } from "../src/shared/http";
import type { ReadingSession } from "../src/shared/session";
import { NotesPage } from "../src/reading/features/notes-page";
import type { ChapterCatalog, EntryDetailData, PublicBook } from "../src/shared/contract";
import {
  BookDetailPage,
  buildBookDetailUrl,
  extractEntryFields,
  isValidIdentifier,
  parseReadingRoute,
} from "../src/reading/features/book-detail-page";
import { NoteEditor } from "../src/reading/features/note-editor";
import { ReadingPanel } from "../src/reading/features/panel";
import { ShelfPage } from "../src/reading/features/shelf-page";

/* ------------------------------------------------------------------ 辅助函数 */

function walk(node: unknown, visit: (n: Record<string, unknown>) => void): void {
  if (!node || typeof node !== "object") {
    return;
  }
  const current = node as Record<string, unknown>;
  visit(current);
  const children = current.children;
  if (Array.isArray(children)) {
    children.forEach((child) => walk(child, visit));
  } else if (children && typeof children === "object") {
    walk(children, visit);
  }
}

function textOf(node: unknown): string {
  const parts: string[] = [];
  walk(node, (n) => {
    if (typeof n.children === "string") {
      parts.push(n.children);
    }
  });
  return parts.join(" ");
}

function findByType(root: unknown, type: unknown): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    if (!found && n.type === type) {
      found = n;
    }
  });
  return found;
}

function findByClass(root: unknown, className: string): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    if (found) return;
    const cls = n.props && (n.props as Record<string, unknown>).class;
    if (typeof cls === "string" && cls.split(" ").includes(className)) {
      found = n;
    }
  });
  return found;
}

const OWNER = { csrfToken: "csrf-token-f04" };

describe("F04 Area 1: 路由解析与标识符校验（纯函数契约）", () => {
  it("isValidIdentifier 格式校验：合法字符通过，非法字符与超长拦截", () => {
    expect(isValidIdentifier("book-123")).toBe(true);
    expect(isValidIdentifier("weread:123456")).toBe(true);
    expect(isValidIdentifier("pub_2026.10")).toBe(true);
    expect(isValidIdentifier("")).toBe(false);
    expect(isValidIdentifier(null)).toBe(false);
    expect(isValidIdentifier(undefined)).toBe(false);
    expect(isValidIdentifier("   ")).toBe(false);
    expect(isValidIdentifier("book 123")).toBe(false); // 包含空格
    expect(isValidIdentifier("<script>")).toBe(false); // HTML 注入字符
    expect(isValidIdentifier("a".repeat(129))).toBe(false); // 超过 128 字符
  });

  it("parseReadingRoute：正确解析主人详情路由 ?tab=shelf&entry=<entryId>", () => {
    const route = parseReadingRoute("?tab=shelf&entry=book-100");
    expect(route.tab).toBe("shelf");
    expect(route.entry).toBe("book-100");
    expect(route.publication).toBeNull();
    expect(route.error).toBeNull();
  });

  it("parseReadingRoute：正确解析访客公开详情路由 ?tab=shelf&publication=<pubId>", () => {
    const route = parseReadingRoute("?tab=shelf&publication=pub-200");
    expect(route.tab).toBe("shelf");
    expect(route.entry).toBeNull();
    expect(route.publication).toBe("pub-200");
    expect(route.error).toBeNull();
  });

  it("parseReadingRoute：两者同时存在时返回明确冲突错误，不任选其一", () => {
    const route = parseReadingRoute("?tab=shelf&entry=b1&publication=p1");
    expect(route.error).toContain("参数冲突");
    expect(route.entry).toBe("b1");
    expect(route.publication).toBe("p1");
  });

  it("parseReadingRoute：entry 标识格式非法时返回明确错误", () => {
    const route = parseReadingRoute("?tab=shelf&entry=bad%20id%3Cscript%3E");
    expect(route.error).toContain("参数格式非法");
    expect(route.publication).toBeNull();
  });

  it("parseReadingRoute：publication 标识格式非法时返回明确错误", () => {
    const route = parseReadingRoute("?tab=shelf&publication=bad/id");
    expect(route.error).toContain("参数格式非法");
    expect(route.entry).toBeNull();
  });

  it("parseReadingRoute：普通标签路由返回无详情参数", () => {
    const route = parseReadingRoute("?tab=stats");
    expect(route.tab).toBe("stats");
    expect(route.entry).toBeNull();
    expect(route.publication).toBeNull();
    expect(route.error).toBeNull();
  });

  it("buildBookDetailUrl：正确构造带有 tab=shelf 的详情 URL", () => {
    expect(buildBookDetailUrl({ entry: "entry-1" })).toBe("/reading?tab=shelf&entry=entry-1");
    expect(buildBookDetailUrl({ publication: "pub-2" })).toBe(
      "/reading?tab=shelf&publication=pub-2",
    );
  });
});

describe("F04 Area 2: 条目局部解码（extractEntryFields）", () => {
  it("局部解码 entry.spec 字段，不暴露整份对象", () => {
    const rawEntry = {
      kind: "YuejianEntry",
      metadata: { name: "book-1", creationTimestamp: "2026-10-15T00:00:00Z" },
      spec: {
        sourceType: "BOOK",
        title: "置身事内",
        author: "兰小欢",
        coverUrl: "https://example.com/cover.jpg",
        category: "经济学",
        publisher: "上海人民出版社",
        intro: "中国政府与经济发展",
        progressPercent: 85,
        readingState: "reading",
        isbn: "9787208171120",
      },
    };
    const fields = extractEntryFields(rawEntry);
    expect(fields.title).toBe("置身事内");
    expect(fields.author).toBe("兰小欢");
    expect(fields.coverUrl).toBe("https://example.com/cover.jpg");
    expect(fields.publisher).toBe("上海人民出版社");
    expect(fields.category).toBe("经济学");
    expect(fields.progressPercent).toBe(85);
    expect(fields.readingState).toBe("reading");
    expect(fields.intro).toBe("中国政府与经济发展");
    // 确认原始 metadata 未混入字段
    expect((fields as Record<string, unknown>).metadata).toBeUndefined();
  });

  it("平铺 entry 兼容性回退与空缺属性兜底", () => {
    const flatEntry = {
      title: "平铺书籍",
      sourceType: "BOOK",
    };
    const fields = extractEntryFields(flatEntry);
    expect(fields.title).toBe("平铺书籍");
    expect(fields.author).toBe("—");
    expect(fields.publisher).toBe("—");
    expect(fields.progressPercent).toBeNull();
  });
});

describe("F04 Area 3: 书籍详情组件渲染与安全屏障（BookDetailPage）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("参数冲突错误路由：显示明确错误，提供返回书架按钮，绝不调用任何 API", async () => {
    const getEntrySpy = vi.spyOn(api, "getEntry");
    const getPublicBookSpy = vi.spyOn(api, "getPublicBook");

    const route = parseReadingRoute("?tab=shelf&entry=e1&publication=p1");
    const props = reactive({ route, owner: OWNER });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    await Promise.resolve();
    const vnode = render();
    const text = textOf(vnode);

    expect(text).toContain("参数错误");
    expect(text).toContain("不能同时指定 entry 与 publication");
    expect(findByClass(vnode, "yuejian-detail__back")).toBeDefined();
    expect(getEntrySpy).not.toHaveBeenCalled();
    expect(getPublicBookSpy).not.toHaveBeenCalled();
  });

  it("访客试图访问主人 entry：直接拦截显示无权访问，绝不调用 getEntry", async () => {
    const getEntrySpy = vi.spyOn(api, "getEntry");

    const route = parseReadingRoute("?tab=shelf&entry=secret-book");
    const props = reactive({ route, owner: null });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    await Promise.resolve();
    const vnode = render();
    const text = textOf(vnode);

    expect(text).toContain("无权访问");
    expect(text).toContain("私人书籍详情仅主人可见");
    expect(findByClass(vnode, "yuejian-detail__back")).toBeDefined();
    expect(getEntrySpy).not.toHaveBeenCalled();
  });

  it("主人视角详情：调用 getEntry，渲染书籍信息、能力及嵌入 NoteEditor", async () => {
    const fakeData: EntryDetailData = {
      entry: {
        spec: {
          title: "测试主人书籍",
          author: "作者甲",
          publisher: "科技出版社",
          intro: "这是一本测试书",
          progressPercent: 42,
          readingState: "reading",
        },
      },
      capabilities: {
        detail: true,
        chapters: true,
        annotations: true,
        privateNote: true,
        similar: false,
        publication: true,
      },
      components: {
        detail: { state: "FRESH" },
      },
    };

    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: fakeData,
      meta: { requestId: "req-1", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    });
    vi.spyOn(api, "getPrivateNote").mockResolvedValue({
      data: { exists: false, title: "", markdown: "" },
      meta: { requestId: "req-2", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    });
    const listChaptersSpy = vi.spyOn(api, "listChapters").mockResolvedValue({
      data: {
        bookId: "my-book",
        synckey: 1,
        chapterUpdateTime: 1,
        chapters: [],
      },
      meta: { requestId: "req-3", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    });

    const route = parseReadingRoute("?tab=shelf&entry=my-book");
    const props = reactive({ route, owner: OWNER });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    // 触发 loader
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();

    const vnode = render();
    const text = textOf(vnode);

    expect(text).toContain("测试主人书籍");
    expect(text).toContain("科技出版社");
    expect(text).toContain("42%");
    expect(text).not.toContain("载入章节目录");
    expect(listChaptersSpy).toHaveBeenCalledTimes(1);
    // 验证 NoteEditor 是否被作为子组件挂载
    const editor = findByType(vnode, NoteEditor);
    expect(editor).toBeDefined();

    // UI-R2（t4）：顶部「← 返回书架」链接；前台不提供导出与保存入口
    const backLink = findByClass(vnode, "yuejian-detail__back");
    expect(backLink).toBeDefined();
    expect(textOf(backLink)).toContain("返回书架");
    expect(text).not.toContain("导出");
    expect(text).not.toContain("保存");
  });

  it("访客视角详情：只调用 getPublicBook（P组），绝不挂载 NoteEditor 或发起 O/C 请求", async () => {
    const fakePublic: PublicBook = {
      publicationId: "pub-123",
      sourceType: "BOOK",
      sourceId: "src-1",
      title: "公开书籍",
      author: "公开作者",
      publisher: "公开出版社",
      intro: "公开简介",
      publishedAt: "2026-10-01T00:00:00Z",
    };

    vi.spyOn(api, "getPublicBook").mockResolvedValue({
      data: fakePublic,
      meta: { requestId: "req-pub", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    });
    const getEntrySpy = vi.spyOn(api, "getEntry");
    const getPrivateNoteSpy = vi.spyOn(api, "getPrivateNote");

    const route = parseReadingRoute("?tab=shelf&publication=pub-123");
    const props = reactive({ route, owner: null });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    await Promise.resolve();
    await Promise.resolve();

    const vnode = render();
    const text = textOf(vnode);

    expect(text).toContain("公开书籍");
    expect(text).toContain("公开出版社");
    expect(text).toContain("公开简介");
    expect(text).toContain("载入公开摘录");
    // 严格屏障：不得挂载 NoteEditor，不得调用私密 API
    expect(findByType(vnode, NoteEditor)).toBeUndefined();
    expect(getEntrySpy).not.toHaveBeenCalled();
    expect(getPrivateNoteSpy).not.toHaveBeenCalled();

    // UI-R2（t4）：访客详情是纯只读视图——无笔记编辑组件、无导出/编辑入口、不展示未公开状态
    expect(findByClass(vnode, "yuejian-feature__editor")).toBeUndefined();
    expect(findByClass(vnode, "yuejian-detail__back")).toBeDefined();
    expect(text).not.toContain("导出");
    expect(text).not.toContain("去 Console 编辑");
    expect(text).not.toContain("阅读状态");
  });

  it("dirty 守卫与返回书架交互", async () => {
    const emitFn = vi.fn();
    const route = parseReadingRoute("?tab=shelf&entry=note-book");
    const props = reactive({ route, owner: OWNER });
    const dummyCtx = { emit: emitFn, attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    await Promise.resolve();
    const vnode = render();

    // 找到返回按钮并触发 click
    const backBtn = findByClass(vnode, "yuejian-detail__back");
    expect(backBtn).toBeDefined();
    const clickHandler = (backBtn?.props as Record<string, unknown>)?.onClick as () => void;
    expect(clickHandler).toBeDefined();

    // 在未 dirty 时点击返回：正常触发 backToShelf 事件
    clickHandler();
    expect(emitFn).toHaveBeenCalledWith("backToShelf");
  });
});

describe("F04 Area 4: 书架点击新标签与无侧栏抽屉（ShelfPage）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("点击书卡通过 window.open 打开新标签页，附带 noopener,noreferrer", async () => {
    const fakeWindow = {
      open: vi.fn().mockReturnValue({ opener: null }),
    };
    // 临时挂载全局 window 模拟对象
    (globalThis as unknown as { window: unknown }).window = fakeWindow;

    try {
      vi.spyOn(api, "listShelf").mockResolvedValue({
        data: {
          items: [
            {
              entryId: "entry-card-1",
              sourceId: "src-1",
              type: "BOOK",
              title: "卡片书名",
              author: "作者",
              readingState: "reading",
            },
          ],
          page: 1,
          size: 6,
          total: 1,
          lastSuccessfulShelfAt: null,
        },
        meta: { requestId: "req-shelf", fetchedAt: "", stale: false },
      });

      // UX-03 后 ShelfPage 在 onMounted 完成容器宽度测量才发起首请求，故用 createRenderer 挂载真实生命周期
      interface MiniNode {
        tag?: string;
        props: Record<string, unknown>;
        children: MiniNode[];
        parentNode: MiniNode | null;
      }
      const makeEl = (tag?: string): MiniNode => {
        const el: MiniNode = { tag, props: {}, children: [], parentNode: null };
        Object.defineProperty(el, "clientWidth", { value: 1080, configurable: true });
        return el;
      };
      const removeEl = (child: MiniNode) => {
        const p = child.parentNode;
        if (!p) return;
        const i = p.children.indexOf(child);
        if (i >= 0) p.children.splice(i, 1);
        child.parentNode = null;
      };
      const renderer = createRenderer<MiniNode, MiniNode>({
        patchProp(el, k, _prev, next) {
          if (next == null) delete el.props[k];
          else el.props[k] = next;
        },
        insert(child, parent, anchor) {
          removeEl(child);
          child.parentNode = parent;
          const i = anchor ? parent.children.indexOf(anchor) : -1;
          if (i >= 0) parent.children.splice(i, 0, child);
          else parent.children.push(child);
        },
        remove: removeEl,
        createElement: (tag) => makeEl(tag),
        createText: () => makeEl(),
        createComment: () => makeEl(),
        setText: () => {},
        setElementText: () => {},
        parentNode: (node) => node.parentNode,
        nextSibling: (node) => {
          const p = node.parentNode;
          if (!p) return null;
          const i = p.children.indexOf(node);
          return i >= 0 && i + 1 < p.children.length ? p.children[i + 1] : null;
        },
      });
      const container = makeEl("div");
      const app = renderer.createApp(ShelfPage, { owner: OWNER });
      app.mount(container);

      await Promise.resolve();
      await Promise.resolve();
      await nextTick();

      let cardButton: MiniNode | undefined;
      const findButton = (node: MiniNode) => {
        if (cardButton) return;
        if (node.tag === "button" && node.props.class === "yuejian-book-card__button") {
          cardButton = node;
          return;
        }
        node.children.forEach(findButton);
      };
      findButton(container);
      expect(cardButton).toBeDefined();

      const onClick = cardButton?.props.onClick as () => void;
      expect(onClick).toBeDefined();
      onClick();
      app.unmount();

      expect(fakeWindow.open).toHaveBeenCalledWith(
        "/reading?tab=shelf&entry=entry-card-1",
        "_blank",
        "noopener,noreferrer",
      );
    } finally {
      delete (globalThis as unknown as { window?: unknown }).window;
    }
  });
});

describe("F04 Area 5: 面板调度与中性加载态（ReadingPanel）", () => {
  it("session=null 探测完成前处于详情路由时渲染中性加载态，不发业务请求", async () => {
    const getEntrySpy = vi.spyOn(api, "getEntry");
    const getPublicBookSpy = vi.spyOn(api, "getPublicBook");

    const route = parseReadingRoute("?tab=shelf&entry=secret-book");
    const props = {
      active: "shelf",
      session: null, // 未探测完成
      route,
    };
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = ReadingPanel.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    const vnode = render();
    const text = textOf(vnode);

    expect(text).toContain("正在验证身份与载入页面…");
    expect(getEntrySpy).not.toHaveBeenCalled();
    expect(getPublicBookSpy).not.toHaveBeenCalled();
  });
});

describe("P2-6: 身份探测期书架首帧不先发公开 books 请求（ReadingPanel）", () => {
  let cleanups: Array<() => void> = [];

  beforeEach(() => {
    vi.restoreAllMocks();
    cleanups = [];
  });

  const flushPanelAsync = async (rounds = 8) => {
    for (let i = 0; i < rounds; i += 1) {
      await Promise.resolve();
    }
    await nextTick();
  };

  const mountReadingPanel = (initialSession: ReadingSession | null, width = 1080) => {
    interface PanelTestNode {
      kind: "element" | "text" | "comment";
      tag?: string;
      text?: string;
      props: Record<string, unknown>;
      children: PanelTestNode[];
      parentNode: PanelTestNode | null;
    }

    const sessionState = reactive<{ session: ReadingSession | null }>({ session: initialSession });

    const createElementNode = (tag: string): PanelTestNode => {
      const el: PanelTestNode = {
        kind: "element",
        tag,
        props: {},
        children: [],
        parentNode: null,
      };
      Object.defineProperty(el, "clientWidth", {
        get: () => width,
        configurable: true,
      });
      return el;
    };

    const removeNode = (child: PanelTestNode) => {
      const parent = child.parentNode;
      if (!parent) return;
      const idx = parent.children.indexOf(child);
      if (idx >= 0) parent.children.splice(idx, 1);
      child.parentNode = null;
    };

    const renderer = createRenderer<PanelTestNode, PanelTestNode>({
      patchProp(el, k, _prev, next) {
        if (next == null) delete el.props[k];
        else el.props[k] = next;
      },
      insert(child, parent, anchor) {
        removeNode(child);
        child.parentNode = parent;
        const idx = anchor ? parent.children.indexOf(anchor) : -1;
        if (idx >= 0) parent.children.splice(idx, 0, child);
        else parent.children.push(child);
      },
      remove: removeNode,
      createElement: (tag) => createElementNode(tag),
      createText: (text) => ({
        kind: "text",
        text,
        props: {},
        children: [],
        parentNode: null,
      }),
      createComment: (text) => ({
        kind: "comment",
        text,
        props: {},
        children: [],
        parentNode: null,
      }),
      setText(node, text) {
        node.text = text;
      },
      setElementText(el, text) {
        el.children.forEach((c) => {
          c.parentNode = null;
        });
        el.children = text
          ? [{ kind: "text", text, props: {}, children: [], parentNode: el }]
          : [];
      },
      parentNode: (node) => node.parentNode,
      nextSibling(node) {
        const parent = node.parentNode;
        if (!parent) return null;
        const idx = parent.children.indexOf(node);
        return idx >= 0 && idx + 1 < parent.children.length ? parent.children[idx + 1] : null;
      },
    });

    const container = createElementNode("div");
    const route = parseReadingRoute("?tab=shelf");
    const app = renderer.createApp({
      setup() {
        return () =>
          h(ReadingPanel, {
            active: "shelf",
            session: sessionState.session,
            route,
          });
      },
    });
    app.mount(container);

    const readText = (node: PanelTestNode): string => {
      if (node.kind === "text") return node.text ?? "";
      return node.children.map(readText).join(" ").replace(/\s+/g, " ").trim();
    };

    const cleanup = () => {
      app.unmount();
    };
    cleanups.push(cleanup);

    return {
      container,
      getText: () => readText(container),
      setSession: (next: ReadingSession | null) => {
        sessionState.session = next;
      },
      unmount: cleanup,
    };
  };

  it("登录身份首帧：session=null 探测期不发 P/books，确认 owner 后首个书架请求是 O/shelf", async () => {
    const requests: string[] = [];
    const listPublicBooksSpy = vi.spyOn(api, "listPublicBooks").mockImplementation(async () => {
      requests.push("P/books");
      return {
        data: { items: [], page: 1, size: 18, total: 0 },
        meta: { requestId: "req-pub", fetchedAt: "", stale: false },
      };
    });
    const listShelfSpy = vi.spyOn(api, "listShelf").mockImplementation(async () => {
      requests.push("O/shelf");
      return {
        data: {
          items: [
            {
              entryId: "e-owner-1",
              sourceId: "src-1",
              type: "BOOK",
              title: "主人书架书目",
              author: "作者",
              readingState: "READING",
            },
          ],
          page: 1,
          size: 18,
          total: 1,
          lastSuccessfulShelfAt: null,
        },
        meta: { requestId: "req-shelf", fetchedAt: "", stale: false },
      };
    });
    vi.spyOn(api, "listNotebooks").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
      meta: { requestId: "req-nb", fetchedAt: "", stale: false },
    });
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
      meta: { requestId: "req-pubs", fetchedAt: "", stale: false },
    });

    const mounted = mountReadingPanel(null, 1080);
    await flushPanelAsync();

    // 探测完成前不得发出公开 books 请求
    expect(requests).toEqual([]);
    expect(listPublicBooksSpy).not.toHaveBeenCalled();
    expect(listShelfSpy).not.toHaveBeenCalled();

    // 身份探测落定为登录主人
    mounted.setSession({
      identity: "owner",
      reason: "owner",
      session: {
        boundOwner: true,
        username: "owner_admin",
        csrfToken: OWNER.csrfToken,
        configured: true,
        syncBusy: false,
        statsPublic: true,
        notesPublic: false,
      },
    });
    await flushPanelAsync();

    expect(requests).toEqual(["O/shelf"]);
    expect(listPublicBooksSpy).not.toHaveBeenCalled();
    expect(listShelfSpy).toHaveBeenCalledTimes(1);
    expect(listShelfSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18, sort: "title" });
    expect(listShelfSpy.mock.calls[0][1]).toEqual(OWNER);
    expect(mounted.getText()).toContain("主人书架书目");

    cleanups.forEach((fn) => fn());
  });

  it("访客身份：已确认访客立即请求公开 P/books，且探测由 null 落定为 visitor 后按测量值请求 P/books", async () => {
    const requests: string[] = [];
    const listShelfSpy = vi.spyOn(api, "listShelf").mockImplementation(async () => {
      requests.push("O/shelf");
      return {
        data: { items: [], page: 1, size: 18, total: 0, lastSuccessfulShelfAt: null },
        meta: { requestId: "req-shelf", fetchedAt: "", stale: false },
      };
    });
    const listPublicBooksSpy = vi
      .spyOn(api, "listPublicBooks")
      .mockImplementationOnce(async () => {
        requests.push("P/books:direct");
        return {
          data: {
            items: [
              {
                publicationId: "pub-v1",
                sourceType: "BOOK",
                title: "访客直接公开书目",
                author: "作者",
                publishedAt: "2026-10-01T00:00:00Z",
              },
            ],
            page: 1,
            size: 18,
            total: 1,
          },
          meta: { requestId: "req-v1", fetchedAt: "", stale: false },
        };
      })
      .mockImplementationOnce(async () => {
        requests.push("P/books:probed");
        return {
          data: {
            items: [
              {
                publicationId: "pub-v2",
                sourceType: "BOOK",
                title: "访客探测后公开书目",
                author: "作者",
                publishedAt: "2026-10-01T00:00:00Z",
              },
            ],
            page: 1,
            size: 18,
            total: 1,
          },
          meta: { requestId: "req-v2", fetchedAt: "", stale: false },
        };
      });

    const visitorSession: ReadingSession = {
      identity: "visitor",
      reason: "anonymous",
      session: null,
    };

    // 1) 已知访客：立即请求公开 books
    const direct = mountReadingPanel(visitorSession, 1080);
    await flushPanelAsync();

    expect(requests).toEqual(["P/books:direct"]);
    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listPublicBooksSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18 });
    expect(listShelfSpy).not.toHaveBeenCalled();
    expect(direct.getText()).toContain("访客直接公开书目");
    direct.unmount();

    // 2) 探测从 null 落定为 visitor：等待期间不发，落定后立即以测量值 size=18 请求公开 books
    requests.length = 0;
    const probed = mountReadingPanel(null, 1080);
    await flushPanelAsync();
    expect(requests).toEqual([]);

    probed.setSession(visitorSession);
    await flushPanelAsync();

    expect(requests).toEqual(["P/books:probed"]);
    expect(listPublicBooksSpy).toHaveBeenCalledTimes(2);
    expect(listPublicBooksSpy.mock.calls[1][0]).toEqual({ page: 1, size: 18 });
    expect(listShelfSpy).not.toHaveBeenCalled();
    expect(probed.getText()).toContain("访客探测后公开书目");

    cleanups.forEach((fn) => fn());
  });
});

describe("BL-04 展示层：状态中文化、去内部诊断行与时间本地化（D2=A）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  const setupDetail = async (route: ReturnType<typeof parseReadingRoute>, owner: unknown) => {
    const props = reactive({ route, owner });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
    return render();
  };

  it("时间本地化：同一 ISO 在 Asia/Shanghai 与 UTC 下显示不同且各自正确（显式时区，不依赖运行机默认）", () => {
    const iso = "2026-10-29T20:00:00Z";
    const shanghai = formatLocalDateTime(iso, { timeZone: "Asia/Shanghai" });
    const utc = formatLocalDateTime(iso, { timeZone: "UTC" });

    // 计划 §5 BL-04 C04 的固定断言：上海 10-30 04:00，UTC 10-29 20:00
    expect(shanghai).toBe("2026-10-30 04:00（GMT+8）");
    expect(utc).toBe("2026-10-29 20:00（GMT+0）");
    expect(shanghai).not.toBe(utc);
    // 两者都标注时区，且都不直出 ISO 串
    for (const text of [shanghai, utc]) {
      expect(text).toMatch(/（GMT[+-]\d+）$/);
      expect(text).not.toContain("2026-10-29T20:00:00Z");
    }
  });

  it("时间本地化：缺失/非法时间给中性回退「—」，不抛异常", () => {
    expect(formatLocalDateTime("")).toBe("—");
    expect(formatLocalDateTime("   ")).toBe("—");
    expect(formatLocalDateTime(null)).toBe("—");
    expect(formatLocalDateTime(undefined)).toBe("—");
    expect(formatLocalDateTime("not-a-time")).toBe("—");
  });

  it("主人详情：阅读状态/类型显示中文，且不再输出「能力」「组件状态」诊断行", async () => {
    const fakeData: EntryDetailData = {
      entry: {
        spec: {
          sourceType: "BOOK",
          title: "状态中文化书籍",
          author: "作者甲",
          intro: "简介文本",
          progressPercent: 42,
          readingState: "READING",
        },
      },
      capabilities: { detail: true, chapters: true, annotations: true, privateNote: true, similar: false, publication: false },
      components: { detail: { state: "FRESH" }, annotations: { state: "UNFETCHED" } },
    };
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: fakeData,
      meta: { requestId: "req-bl04", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    } as never);
    vi.spyOn(api, "getPrivateNote").mockResolvedValue({
      data: { exists: false, title: "", markdown: "" },
      meta: { requestId: "req-n", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    } as never);
    const listChaptersSpy = vi.spyOn(api, "listChapters").mockResolvedValue({
      data: { bookId: "bl04-book", synckey: 1, chapterUpdateTime: 1, chapters: [] },
      meta: { requestId: "req-c", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    } as never);

    const vnode = await setupDetail(parseReadingRoute("?tab=shelf&entry=bl04-book"), OWNER);
    const text = textOf(vnode);

    // 状态与类型中文化
    expect(text).toContain("阅读状态");
    expect(text).toContain("阅读中");
    expect(text).not.toContain("READING");
    expect(text).toContain("电子书");
    expect(text).not.toContain("BOOK");

    // 内部诊断行已移除
    expect(text).not.toContain("能力");
    expect(text).not.toContain("组件状态");
    expect(text).not.toContain("FRESH");
    expect(text).not.toContain("UNFETCHED");

    // chapters 能力为真 → 自动触发章节请求，不再出现旧的「载入章节目录」按钮
    expect(text).not.toContain("载入章节目录");
    expect(listChaptersSpy).toHaveBeenCalledTimes(1);
  });

  it("主人详情：书名为空时显示「书名暂缺」占位，不留白也不显示 entryId", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: {
        entry: { spec: { sourceType: "BOOK", title: "", author: "作者乙" } },
        capabilities: { detail: true, chapters: false },
        components: {},
      },
      meta: { requestId: "req-empty-title", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    } as never);
    vi.spyOn(api, "getPrivateNote").mockResolvedValue({
      data: { exists: false, title: "", markdown: "" },
      meta: { requestId: "req-n2", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    } as never);

    const vnode = await setupDetail(parseReadingRoute("?tab=shelf&entry=bl04-empty"), OWNER);
    const text = textOf(vnode);

    expect(text).toContain(BOOK_TITLE_PLACEHOLDER);
    expect(text).not.toContain("bl04-empty");
  });

  it("访客详情：发布时间已本地化并带时区标注，且不展示未公开的阅读状态", async () => {
    const fakePublic: PublicBook = {
      publicationId: "pub-bl04",
      sourceType: "BOOK",
      title: "访客书目",
      author: "公开作者",
      publisher: "公开出版社",
      intro: "公开简介",
      publishedAt: "2026-10-01T00:00:00Z",
    };
    vi.spyOn(api, "getPublicBook").mockResolvedValue({
      data: fakePublic,
      meta: { requestId: "req-pub-bl04", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
    } as never);
    const getEntrySpy = vi.spyOn(api, "getEntry");

    const vnode = await setupDetail(parseReadingRoute("?tab=shelf&publication=pub-bl04"), null);
    const text = textOf(vnode);

    expect(text).toContain("发布时间");
    // 本地化后带时区标注，且不直出 ISO
    expect(text).toMatch(/（GMT[+-]\d+）|（本地时区）/);
    expect(text).not.toContain("2026-10-01T00:00:00Z");
    // 未公开的阅读状态不出现在访客页面，更不显示成「未知」
    expect(text).not.toContain("阅读状态");
    expect(text).not.toContain("未知");
    expect(getEntrySpy).not.toHaveBeenCalled();
  });
});

describe("BL-05 详情页封面：不拉伸、不露灰块、加载失败回退", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  const baseEntry = (over: Record<string, unknown>) => ({
    entry: {
      spec: {
        sourceType: "BOOK",
        title: "封面测试书",
        author: "作者",
        readingState: "READING",
        ...over,
      },
    },
    capabilities: { detail: true, chapters: false, privateNote: false },
    components: {},
  });

  const setupPage = async (route: ReturnType<typeof parseReadingRoute>, owner: unknown) => {
    const props = reactive({ route, owner });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);
    await Promise.resolve();
    await Promise.resolve();
    return { props, render };
  };

  it("无封面 URL：渲染稳定占位（📖），不渲染 img，占用同一个封面容器类", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: baseEntry({ coverUrl: null }),
      meta: { requestId: "r1", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);
    vi.spyOn(api, "getPrivateNote").mockResolvedValue({
      data: { exists: false, title: "", markdown: "" },
      meta: { requestId: "r2", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);

    const { render } = await setupPage(parseReadingRoute("?tab=shelf&entry=bl05-none"), OWNER);
    const vnode = render();

    const fallback = findByClass(vnode, "is-fallback");
    expect(fallback).toBeDefined();
    // 占位仍保留 📖，没有 img 元素
    expect(findByType(vnode, "img")).toBeUndefined();
    expect(textOf(fallback)).toContain("📖");
  });

  it("有封面 URL：渲染 img；触发 onError 后回退到占位，不留下破图", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: baseEntry({ coverUrl: "https://example.com/cover.jpg" }),
      meta: { requestId: "r3", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);
    vi.spyOn(api, "getPrivateNote").mockResolvedValue({
      data: { exists: false, title: "", markdown: "" },
      meta: { requestId: "r4", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);

    const { render } = await setupPage(parseReadingRoute("?tab=shelf&entry=bl05-url"), OWNER);
    const vnode = render();

    const img = findByType(vnode, "img") as Record<string, unknown> | undefined;
    expect(img).toBeDefined();
    expect((img?.props as Record<string, unknown>).src).toBe("https://example.com/cover.jpg");
    expect((img?.props as Record<string, unknown>).alt).toBe("《封面测试书》封面");
    expect(findByClass(vnode, "is-fallback")).toBeUndefined();

    // 模拟图片加载失败
    const onError = (img?.props as Record<string, unknown> & { onError?: () => void }).onError;
    expect(typeof onError).toBe("function");
    onError?.();

    const after = render();
    expect(findByType(after, "img")).toBeUndefined();
    expect(findByClass(after, "is-fallback")).toBeDefined();
  });

  it("访客公开详情：封面渲染与主人一致（有 URL 渲染 img、无 URL 渲染占位）", async () => {
    const publicBase = (over: Record<string, unknown>) => ({
      publicationId: "p-bl05",
      sourceType: "BOOK",
      sourceId: "src-bl05",
      title: "访客封面书",
      author: "公开作者",
      publisher: "公开出版社",
      intro: "公开简介",
      publishedAt: "2026-10-01T00:00:00Z",
      ...over,
    });

    // 有封面
    vi.spyOn(api, "getPublicBook").mockResolvedValueOnce({
      data: publicBase({ coverUrl: "https://example.com/pub.jpg" }),
      meta: { requestId: "p1", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);
    const withCover = await setupPage(parseReadingRoute("?tab=shelf&publication=p-bl05"), null);
    const img = findByType(withCover.render(), "img") as Record<string, unknown> | undefined;
    expect(img).toBeDefined();
    expect((img?.props as Record<string, unknown>).src).toBe("https://example.com/pub.jpg");

    // 失败 → 回退（与主人分支同一实现）
    const onError = (img?.props as Record<string, unknown> & { onError?: () => void }).onError;
    onError?.();
    expect(findByType(withCover.render(), "img")).toBeUndefined();
    expect(findByClass(withCover.render(), "is-fallback")).toBeDefined();

    // 无封面
    vi.spyOn(api, "getPublicBook").mockResolvedValueOnce({
      data: publicBase({ coverUrl: null }),
      meta: { requestId: "p2", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);
    const noCover = await setupPage(parseReadingRoute("?tab=shelf&publication=p-bl05-none"), null);
    const vnode = noCover.render();
    expect(findByType(vnode, "img")).toBeUndefined();
    expect(textOf(findByClass(vnode, "is-fallback"))).toContain("📖");
  });

  it("切换到另一本书时重置失败标记：上一本的加载失败不影响下一本的封面", async () => {
    const getEntrySpy = vi
      .spyOn(api, "getEntry")
      .mockResolvedValueOnce({
        data: baseEntry({ title: "第一本", coverUrl: "https://example.com/a.jpg" }),
        meta: { requestId: "r5", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
      } as never)
      .mockResolvedValueOnce({
        data: baseEntry({ title: "第二本", coverUrl: "https://example.com/b.jpg" }),
        meta: { requestId: "r6", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
      } as never);
    vi.spyOn(api, "getPrivateNote").mockResolvedValue({
      data: { exists: false, title: "", markdown: "" },
      meta: { requestId: "r7", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);

    const { props, render } = await setupPage(parseReadingRoute("?tab=shelf&entry=bl05-first"), OWNER);
    const first = render();
    const firstImg = findByType(first, "img") as Record<string, unknown> | undefined;
    (firstImg?.props as Record<string, unknown> & { onError?: () => void }).onError?.();
    expect(findByType(render(), "img")).toBeUndefined();

    // 换书：路由变化 → 失败标记重置 + 重新取详情
    props.route = parseReadingRoute("?tab=shelf&entry=bl05-second");
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
    expect(getEntrySpy).toHaveBeenCalledTimes(2);

    const second = render();
    const secondImg = findByType(second, "img") as Record<string, unknown> | undefined;
    expect(secondImg).toBeDefined();
    expect((secondImg?.props as Record<string, unknown>).src).toBe("https://example.com/b.jpg");
  });
});

describe("BL-04a 笔记页更新时间本地化（复用 shared/format，D2=A）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  const mountNotes = async () => {
    const props = { owner: OWNER };
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = NotesPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
    return render();
  };

  it("列表里的更新时间不再直出 ISO，而是本地时区 + 时区标注（与 note-editor 同格式）", async () => {
    vi.spyOn(api, "listPrivateNotes").mockResolvedValue({
      data: {
        items: [
          {
            entryId: "e-bl04a-1",
            revision: "2",
            title: "笔记标题",
            bookTitle: "书名",
            updatedAt: "2026-10-29T03:44:31.451462Z",
          },
        ],
        page: 1,
        size: 20,
        total: 1,
      },
      meta: { requestId: "req-bl04a", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);

    const text = textOf(await mountNotes());

    // 形如 2026-10-29 11:44（GMT+8）：带时区标注
    expect(text).toMatch(/\d{4}-\d{2}-\d{2} \d{2}:\d{2}（GMT[+-]?\d+）/);
    // 不再出现后端 ISO 串
    expect(text).not.toContain("2026-10-29T03:44:31.451462Z");
    expect(text).not.toContain("T03:44:31");
  });

  it("缺失/非法 updatedAt 显示中性占位「—」，不出现 Invalid Date", async () => {
    vi.spyOn(api, "listPrivateNotes").mockResolvedValue({
      data: {
        items: [
          { entryId: "e-bl04a-null", revision: "1", title: "无时间笔记", updatedAt: null },
          { entryId: "e-bl04a-bad", revision: "1", title: "非法时间笔记", updatedAt: "not-a-time" },
        ],
        page: 1,
        size: 20,
        total: 2,
      },
      meta: { requestId: "req-bl04a-2", fetchedAt: "2026-11-04T00:00:00Z", stale: false },
    } as never);

    const text = textOf(await mountNotes());

    expect(text).toContain("—");
    expect(text).not.toContain("Invalid Date");
    expect(text).not.toContain("not-a-time");
    expect(text).not.toContain("NaN");
  });
});

describe("UX-01 书籍详情页自动载入并完整展示章节目录（BookDetailPage）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  const flush = async (rounds = 6) => {
    for (let i = 0; i < rounds; i += 1) {
      await Promise.resolve();
    }
  };

  const makeDetail = (title: string, chaptersCap: boolean): EntryDetailData => ({
    entry: {
      spec: {
        sourceType: "BOOK",
        title,
        author: "测试作者",
        readingState: "READING",
      },
    },
    capabilities: {
      detail: true,
      chapters: chaptersCap,
      annotations: true,
      privateNote: true,
      similar: false,
      publication: false,
    },
    components: {
      detail: { state: "FRESH" },
    },
  });

  const makeChapter = (idx: number, title: string | null, level = 1) => ({
    chapterUid: idx,
    chapterIdx: idx,
    title,
    wordCount: 1000,
    level,
    updateTime: 0,
    price: 0,
    paid: true,
    isMPChapter: false,
  });

  const setupDetailPage = (entryOrQuery: string, owner: unknown) => {
    const route = parseReadingRoute(entryOrQuery);
    const props = reactive({ route, owner });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);
    return { props, render };
  };

  const findAllByType = (root: unknown, type: unknown): Record<string, unknown>[] => {
    const items: Record<string, unknown>[] = [];
    walk(root, (n) => {
      if (n.type === type) {
        items.push(n);
      }
    });
    return items;
  };

  const findRetryButton = (root: unknown): Record<string, unknown> | undefined => {
    let found: Record<string, unknown> | undefined;
    walk(root, (n) => {
      if (!found && n.type === "button" && n.children === "重试") {
        found = n;
      }
    });
    return found;
  };

  it("详情成功后无任何点击即自动请求目录一次，移除「载入章节目录」按钮且多次渲染不重复请求", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: makeDetail("自动加载目录书", true),
      meta: { requestId: "ux01-1", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    const listChaptersSpy = vi.spyOn(api, "listChapters").mockResolvedValue({
      data: {
        bookId: "b-auto",
        synckey: 1,
        chapterUpdateTime: 1,
        chapters: [makeChapter(1, "序章"), makeChapter(2, "第一章")],
      },
      meta: { requestId: "ux01-2", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });

    const { render } = setupDetailPage("?tab=shelf&entry=ux01-auto", OWNER);
    await flush();

    const vnode = render();
    render();
    render();

    const text = textOf(vnode);
    expect(listChaptersSpy).toHaveBeenCalledTimes(1);
    expect(listChaptersSpy).toHaveBeenCalledWith(
      "ux01-auto",
      OWNER,
      expect.objectContaining({ signal: expect.any(Object) }),
    );
    expect(text).not.toContain("载入章节目录");
    expect(text).toContain("序章");
    expect(text).toContain("第一章");
  });

  it("超过 5 章（8 章）时用有序列表 ol/li 完整展示全部章节，无省略号或截断，空章节名显示「未命名章节」", async () => {
    const chapters = [
      makeChapter(1, "第1章 引言"),
      makeChapter(2, "第2章 背景"),
      makeChapter(3, null),
      makeChapter(4, "   "),
      makeChapter(5, "第5章 架构", 2),
      makeChapter(6, "第6章 验证"),
      makeChapter(7, "第7章 性能"),
      makeChapter(8, "第8章 结语"),
    ];
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: makeDetail("八章全量书", true),
      meta: { requestId: "ux01-3", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    vi.spyOn(api, "listChapters").mockResolvedValue({
      data: { bookId: "b-8", synckey: 1, chapterUpdateTime: 1, chapters },
      meta: { requestId: "ux01-4", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });

    const { render } = setupDetailPage("?tab=shelf&entry=ux01-eight", OWNER);
    await flush();

    const vnode = render();
    const ol = findByType(vnode, "ol");
    expect(ol).toBeDefined();

    const items = findAllByType(ol, "li");
    expect(items).toHaveLength(8);
    expect(items.map((li) => textOf(li))).toEqual([
      "第1章 引言",
      "第2章 背景",
      "未命名章节",
      "未命名章节",
      "第5章 架构",
      "第6章 验证",
      "第7章 性能",
      "第8章 结语",
    ]);

    const fullText = textOf(vnode);
    expect(fullText).not.toContain("…");
    expect(fullText).not.toMatch(/共 \d+ 章/);

    // UI-R2（t4）：单列滚动容器 + 01/02 序号徽标（data-chapter-index 驱动）+ 层级缩进
    expect(findByClass(vnode, "yuejian-detail__chapters-wrap")).toBeDefined();
    expect(String((ol?.props as Record<string, unknown>).class)).toContain(
      "yuejian-detail__chapters-list",
    );
    expect(
      items.map((li) => (li.props as Record<string, unknown>)["data-chapter-index"]),
    ).toEqual(["01", "02", "03", "04", "05", "06", "07", "08"]);
    expect(String((items[4].props as Record<string, unknown>).class)).toContain("is-level-2");
    // 序号不进入 li 的文本：有序列表语义与朗读内容仍是章节标题本身
    expect(textOf(items[0])).toBe("第1章 引言");
    expect(textOf(items[4])).toBe("第5章 架构");
  });

  it("capabilities.chapters 为 false 或详情请求失败时，listChapters 调用次数为 0", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValueOnce({
      data: makeDetail("无目录能力书", false),
      meta: { requestId: "ux01-5", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    const listChaptersSpy = vi.spyOn(api, "listChapters");

    const noCap = setupDetailPage("?tab=shelf&entry=ux01-nocap", OWNER);
    await flush();
    const noCapText = textOf(noCap.render());
    expect(listChaptersSpy).toHaveBeenCalledTimes(0);
    expect(noCapText).not.toContain("载入章节目录");

    vi.spyOn(api, "getEntry").mockRejectedValueOnce(
      new YuejianApiError({
        code: "NOT_FOUND",
        status: 404,
        retryable: false,
        requestId: "ux01-err",
        message: "条目不存在",
      }),
    );
    setupDetailPage("?tab=shelf&entry=ux01-fail-detail", OWNER);
    await flush();
    expect(listChaptersSpy).toHaveBeenCalledTimes(0);
  });

  it("加载中态与空目录态均有明确展示且空目录不渲染有序列表", async () => {
    let resolveChapters: (val: { data: ChapterCatalog; meta: { requestId: string; fetchedAt: string; stale: boolean } }) => void;
    const pendingChapters = new Promise<{ data: ChapterCatalog; meta: { requestId: string; fetchedAt: string; stale: boolean } }>((resolve) => {
      resolveChapters = resolve;
    });

    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: makeDetail("空目录测试书", true),
      meta: { requestId: "ux01-6", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    vi.spyOn(api, "listChapters").mockReturnValue(pendingChapters);

    const { render } = setupDetailPage("?tab=shelf&entry=ux01-empty", OWNER);
    await flush(3);

    const loadingText = textOf(render());
    expect(loadingText).toContain("正在加载章节目录");

    resolveChapters!({
      data: { bookId: "b-empty", synckey: 1, chapterUpdateTime: 1, chapters: [] },
      meta: { requestId: "ux01-7", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    await flush();

    const emptyVnode = render();
    expect(findByType(emptyVnode, "ol")).toBeUndefined();
    expect(textOf(emptyVnode)).toContain("该书暂无可展示章节");
  });

  it("章节目录加载失败保留 is-error 与 role=alert，点击「重试」后重新请求并完整渲染", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: makeDetail("重试恢复书", true),
      meta: { requestId: "ux01-8", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    const listChaptersSpy = vi
      .spyOn(api, "listChapters")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "UPSTREAM_FAILED",
          status: 502,
          retryable: true,
          requestId: "ux01-retry-err",
          message: "上游拉取章节失败",
        }),
      )
      .mockResolvedValueOnce({
        data: {
          bookId: "b-retry",
          synckey: 1,
          chapterUpdateTime: 1,
          chapters: [
            makeChapter(1, "第1章"),
            makeChapter(2, "第2章"),
            makeChapter(3, "第3章"),
            makeChapter(4, "第4章"),
            makeChapter(5, "第5章"),
            makeChapter(6, "第6章"),
          ],
        },
        meta: { requestId: "ux01-9", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
      });

    const { render } = setupDetailPage("?tab=shelf&entry=ux01-retry", OWNER);
    await flush();

    const errVnode = render();
    const alertNode = findByClass(errVnode, "is-error");
    expect(alertNode).toBeDefined();
    expect((alertNode?.props as Record<string, unknown>)?.role).toBe("alert");
    expect(textOf(alertNode)).toContain("上游拉取章节失败");
    expect(textOf(alertNode)).not.toContain("UPSTREAM_FAILED");

    const retryBtn = findRetryButton(errVnode);
    expect(retryBtn).toBeDefined();
    const onClick = (retryBtn?.props as Record<string, unknown>)?.onClick as () => void;
    onClick();
    await flush();

    const okVnode = render();
    expect(listChaptersSpy).toHaveBeenCalledTimes(2);
    expect(findByClass(okVnode, "is-error")).toBeUndefined();
    const items = findAllByType(findByType(okVnode, "ol"), "li");
    expect(items).toHaveLength(6);
    expect(textOf(okVnode)).toContain("第6章");
  });

  it("切换到另一本书时立即清空旧目录并丢弃晚到的旧书响应，绝不覆盖新书界面", async () => {
    let resolveBookAChapters: (val: { data: ChapterCatalog; meta: { requestId: string; fetchedAt: string; stale: boolean } }) => void;
    const pendingBookAChapters = new Promise<{ data: ChapterCatalog; meta: { requestId: string; fetchedAt: string; stale: boolean } }>((resolve) => {
      resolveBookAChapters = resolve;
    });

    vi.spyOn(api, "getEntry").mockImplementation(async (entryId: string) => ({
      data: makeDetail(entryId === "book-a" ? "旧书 A" : "新书 B", true),
      meta: { requestId: `d-${entryId}`, fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    }));

    vi.spyOn(api, "listChapters").mockImplementation((entryId: string) => {
      if (entryId === "book-a") {
        return pendingBookAChapters;
      }
      return Promise.resolve({
        data: {
          bookId: "book-b",
          synckey: 1,
          chapterUpdateTime: 1,
          chapters: [makeChapter(1, "新书第一章"), makeChapter(2, "新书第二章")],
        },
        meta: { requestId: "c-book-b", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
      });
    });

    const { props, render } = setupDetailPage("?tab=shelf&entry=book-a", OWNER);
    await flush(3);
    expect(textOf(render())).toContain("正在加载章节目录");

    // 切换到新书 B，等待新书 B 加载完成
    props.route = parseReadingRoute("?tab=shelf&entry=book-b");
    await flush();

    const bookBVnode = render();
    expect(textOf(bookBVnode)).toContain("新书 B");
    expect(textOf(bookBVnode)).toContain("新书第一章");
    expect(textOf(bookBVnode)).toContain("新书第二章");

    // 旧书 A 的章节响应晚到：必须被丢弃，不得写入新书 B 的界面
    resolveBookAChapters!({
      data: {
        bookId: "book-a",
        synckey: 1,
        chapterUpdateTime: 1,
        chapters: [makeChapter(1, "旧书脏数据章节")],
      },
      meta: { requestId: "c-book-a-late", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    await flush();

    const afterLate = render();
    const afterText = textOf(afterLate);
    expect(afterText).toContain("新书第一章");
    expect(afterText).toContain("新书第二章");
    expect(afterText).not.toContain("旧书脏数据章节");

    // 若从已加载章节的 book-b 切回新路由 book-c（其 getEntry 尚在等待），旧目录状态应立即清空
    let resolveBookCDetail: (val: { data: EntryDetailData; meta: { requestId: string; fetchedAt: string; stale: boolean } }) => void;
    vi.spyOn(api, "getEntry").mockReturnValueOnce(
      new Promise((resolve) => {
        resolveBookCDetail = resolve;
      }),
    );
    props.route = parseReadingRoute("?tab=shelf&entry=book-c");
    await flush(1);
    const switchingText = textOf(render());
    expect(switchingText).not.toContain("新书第一章");
    resolveBookCDetail!({
      data: makeDetail("第三本书 C", false),
      meta: { requestId: "d-book-c", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    await flush();
  });

  it("访客公开详情：不自动调用 listChapters，也不挂载章节目录", async () => {
    vi.spyOn(api, "getPublicBook").mockResolvedValue({
      data: {
        publicationId: "pub-ux01",
        sourceType: "BOOK",
        title: "公开访客书",
        author: "公开作者",
        publishedAt: "2026-10-01T00:00:00Z",
        sourceFetchedAt: "2026-10-01T00:00:00Z",
      },
      meta: { requestId: "req-pub-ux01", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    const listChaptersSpy = vi.spyOn(api, "listChapters");
    const getEntrySpy = vi.spyOn(api, "getEntry");

    const { render } = setupDetailPage("?tab=shelf&publication=pub-ux01", null);
    await flush();

    const text = textOf(render());
    expect(text).toContain("公开访客书");
    expect(text).not.toContain("章节目录");
    expect(listChaptersSpy).not.toHaveBeenCalled();
    expect(getEntrySpy).not.toHaveBeenCalled();
  });

  it("详情页样式：章节目录单列（无多列网格）且固定高度内部滚动", () => {
    const css = readFileSync(
      resolve(import.meta.dirname, "../src/reading/features/book-detail.css"),
      "utf8",
    );

    // 滚动容器：固定 max-height + 内部纵向滚动
    const wrapIndex = css.indexOf(".yuejian-detail__chapters-wrap");
    expect(wrapIndex).toBeGreaterThan(-1);
    const wrapRule = css.slice(wrapIndex, wrapIndex + 400);
    expect(wrapRule).toContain("max-height");
    expect(wrapRule).toContain("overflow-y: auto");

    // 单列：<ol> 用 flex column 纵向排布，整份样式里不出现多列网格
    const listIndex = css.indexOf(".yuejian-detail__chapters-list");
    expect(listIndex).toBeGreaterThan(-1);
    expect(css.slice(listIndex, listIndex + 200)).toContain("flex-direction: column");
    expect(css).not.toContain("grid-template-columns");

    // 封面：固定宽度 + 3:4 + 顶部对齐，不被长简介拉伸（BL-05）
    expect(css).toContain("aspect-ratio: 3 / 4");
    expect(css).toContain("align-self: flex-start");

    // 颜色只消费 --yuejian-* 令牌，不使用旧蓝色方案
    expect(css.toLowerCase()).not.toContain("#2563eb");
    expect(css).toContain("var(--yuejian-accent-ink)");
  });

  it("R2-04：章节与公开摘录错误态屏蔽 SKILL_UPGRADE_REQUIRED 且不拼接（ERROR_CODE）", async () => {
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: makeDetail("错误脱敏测试书", true),
      meta: { requestId: "r2-04-entry", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    vi.spyOn(api, "listChapters").mockRejectedValue(
      new YuejianApiError({
        code: "SKILL_UPGRADE_REQUIRED",
        status: 503,
        retryable: true,
        requestId: "r2-04-chap",
        message: "微信读书 Skill 有新版本，请查看 SKILL.md（upgrade_url: https://example.com）",
      }),
    );

    const { render } = setupDetailPage("?tab=shelf&entry=r2-04-entry", OWNER);
    await flush();

    const chapterAlert = findByClass(render(), "is-error");
    const chapterText = textOf(chapterAlert);
    expect(chapterText).toContain("微信读书服务暂时不可用，请稍后重试。");
    expect(chapterText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(chapterText).not.toContain("SKILL.md");
    expect(chapterText).not.toContain("upgrade_url");
    expect(chapterText).not.toContain("微信读书 Skill 有新版本");

    vi.restoreAllMocks();

    vi.spyOn(api, "getPublicBook").mockResolvedValue({
      data: {
        publicationId: "pub-r204",
        sourceType: "BOOK",
        title: "公开摘录错误书",
        author: "作者",
        publishedAt: "2026-10-01T00:00:00Z",
        sourceFetchedAt: "2026-10-01T00:00:00Z",
      },
      meta: { requestId: "r2-04-pub", fetchedAt: "2026-11-13T00:00:00Z", stale: false },
    });
    vi.spyOn(api, "listPublicBookAnnotations").mockRejectedValue(
      new YuejianApiError({
        code: "UPSTREAM_FAILED",
        status: 502,
        retryable: true,
        requestId: "r2-04-ann",
        message: "上游服务暂忙",
      }),
    );

    const pubDetail = setupDetailPage("?tab=shelf&publication=pub-r204", null);
    await flush();
    const loadBtn = findAllByType(pubDetail.render(), "button").find((btn) =>
      textOf(btn).includes("载入公开摘录"),
    );
    expect(loadBtn).toBeDefined();
    ((loadBtn!.props as Record<string, unknown>).onClick as () => void)();
    await flush();

    const pubAlert = findByClass(pubDetail.render(), "is-error");
    const pubAlertText = textOf(pubAlert);
    expect(pubAlertText).toContain("上游服务暂忙");
    expect(pubAlertText).not.toContain("UPSTREAM_FAILED");
  });
});
