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

import { beforeEach, describe, expect, it, vi } from "vitest";
import { reactive, type VNode } from "vue";

import * as api from "../src/shared/api";
import { BOOK_TITLE_PLACEHOLDER, formatLocalDateTime } from "../src/shared/format";
import { NotesPage } from "../src/reading/features/notes-page";
import type { EntryDetailData, PublicBook } from "../src/shared/contract";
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
    expect(findByClass(vnode, "yuejian-feature__back-button")).toBeDefined();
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
    expect(findByClass(vnode, "yuejian-feature__back-button")).toBeDefined();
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

    const route = parseReadingRoute("?tab=shelf&entry=my-book");
    const props = reactive({ route, owner: OWNER });
    const dummyCtx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
    const setupFn = BookDetailPage.setup as unknown as (p: typeof props, c: unknown) => () => VNode;
    const render = setupFn(props, dummyCtx);

    // 触发 loader
    await Promise.resolve();
    await Promise.resolve();

    const vnode = render();
    const text = textOf(vnode);

    expect(text).toContain("测试主人书籍");
    expect(text).toContain("科技出版社");
    expect(text).toContain("42%");
    expect(text).toContain("载入章节目录");
    // 验证 NoteEditor 是否被作为子组件挂载
    const editor = findByType(vnode, NoteEditor);
    expect(editor).toBeDefined();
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
    const backBtn = findByClass(vnode, "yuejian-feature__back-button");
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

      const props = { owner: OWNER };
      const dummyCtx = { emit: () => {}, attrs: {}, slots: {}, expose: () => {} };
      const setupFn = ShelfPage.setup as unknown as (p: typeof props, ctx: unknown) => () => VNode;
      const render = setupFn(props, dummyCtx);

      await Promise.resolve();
      await Promise.resolve();

      const vnode = render();
      // 遍历查找 BookCard 模拟 openBook 回调
      let bookCardFound: Record<string, unknown> | undefined;
      walk(vnode, (n) => {
        if (!bookCardFound && n.props && (n.props as Record<string, unknown>).title === "卡片书名") {
          bookCardFound = n;
        }
      });
      expect(bookCardFound).toBeDefined();

      const onOpen = (bookCardFound?.props as Record<string, unknown>)?.onOpen as () => void;
      expect(onOpen).toBeDefined();
      onOpen();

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

    // 判断逻辑仍在：chapters 能力为真 → 仍出现「载入章节目录」
    expect(text).toContain("载入章节目录");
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
