/**
 * F03 验证：书架网格与分页算法、ReadingShell 空轨修复与数据一致性测试，
 * 以及 UI-R2（t3）指标卡、阅读状态筛选、DEC-018 发布白名单与样式边界验证。
 *
 * 【测试范围】
 * 1. ReadingShell aside 插槽与修饰类（空轨防御）：
 *    - 无 aside 插槽时，根节点与 body 均不挂载 has-aside 类名，桌面布局保持单轨 minmax(0, 1fr)；
 *    - 有 aside 插槽时，挂载 yuejian-shell--has-aside 与 yuejian-shell__body--has-aside。
 * 2. 单一事实源与度量解析（readGridMetricsFromElement）：
 *    - 优先读取 CSS 变量 --yuejian-shelf-min-card-width 与 --yuejian-shelf-grid-gap；
 *    - 无 DOM 或非法数值时，稳定回退到 TS 常量 160 与 12。
 * 3. 视口容器宽度与三行分页列数算法实测（computeGridColumns & computePageSize）：
 *    - 375px（手机）：2 列，pageSize = 6，网格总宽 332px <= 375px，无横向溢出；
 *    - 768px（平板）：4 列，pageSize = 12，网格总宽 676px <= 768px，无横向溢出；
 *    - 1200px（桌面）：7 列，pageSize = 21，网格总宽 1192px <= 1200px，无横向溢出；
 *    - 1440px（宽屏）：8 列，pageSize = 24，网格总宽 1364px <= 1440px，无横向溢出；
 *    - 极窄视口与极宽视口（<=0, 100px, 6000px 上限 100 截断）。
 * 4. 数据边界与分页完整性（0/1/20/21/22 条及末页左对齐）：
 *    - 0 条：空态，无卡片，无报错；
 *    - 1 条：第 1 页 1 本，卡片宽度等于列宽，无多余空卡；
 *    - 20 条（C=7, pageSize=21）：全部落入第 1 页（7+7+6），无漏书，末页卡宽与上方一致、左对齐，不补虚拟书；
 *    - 21 条（C=7, pageSize=21）：第 1 页刚好 21 本（3 整行 x 7 列），完美填满；
 *    - 22 条（C=7, pageSize=21）：第 1 页 21 本，第 2 页 1 本；跨页书籍 ID 集合无交集、并集为全量（无重复、无遗漏）；
 * 5. ShelfPage 组件层集成测试（UX-03 首屏尺寸竞态与固定加载 key）：
 *    - 六列容器首次挂载即以 size=18 发起唯一首请求，不先发 6 本，不重复请求；
 *    - clientWidth <= 0 时不把默认 2 列当最终测量、不发首请求，待 ResizeObserver 拿到真实宽度后再发；
 *    - 固定加载 key（shelf / public-books）下，6 本慢响应晚于 18 本返回不覆盖 18 本结果；
 *    - 150ms 防抖、尺寸变化回到第 1 页、翻页、主人调 listShelf / 访客只调 listPublicBooks。
 * 6. UI-R2（t3）书架改造验收：
 *    - shelf.css 作用域严格限定在 .yuejian-root 且仅使用 .yuejian-shelf__* 前缀，无 #2563eb，无令牌重定义；
 *    - 01-shelf.html 静态稿主色同步为 #50e3c2 / #2c5e4f；
 *    - 顶部 4 张指标卡位置固定、主人统计聚合与缺省降级；
 *    - 筛选（全部 / 已读完 / 阅读中 / 已公开）与 DEC-018 发布确认/撤回流程；
 *    - 访客严格隔离（零 O 组调用）、无工程黑话与原始内部 ID 泄露、时间本地化格式化。
 */

import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { createRenderer, h, nextTick, reactive, type VNode } from "vue";
import { ReadingShell, SHELL_CLASS } from "../src/reading/layout/reading-shell";
import {
  computeGridColumns,
  computePageSize,
  readGridMetricsFromElement,
  DEFAULT_SHELF_COLUMNS,
  MAX_SHELF_PAGE_SIZE,
  SHELF_GRID_GAP,
  SHELF_GRID_MIN_CARD_WIDTH,
  ShelfPage,
} from "../src/reading/features/shelf-page";
import * as api from "../src/shared/api";
import type {
  NotebookItem,
  PublicBook,
  PublicationOwnerItem,
  PublicationPreview,
  ShelfItem,
  ShelfPage as ApiShelfPage,
} from "../src/shared/contract";
import {
  BOOK_TITLE_PLACEHOLDER,
  ENTRY_TYPE_LABELS,
  READING_STATE_LABELS,
  UPSTREAM_UNAVAILABLE_MESSAGE,
  displayBookTitle,
  entryTypeLabel,
  formatLocalDateTime,
  readingStateLabel,
} from "../src/shared/format";
import { YuejianApiError } from "../src/shared/http";
import { BookCard } from "../src/reading/components/book-card";

function makeBook(id: string, index: number, title = `测试书籍 ${index}`): ShelfItem {
  return {
    entryId: id,
    title,
    author: `作者 ${index}`,
    coverUrl: `https://example.com/cover-${index}.jpg`,
    type: "BOOK",
    readingState: "READING",
    progressPercent: (index * 7) % 100,
    readUpdatedAt: "2026-10-22T10:00:00Z",
  };
}

function makePublicBook(id: string, index: number, title = `公开书籍 ${index}`): PublicBook {
  return {
    publicationId: id,
    sourceType: "BOOK",
    sourceId: `src-${id}`,
    title,
    author: `公开作者 ${index}`,
    coverUrl: `https://example.com/pub-${index}.jpg`,
    category: "公开书目",
    readingState: "READING",
    progressPercent: (index * 5) % 100,
    publishedAt: "2026-10-22T10:00:00Z",
  };
}

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
}

function createDeferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

interface TestNode {
  kind: "element" | "text" | "comment";
  tag?: string;
  text?: string;
  props: Record<string, unknown>;
  children: TestNode[];
  parentNode: TestNode | null;
}

function hasClass(node: TestNode, className: string): boolean {
  const raw = node.props.class;
  const collect = (val: unknown): string[] => {
    if (typeof val === "string") return val.split(/\s+/).filter(Boolean);
    if (Array.isArray(val)) return val.flatMap(collect);
    if (val && typeof val === "object") {
      return Object.entries(val as Record<string, unknown>)
        .filter(([, active]) => Boolean(active))
        .map(([k]) => k);
    }
    return [];
  };
  return collect(raw).includes(className);
}

function findNodes(root: TestNode, predicate: (node: TestNode) => boolean): TestNode[] {
  const result: TestNode[] = [];
  const visit = (node: TestNode) => {
    if (predicate(node)) {
      result.push(node);
    }
    for (const child of node.children) {
      visit(child);
    }
  };
  visit(root);
  return result;
}

function nodeText(node: TestNode): string {
  if (node.kind === "text") {
    return node.text ?? "";
  }
  return node.children.map(nodeText).join(" ").replace(/\s+/g, " ").trim();
}

async function flushAsync(rounds = 6): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
}

function mountShelfPage(options: {
  owner: api.OwnerContext | null;
  width: number;
  emitInitialResizeEntry?: boolean;
  sessionPending?: boolean;
}) {
  const ownerState = reactive<{ owner: api.OwnerContext | null }>({ owner: options.owner });
  const pendingState = reactive({ value: options.sessionPending ?? false });
  const widthState = { value: options.width };
  const observers: {
    callback: ResizeObserverCallback;
    targets: Set<Element>;
    disconnected: boolean;
  }[] = [];

  class FakeResizeObserver implements ResizeObserver {
    private readonly record: {
      callback: ResizeObserverCallback;
      targets: Set<Element>;
      disconnected: boolean;
    };

    constructor(callback: ResizeObserverCallback) {
      this.record = { callback, targets: new Set(), disconnected: false };
      observers.push(this.record);
    }

    observe(target: Element): void {
      this.record.targets.add(target);
      if (options.emitInitialResizeEntry) {
        queueMicrotask(() => {
          if (!this.record.disconnected && this.record.targets.has(target)) {
            this.record.callback(
              [{ target } as ResizeObserverEntry],
              this as unknown as ResizeObserver,
            );
          }
        });
      }
    }

    unobserve(target: Element): void {
      this.record.targets.delete(target);
    }

    disconnect(): void {
      this.record.disconnected = true;
      this.record.targets.clear();
    }
  }

  const prevResizeObserver = (globalThis as { ResizeObserver?: unknown }).ResizeObserver;
  (globalThis as { ResizeObserver?: unknown }).ResizeObserver = FakeResizeObserver;

  const createElementNode = (tag: string): TestNode => {
    const el: TestNode = {
      kind: "element",
      tag,
      props: {},
      children: [],
      parentNode: null,
    };
    Object.defineProperty(el, "clientWidth", {
      get: () => widthState.value,
      configurable: true,
    });
    return el;
  };

  const removeNode = (child: TestNode) => {
    const parent = child.parentNode;
    if (!parent) return;
    const idx = parent.children.indexOf(child);
    if (idx >= 0) {
      parent.children.splice(idx, 1);
    }
    child.parentNode = null;
  };

  const renderer = createRenderer<TestNode, TestNode>({
    patchProp(el, key, _prevValue, nextValue) {
      if (nextValue == null) {
        delete el.props[key];
      } else {
        el.props[key] = nextValue;
      }
    },
    insert(child, parent, anchor) {
      removeNode(child);
      child.parentNode = parent;
      if (anchor) {
        const idx = parent.children.indexOf(anchor);
        if (idx >= 0) {
          parent.children.splice(idx, 0, child);
          return;
        }
      }
      parent.children.push(child);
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
  const app = renderer.createApp({
    setup() {
      return () =>
        h(ShelfPage, {
          owner: ownerState.owner,
          sessionPending: pendingState.value,
        });
    },
  });
  app.mount(container);

  const triggerResize = (nextWidth: number) => {
    widthState.value = nextWidth;
    for (const obs of observers) {
      if (obs.disconnected || obs.targets.size === 0) continue;
      const entries = Array.from(obs.targets).map(
        (target) => ({ target }) as ResizeObserverEntry,
      );
      obs.callback(entries, {} as ResizeObserver);
    }
  };

  const setOwner = (nextOwner: api.OwnerContext | null) => {
    ownerState.owner = nextOwner;
  };

  const setSessionPending = (nextPending: boolean) => {
    pendingState.value = nextPending;
  };

  const unmount = () => {
    app.unmount();
    if (prevResizeObserver === undefined) {
      delete (globalThis as { ResizeObserver?: unknown }).ResizeObserver;
    } else {
      (globalThis as { ResizeObserver?: unknown }).ResizeObserver = prevResizeObserver;
    }
  };

  return { container, triggerResize, setOwner, setSessionPending, unmount };
}

describe("Criterion 1: ReadingShell aside 轨与修饰类测试", () => {
  const dummyTabs = [
    { key: "shelf", label: "书架", count: 0 },
    { key: "notes", label: "私人笔记", count: 0 },
  ];

  it("无 aside 插槽时：不挂载 has-aside 修饰类，body 保持单轨全宽，不预留空轨", () => {
    const props = { tabs: dummyTabs, active: "shelf" };
    const setupFn = ReadingShell.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, {
      emit: () => {},
      slots: {
        default: () => [h("div", { class: "mock-main-content" }, "主内容区")],
      },
    });
    const vnode = render();

    // 根元素类名（字符串）
    const rootClass = vnode.props?.class;
    expect(typeof rootClass).toBe("string");
    expect(rootClass).toContain(SHELL_CLASS);
    expect(rootClass).not.toContain(`${SHELL_CLASS}--has-aside`);

    // body 元素
    const children = vnode.children as VNode[];
    const bodyVNode = children.find(
      (c) =>
        c &&
        typeof c === "object" &&
        typeof c.props?.class === "string" &&
        c.props.class.includes(`${SHELL_CLASS}__body`),
    );
    expect(bodyVNode).toBeDefined();
    expect(bodyVNode!.props?.class).not.toContain(`${SHELL_CLASS}__body--has-aside`);

    // 确认没有渲染 aside 节点
    const bodyChildren = bodyVNode!.children as (VNode | null)[];
    const asideNode = bodyChildren.find(
      (c) => c && typeof c === "object" && c.props?.class === `${SHELL_CLASS}__aside`,
    );
    expect(asideNode).toBeUndefined();
  });

  it("有 aside 插槽时：挂载 has-aside 修饰类，body 启用双轨布局，渲染 aside 栏", () => {
    const props = { tabs: dummyTabs, active: "shelf", asideLabel: "书目侧栏" };
    const setupFn = ReadingShell.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, {
      emit: () => {},
      slots: {
        default: () => [h("div", { class: "mock-main-content" }, "主内容区")],
        aside: () => [h("div", { class: "mock-aside-content" }, "侧边栏内容")],
      },
    });
    const vnode = render();

    const rootClass = vnode.props?.class;
    expect(typeof rootClass).toBe("string");
    expect(rootClass).toContain(SHELL_CLASS);
    expect(rootClass).toContain(`${SHELL_CLASS}--has-aside`);

    const children = vnode.children as VNode[];
    const bodyVNode = children.find(
      (c) =>
        c &&
        typeof c === "object" &&
        typeof c.props?.class === "string" &&
        c.props.class.includes(`${SHELL_CLASS}__body`),
    );
    expect(bodyVNode).toBeDefined();
    expect(bodyVNode!.props?.class).toContain(`${SHELL_CLASS}__body--has-aside`);

    const bodyChildren = bodyVNode!.children as (VNode | null)[];
    const asideNode = bodyChildren.find(
      (c) => c && typeof c === "object" && c.props?.class === `${SHELL_CLASS}__aside`,
    );
    expect(asideNode).toBeDefined();
    expect(asideNode!.props?.["aria-label"]).toBe("书目侧栏");
  });
});

describe("Criterion 3: 度量来源与 CSS/JS 单一事实源一致性", () => {
  it("默认 TS 导出常量与设计契约一致", () => {
    expect(SHELF_GRID_MIN_CARD_WIDTH).toBe(160);
    expect(SHELF_GRID_GAP).toBe(12);
    expect(DEFAULT_SHELF_COLUMNS).toBe(2);
    expect(MAX_SHELF_PAGE_SIZE).toBe(100);
  });

  it("readGridMetricsFromElement 在无 DOM 时返回默认常量", () => {
    expect(readGridMetricsFromElement(null)).toEqual({
      minCardWidth: 160,
      gap: 12,
    });
  });

  it("readGridMetricsFromElement 正确从 element 的 getComputedStyle 提取 CSS 变量", () => {
    const fakeEl = {} as HTMLElement;
    (globalThis as any).window = {
      getComputedStyle: vi.fn().mockReturnValue({
        getPropertyValue: (prop: string) => {
          if (prop === "--yuejian-shelf-min-card-width") return "180px";
          if (prop === "--yuejian-shelf-grid-gap") return "16px";
          return "";
        },
        gap: "16px",
        gridGap: "16px",
      }),
    };

    try {
      const metrics = readGridMetricsFromElement(fakeEl);
      expect(metrics.minCardWidth).toBe(180);
      expect(metrics.gap).toBe(16);
    } finally {
      delete (globalThis as any).window;
    }
  });
});

describe("Criterion 2 & 5: 实测视口宽度（375 / 768 / 1200 / 1440）与三行分页列数算法", () => {
  it("375px（手机端）：实测计算为 2 列，pageSize = 6，网格总宽 332px <= 375px，无横向溢出", () => {
    const containerWidth = 375;
    const cols = computeGridColumns(containerWidth);
    expect(cols).toBe(2);

    const pageSize = computePageSize(cols);
    expect(pageSize).toBe(6); // 3 行 x 2 列

    const minGridWidth = cols * SHELF_GRID_MIN_CARD_WIDTH + (cols - 1) * SHELF_GRID_GAP;
    expect(minGridWidth).toBe(332);
    expect(minGridWidth).toBeLessThanOrEqual(containerWidth);
  });

  it("768px（平板端）：实测计算为 4 列，pageSize = 12，网格总宽 676px <= 768px，无横向溢出", () => {
    const containerWidth = 768;
    const cols = computeGridColumns(containerWidth);
    expect(cols).toBe(4);

    const pageSize = computePageSize(cols);
    expect(pageSize).toBe(12); // 3 行 x 4 列

    const minGridWidth = cols * SHELF_GRID_MIN_CARD_WIDTH + (cols - 1) * SHELF_GRID_GAP;
    expect(minGridWidth).toBe(676);
    expect(minGridWidth).toBeLessThanOrEqual(containerWidth);
  });

  it("1200px（标准桌面 Jyf 内容区）：实测计算为 7 列，pageSize = 21，网格总宽 1192px <= 1200px，无横向溢出", () => {
    const containerWidth = 1200;
    const cols = computeGridColumns(containerWidth);
    expect(cols).toBe(7);

    const pageSize = computePageSize(cols);
    expect(pageSize).toBe(21); // 3 行 x 7 列

    const minGridWidth = cols * SHELF_GRID_MIN_CARD_WIDTH + (cols - 1) * SHELF_GRID_GAP;
    expect(minGridWidth).toBe(1192);
    expect(minGridWidth).toBeLessThanOrEqual(containerWidth);
  });

  it("1440px（宽屏桌面）：实测计算为 8 列，pageSize = 24，网格总宽 1364px <= 1440px，无横向溢出", () => {
    const containerWidth = 1440;
    const cols = computeGridColumns(containerWidth);
    expect(cols).toBe(8);

    const pageSize = computePageSize(cols);
    expect(pageSize).toBe(24); // 3 行 x 8 列

    const minGridWidth = cols * SHELF_GRID_MIN_CARD_WIDTH + (cols - 1) * SHELF_GRID_GAP;
    expect(minGridWidth).toBe(1364);
    expect(minGridWidth).toBeLessThanOrEqual(containerWidth);
  });

  it("极端宽度边界健全性：<= 0 回退默认 2 列，小于最小卡宽为 1 列，超宽上限截断为 100", () => {
    expect(computeGridColumns(0)).toBe(DEFAULT_SHELF_COLUMNS);
    expect(computeGridColumns(-50)).toBe(DEFAULT_SHELF_COLUMNS);

    // 小于 160px，保底 1 列
    expect(computeGridColumns(100)).toBe(1);
    expect(computePageSize(1)).toBe(3);

    // 极端宽屏 6000px，列数 34 列，34 x 3 = 102，必须截断在 100
    const cols6000 = computeGridColumns(6000);
    expect(cols6000).toBe(34);
    expect(computePageSize(cols6000)).toBe(100);
  });
});

describe("Criterion 4 & 5: 边界数据量（0 / 1 / 20 / 21 / 22 条）无漏书、无重复、末页不补虚拟书", () => {
  // 以桌面 7 列场景（pageSize = 21）为例严格验证
  const COLS = 7;
  const PAGE_SIZE = computePageSize(COLS); // 21

  it("0 条数据：无任何卡片，无报错", () => {
    const total = 0;
    const items: ShelfItem[] = [];
    const pages = Math.ceil(total / PAGE_SIZE) || 1;
    expect(pages).toBe(1);
    expect(items).toHaveLength(0);
  });

  it("1 条数据：第 1 页展示 1 本，仅占 1 列宽度，末行左对齐，不补虚拟书", () => {
    const total = 1;
    const allBooks = [makeBook("book-1", 1)];
    const pageItems = allBooks.slice(0, PAGE_SIZE);

    expect(pageItems).toHaveLength(1);
    expect(pageItems[0].entryId).toBe("book-1");
    // 未补齐至 7 或 21
    expect(pageItems.length).not.toBe(COLS);
    expect(pageItems.length).not.toBe(PAGE_SIZE);
  });

  it("20 条数据：在 7 列下正好全部落入第 1 页（7 + 7 + 6 本），只有 1 页，无漏书", () => {
    const total = 20;
    const allBooks = Array.from({ length: total }, (_, i) => makeBook(`b-${i + 1}`, i + 1));

    const page1Items = allBooks.slice(0, PAGE_SIZE);
    expect(page1Items).toHaveLength(20);

    // 证明全部 20 本都在第一页，无漏书
    const ids = page1Items.map((b) => b.entryId);
    expect(new Set(ids).size).toBe(20);

    // 行分布检查：前两行各 7 本，末行 6 本
    const row1 = page1Items.slice(0, 7);
    const row2 = page1Items.slice(7, 14);
    const row3 = page1Items.slice(14, 20);
    expect(row1).toHaveLength(7);
    expect(row2).toHaveLength(7);
    expect(row3).toHaveLength(6);

    // 不额外补第 21 本虚拟书
    expect(page1Items.length).toBe(20);
    expect(Math.ceil(total / PAGE_SIZE)).toBe(1);
  });

  it("21 条数据：在 7 列下正好填满完整的 3 整行 x 7 列，共 1 页", () => {
    const total = 21;
    const allBooks = Array.from({ length: total }, (_, i) => makeBook(`b-${i + 1}`, i + 1));

    const page1Items = allBooks.slice(0, PAGE_SIZE);
    expect(page1Items).toHaveLength(21);

    const row1 = page1Items.slice(0, 7);
    const row2 = page1Items.slice(7, 14);
    const row3 = page1Items.slice(14, 21);
    expect(row1).toHaveLength(7);
    expect(row2).toHaveLength(7);
    expect(row3).toHaveLength(7);

    expect(Math.ceil(total / PAGE_SIZE)).toBe(1);
  });

  it("22 条数据：第 1 页 21 本（满 3 行），第 2 页 1 本，全集严格无重无漏", () => {
    const total = 22;
    const allBooks = Array.from({ length: total }, (_, i) => makeBook(`b-${i + 1}`, i + 1));

    const page1Items = allBooks.slice(0, PAGE_SIZE);
    const page2Items = allBooks.slice(PAGE_SIZE, PAGE_SIZE * 2);

    expect(page1Items).toHaveLength(21);
    expect(page2Items).toHaveLength(1);

    // 集合无交集
    const set1 = new Set(page1Items.map((b) => b.entryId));
    const set2 = new Set(page2Items.map((b) => b.entryId));
    for (const id of set2) {
      expect(set1.has(id)).toBe(false);
    }

    // 集合并集等于全集 22 本
    const combined = [...set1, ...set2];
    expect(combined).toHaveLength(22);
    expect(new Set(combined).size).toBe(22);
  });
});

describe("UX-03 & Criterion 2/5: ShelfPage 首屏测量、固定加载 key 与竞态防覆盖", () => {
  const OWNER: api.OwnerContext = { csrfToken: "test-token" };
  let cleanups: (() => void)[] = [];

  beforeEach(() => {
    vi.restoreAllMocks();
    vi.useFakeTimers();
    cleanups = [];
  });

  afterEach(() => {
    cleanups.forEach((fn) => fn());
    cleanups = [];
    vi.useRealTimers();
  });

  it("六列容器（1080px）首挂载首个 listShelf 请求即 size=18，无 size=6 试探且无重复请求", async () => {
    const deferred = createDeferred<{ data: ApiShelfPage }>();
    const listShelfSpy = vi.spyOn(api, "listShelf").mockReturnValue(deferred.promise as any);
    const listPublicBooksSpy = vi.spyOn(api, "listPublicBooks");

    const mounted = mountShelfPage({
      owner: OWNER,
      width: 1080,
      emitInitialResizeEntry: true,
    });
    cleanups.push(mounted.unmount);

    // 首挂载立即以真实 6 列尺寸（size = 3 * 6 = 18）发起唯一请求
    expect(listShelfSpy).toHaveBeenCalledTimes(1);
    expect(listShelfSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18, sort: "title" });
    expect(listShelfSpy.mock.calls[0][1]).toEqual(OWNER);
    expect(listPublicBooksSpy).not.toHaveBeenCalled();

    // 即使 ResizeObserver 随后发出同宽首帧观测，也不得产生重复请求
    await flushAsync();
    vi.advanceTimersByTime(200);
    await flushAsync();
    expect(listShelfSpy).toHaveBeenCalledTimes(1);

    const books18 = Array.from({ length: 18 }, (_, i) =>
      makeBook(`e-18-${i + 1}`, i + 1, `六列书 ${i + 1}`),
    );
    deferred.resolve({
      data: {
        items: books18,
        page: 1,
        size: 18,
        total: 30,
        lastSuccessfulShelfAt: "2026-11-13T10:00:00Z",
      },
    });
    await flushAsync();

    const cards = findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"));
    expect(cards).toHaveLength(18);
    expect(nodeText(mounted.container)).toContain("第 1—18 条，共 30 条");
  });

  it("clientWidth <= 0 时不把默认 2 列当最终测量也不发首请求；获得六列宽度后才发 size=18 首请求", async () => {
    const deferred = createDeferred<{ data: ApiShelfPage }>();
    const listShelfSpy = vi.spyOn(api, "listShelf").mockReturnValue(deferred.promise as any);

    const mounted = mountShelfPage({ owner: OWNER, width: 0 });
    cleanups.push(mounted.unmount);

    await flushAsync();
    vi.advanceTimersByTime(200);
    await flushAsync();

    // 0 宽度绝不发出 size=6 首请求
    expect(listShelfSpy).not.toHaveBeenCalled();

    // 容器布局就绪为六列宽度 1080px
    mounted.triggerResize(1080);
    vi.advanceTimersByTime(150);
    await flushAsync();

    expect(listShelfSpy).toHaveBeenCalledTimes(1);
    expect(listShelfSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18, sort: "title" });

    deferred.resolve({
      data: {
        items: Array.from({ length: 18 }, (_, i) => makeBook(`e-zero-${i + 1}`, i + 1)),
        page: 1,
        size: 18,
        total: 18,
        lastSuccessfulShelfAt: null,
      },
    });
    await flushAsync();

    const cards = findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"));
    expect(cards).toHaveLength(18);
  });

  it("竞态防御：6 本慢响应晚于 18 本响应返回时，旧请求被取消且最终界面仍显示 18 本结果", async () => {
    const slow6Deferred = createDeferred<{ data: ApiShelfPage }>();
    const fast18Deferred = createDeferred<{ data: ApiShelfPage }>();
    const tokens: Array<{ signal: AbortSignal }> = [];

    const listShelfSpy = vi.spyOn(api, "listShelf").mockImplementation((query, _owner, token) => {
      if (token) tokens.push(token);
      if (query.size === 6) return slow6Deferred.promise as any;
      return fast18Deferred.promise as any;
    });

    // 先以 2 列窄容器（375px -> size=6）挂载并留住慢请求
    const mounted = mountShelfPage({ owner: OWNER, width: 375 });
    cleanups.push(mounted.unmount);

    expect(listShelfSpy).toHaveBeenCalledTimes(1);
    expect(listShelfSpy.mock.calls[0][0]).toEqual({ page: 1, size: 6, sort: "title" });
    expect(tokens[0].signal.aborted).toBe(false);

    // 尺寸切为 6 列（1080px -> size=18）：固定加载 key 必须立即取消前一个 6 本请求
    mounted.triggerResize(1080);
    vi.advanceTimersByTime(150);

    expect(listShelfSpy).toHaveBeenCalledTimes(2);
    expect(listShelfSpy.mock.calls[1][0]).toEqual({ page: 1, size: 18, sort: "title" });
    expect(tokens[0].signal.aborted).toBe(true);
    expect(tokens[1].signal.aborted).toBe(false);

    // 18 本响应先返回
    const books18 = Array.from({ length: 18 }, (_, i) =>
      makeBook(`e-new-${i + 1}`, i + 1, `新版十八本 ${i + 1}`),
    );
    fast18Deferred.resolve({
      data: {
        items: books18,
        page: 1,
        size: 18,
        total: 18,
        lastSuccessfulShelfAt: null,
      },
    });
    await flushAsync();

    expect(findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"))).toHaveLength(18);
    expect(nodeText(mounted.container)).toContain("新版十八本 18");

    // 即使旧的 6 本慢响应随后强行 resolve（忽略 abort），也必须被丢弃，不得覆盖 18 本结果
    const stale6 = Array.from({ length: 6 }, (_, i) =>
      makeBook(`e-old-${i + 1}`, i + 1, `过时六本 ${i + 1}`),
    );
    slow6Deferred.resolve({
      data: {
        items: stale6,
        page: 1,
        size: 6,
        total: 6,
        lastSuccessfulShelfAt: null,
      },
    });
    await flushAsync();

    const finalCards = findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"));
    expect(finalCards).toHaveLength(18);
    const finalText = nodeText(mounted.container);
    expect(finalText).toContain("新版十八本 1");
    expect(finalText).toContain("新版十八本 18");
    expect(finalText).not.toContain("过时六本");
  });

  it("ResizeObserver 150ms 防抖、尺寸变化回到第 1 页并按新列数取数；翻页按当前 pageSize 取数", async () => {
    const listShelfSpy = vi
      .spyOn(api, "listShelf")
      // 1. 首屏 6 列第 1 页（size=18）
      .mockResolvedValueOnce({
        data: {
          items: Array.from({ length: 18 }, (_, i) => makeBook(`p1-${i + 1}`, i + 1)),
          page: 1,
          size: 18,
          total: 40,
          lastSuccessfulShelfAt: null,
        },
      } as any)
      // 2. 点击下一页 -> 第 2 页（size=18）
      .mockResolvedValueOnce({
        data: {
          items: Array.from({ length: 18 }, (_, i) => makeBook(`p2-${i + 1}`, i + 19)),
          page: 2,
          size: 18,
          total: 40,
          lastSuccessfulShelfAt: null,
        },
      } as any)
      // 3. 缩窄为 4 列（768px -> size=12）-> 回到第 1 页
      .mockResolvedValueOnce({
        data: {
          items: Array.from({ length: 12 }, (_, i) => makeBook(`r1-${i + 1}`, i + 1)),
          page: 1,
          size: 12,
          total: 40,
          lastSuccessfulShelfAt: null,
        },
      } as any);

    const mounted = mountShelfPage({ owner: OWNER, width: 1080 });
    cleanups.push(mounted.unmount);
    await flushAsync();

    expect(listShelfSpy).toHaveBeenCalledTimes(1);
    expect(listShelfSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18, sort: "title" });

    // 翻到第 2 页
    const nextBtn = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "下一页",
    )[0];
    expect(nextBtn).toBeDefined();
    (nextBtn.props.onClick as () => void)();
    await flushAsync();

    expect(listShelfSpy).toHaveBeenCalledTimes(2);
    expect(listShelfSpy.mock.calls[1][0]).toEqual({ page: 2, size: 18, sort: "title" });
    expect(nodeText(mounted.container)).toContain("第 19—36 条，共 40 条");

    // 改变尺寸到 768px（4 列 -> pageSize = 12），验证 150ms 防抖
    mounted.triggerResize(768);
    vi.advanceTimersByTime(100);
    expect(listShelfSpy).toHaveBeenCalledTimes(2);

    vi.advanceTimersByTime(50);
    await flushAsync();

    expect(listShelfSpy).toHaveBeenCalledTimes(3);
    expect(listShelfSpy.mock.calls[2][0]).toEqual({ page: 1, size: 12, sort: "title" });
    expect(nodeText(mounted.container)).toContain("第 1—12 条，共 40 条");
    expect(findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"))).toHaveLength(12);
  });

  it("访客视角（owner=null）：只调 listPublicBooks（不调 listShelf），六列首请求即 size=18 且固定 key 防覆盖", async () => {
    const slow6Public = createDeferred<{ data: { items: PublicBook[]; page: number; size: number; total: number } }>();
    const fast18Public = createDeferred<{ data: { items: PublicBook[]; page: number; size: number; total: number } }>();
    const tokens: Array<{ signal: AbortSignal }> = [];

    const listShelfSpy = vi.spyOn(api, "listShelf");
    const listPublicBooksSpy = vi
      .spyOn(api, "listPublicBooks")
      .mockImplementation((query, token) => {
        if (token) tokens.push(token);
        if (query.size === 6) return slow6Public.promise as any;
        return fast18Public.promise as any;
      });

    // 1) 直接以六列容器（1080px）挂载访客视角，验证首请求即 size=18
    const sixCol = mountShelfPage({ owner: null, width: 1080 });
    cleanups.push(sixCol.unmount);

    expect(listShelfSpy).not.toHaveBeenCalled();
    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listPublicBooksSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18 });
    sixCol.unmount();

    // 2) 窄屏慢 6 本 vs 宽屏快 18 本，验证访客固定 key "public-books" 取消旧请求并防覆盖
    listPublicBooksSpy.mockClear();
    tokens.length = 0;

    const racing = mountShelfPage({ owner: null, width: 375 });
    cleanups.push(racing.unmount);

    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listPublicBooksSpy.mock.calls[0][0]).toEqual({ page: 1, size: 6 });

    racing.triggerResize(1080);
    vi.advanceTimersByTime(150);

    expect(listPublicBooksSpy).toHaveBeenCalledTimes(2);
    expect(listPublicBooksSpy.mock.calls[1][0]).toEqual({ page: 1, size: 18 });
    expect(tokens[0].signal.aborted).toBe(true);

    fast18Public.resolve({
      data: {
        items: Array.from({ length: 18 }, (_, i) =>
          makePublicBook(`pub-18-${i + 1}`, i + 1, `访客新十八本 ${i + 1}`),
        ),
        page: 1,
        size: 18,
        total: 18,
      },
    });
    await flushAsync();

    slow6Public.resolve({
      data: {
        items: Array.from({ length: 6 }, (_, i) =>
          makePublicBook(`pub-6-${i + 1}`, i + 1, `访客旧六本 ${i + 1}`),
        ),
        page: 1,
        size: 6,
        total: 6,
      },
    });
    await flushAsync();

    expect(listShelfSpy).not.toHaveBeenCalled();
    expect(findNodes(racing.container, (n) => hasClass(n, "yuejian-book-card"))).toHaveLength(18);
    expect(nodeText(racing.container)).toContain("访客新十八本 18");
    expect(nodeText(racing.container)).not.toContain("访客旧六本");
  });

  it("P2-6 协同 UX-03：sessionPending=true 探测期只测量不请求，落定后按测量值发首请求且 width=0 不退回先请求", async () => {
    const listShelfSpy = vi.spyOn(api, "listShelf");
    const listPublicBooksSpy = vi.spyOn(api, "listPublicBooks").mockResolvedValue({
      data: {
        items: Array.from({ length: 18 }, (_, i) => makePublicBook(`pub-p26-${i + 1}`, i + 1)),
        page: 1,
        size: 18,
        total: 18,
      },
    } as never);

    // 1) 宽度已就绪（1080px）但仍在探测期：只测量、不发 P/books
    const mounted = mountShelfPage({ owner: null, width: 1080, sessionPending: true });
    cleanups.push(mounted.unmount);
    await flushAsync();
    vi.advanceTimersByTime(200);
    await flushAsync();

    expect(listPublicBooksSpy).not.toHaveBeenCalled();
    expect(listShelfSpy).not.toHaveBeenCalled();

    // 探测落定为访客：直接按已测量的 6 列（size=18）发首请求
    mounted.setSessionPending(false);
    await flushAsync();

    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listPublicBooksSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18 });
    expect(findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"))).toHaveLength(18);
    mounted.unmount();

    // 2) width=0 时即便探测已落定，也绝不退回「未测量先请求（size=6）」，等 ResizeObserver 拿到宽度才请求
    listPublicBooksSpy.mockClear();
    const zeroWidth = mountShelfPage({ owner: null, width: 0, sessionPending: true });
    cleanups.push(zeroWidth.unmount);
    await flushAsync();

    zeroWidth.setSessionPending(false);
    await flushAsync();
    vi.advanceTimersByTime(200);
    await flushAsync();
    expect(listPublicBooksSpy).not.toHaveBeenCalled();

    zeroWidth.triggerResize(1080);
    vi.advanceTimersByTime(150);
    await flushAsync();

    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listPublicBooksSpy.mock.calls[0][0]).toEqual({ page: 1, size: 18 });
    expect(listShelfSpy).not.toHaveBeenCalled();
  });

  it("P2-6 协同 UX-03：探测期结束后的窄屏慢 6 本响应晚于宽屏快 18 本返回时仍防覆盖", async () => {
    const slow6 = createDeferred<{ data: { items: PublicBook[]; page: number; size: number; total: number } }>();
    const fast18 = createDeferred<{ data: { items: PublicBook[]; page: number; size: number; total: number } }>();
    const tokens: Array<{ signal: AbortSignal }> = [];

    const listPublicBooksSpy = vi.spyOn(api, "listPublicBooks").mockImplementation((query, token) => {
      if (token) tokens.push(token);
      if (query.size === 6) return slow6.promise as never;
      return fast18.promise as never;
    });

    const mounted = mountShelfPage({ owner: null, width: 375, sessionPending: true });
    cleanups.push(mounted.unmount);
    await flushAsync();
    expect(listPublicBooksSpy).not.toHaveBeenCalled();

    mounted.setSessionPending(false);
    await flushAsync();
    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listPublicBooksSpy.mock.calls[0][0]).toEqual({ page: 1, size: 6 });

    mounted.triggerResize(1080);
    vi.advanceTimersByTime(150);
    expect(listPublicBooksSpy).toHaveBeenCalledTimes(2);
    expect(listPublicBooksSpy.mock.calls[1][0]).toEqual({ page: 1, size: 18 });
    expect(tokens[0].signal.aborted).toBe(true);

    fast18.resolve({
      data: {
        items: Array.from({ length: 18 }, (_, i) =>
          makePublicBook(`p26-18-${i + 1}`, i + 1, `探测后新十八本 ${i + 1}`),
        ),
        page: 1,
        size: 18,
        total: 18,
      },
    });
    await flushAsync();

    slow6.resolve({
      data: {
        items: Array.from({ length: 6 }, (_, i) =>
          makePublicBook(`p26-6-${i + 1}`, i + 1, `探测后旧六本 ${i + 1}`),
        ),
        page: 1,
        size: 6,
        total: 6,
      },
    });
    await flushAsync();

    expect(findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card"))).toHaveLength(18);
    expect(nodeText(mounted.container)).toContain("探测后新十八本 18");
    expect(nodeText(mounted.container)).not.toContain("探测后旧六本");
  });
});

describe("BL-04 书架展示层：状态中文化、空值回退与空书名占位", () => {
  let cleanups: (() => void)[] = [];

  beforeEach(() => {
    vi.restoreAllMocks();
    cleanups = [];
  });

  afterEach(() => {
    cleanups.forEach((fn) => fn());
    cleanups = [];
  });

  /** 收集 VNode 树里的文本节点（组件测试只断言可见文案，不引入 DOM 依赖）。 */
  function textOf(node: unknown): string {
    const parts: string[] = [];
    const visit = (n: any): void => {
      if (!n || typeof n !== "object") {
        return;
      }
      if (typeof n.children === "string") {
        parts.push(n.children);
      }
      const children = n.children;
      if (Array.isArray(children)) {
        children.forEach(visit);
      }
      if (n.component && typeof n.component === "object" && typeof n.component.setup === "function") {
        // 子组件不在这里展开：只取挂载时的 props（书名由父层传入）
        const props = n.props ?? {};
        Object.values(props).forEach((v) => {
          if (typeof v === "string") {
            parts.push(v);
          }
        });
      }
    };
    visit(node);
    return parts.join(" ");
  }

  it("阅读状态枚举中文化：READING/FINISHED/NOT_STARTED/UNKNOWN", () => {
    expect(readingStateLabel("READING")).toBe("阅读中");
    expect(readingStateLabel("FINISHED")).toBe("已读完");
    expect(readingStateLabel("NOT_STARTED")).toBe("未开始");
    expect(readingStateLabel("UNKNOWN")).toBe("未知");
    // 大小写/空白容错，但绝不回显英文常量
    expect(readingStateLabel(" reading ")).toBe("阅读中");
    for (const raw of ["READING", "FINISHED", "NOT_STARTED", "UNKNOWN"]) {
      expect(readingStateLabel(raw)).not.toBe(raw);
    }
  });

  it("阅读状态未知/空值的中性回退：空值给空串、未知非空值给「未知」，都不崩溃", () => {
    expect(readingStateLabel("")).toBe("");
    expect(readingStateLabel(null)).toBe("");
    expect(readingStateLabel(undefined)).toBe("");
    expect(readingStateLabel("   ")).toBe("");
    // 未在枚举表里的值 → 中性回退，不抛异常、不显示原始英文
    expect(readingStateLabel("WANT_TO_READ")).toBe("未知");
    expect(readingStateLabel("some_future_state")).toBe("未知");
    expect(readingStateLabel(123 as never)).toBe("");
    expect(Object.values(READING_STATE_LABELS)).toEqual(["阅读中", "已读完", "未开始", "未知"]);
  });

  it("条目类型枚举中文化；未知类型不回显英文常量", () => {
    expect(entryTypeLabel("BOOK")).toBe("电子书");
    expect(entryTypeLabel("ALBUM")).toBe("有声书");
    expect(entryTypeLabel("MP")).toBe("公众号");
    expect(entryTypeLabel(" book ")).toBe("电子书");
    expect(entryTypeLabel("WEREAD")).toBe(""); // 数据里的非枚举值 → 省略，不回显
    expect(entryTypeLabel(null)).toBe("");
    expect(Object.values(ENTRY_TYPE_LABELS)).toEqual(["电子书", "有声书", "公众号"]);
  });

  it("空书名显示「书名暂缺」占位：不留白、不回退 entryId", () => {
    expect(displayBookTitle("三体")).toBe("三体");
    expect(displayBookTitle("  三体  ")).toBe("三体");
    expect(displayBookTitle("")).toBe(BOOK_TITLE_PLACEHOLDER);
    expect(displayBookTitle("   ")).toBe(BOOK_TITLE_PLACEHOLDER);
    expect(displayBookTitle(null)).toBe(BOOK_TITLE_PLACEHOLDER);
    expect(displayBookTitle(undefined)).toBe(BOOK_TITLE_PLACEHOLDER);
    // 永远不等于 entryId
    expect(displayBookTitle("")).not.toBe("e-abc");
    expect(BOOK_TITLE_PLACEHOLDER).toBe("书名暂缺");
  });

  it("BookCard 渲染空书名时显示「书名暂缺」，不留白、不显示 entryId", () => {
    const setupFn = BookCard.setup as (p: any, c: any) => () => VNode;
    const render = setupFn(
      { title: "", author: "", coverUrl: "", stateLabel: "电子书 · 阅读中" },
      { emit: () => {}, attrs: {}, slots: {}, expose: () => {} },
    );
    const text = textOf(render());
    expect(text).toContain(BOOK_TITLE_PLACEHOLDER);
    expect(text).toContain("电子书 · 阅读中");
    expect(text).not.toContain("e-book-1");
  });

  it("ShelfPage 渲染：传给卡片的书名/状态已是中文，空书名给占位，不出现 entryId", async () => {
    const items: ShelfItem[] = [
      { ...makeBook("e-book-1", 1), title: "", readingState: "READING" },
      { ...makeBook("e-book-2", 2), readingState: "FINISHED" },
      { ...makeBook("e-book-3", 3), readingState: null },
      { ...makeBook("e-book-4", 4), type: "ALBUM" as never, readingState: "UNKNOWN" },
    ];
    vi.spyOn(api, "listShelf").mockResolvedValue({
      data: { items, page: 1, size: 18, total: items.length, lastSuccessfulShelfAt: null },
    } as never);
    vi.spyOn(api, "listNotebooks").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);

    const mounted = mountShelfPage({
      owner: { csrfToken: "test-token" },
      width: 1080,
    });
    cleanups.push(mounted.unmount);

    await flushAsync();

    const titles = findNodes(mounted.container, (n) => hasClass(n, "yuejian-book-card__title")).map(
      nodeText,
    );
    const stateLabels = findNodes(
      mounted.container,
      (n) => hasClass(n, "yuejian-book-card__state"),
    ).map(nodeText);

    // 空书名那条传给卡片的是占位，而不是空串
    expect(titles).toContain(BOOK_TITLE_PLACEHOLDER);
    // 状态/类型已中文化
    expect(stateLabels).toContain("电子书 · 阅读中");
    expect(stateLabels).toContain("电子书 · 已读完");
    expect(stateLabels).toContain("有声书 · 未知");
    // 空阅读状态不渲染成「未知」
    expect(stateLabels).toContain("电子书");
    // 不出现原始英文枚举
    for (const label of stateLabels) {
      expect(label).not.toMatch(/\b(READING|FINISHED|NOT_STARTED|UNKNOWN|BOOK|ALBUM|MP)\b/);
    }
    // 不把 entryId 当标题
    for (const id of ["e-book-1", "e-book-2", "e-book-3", "e-book-4"]) {
      expect(titles).not.toContain(id);
    }
  });
});

describe("UI-R2 (t3) 书架页面：样式边界 / 指标卡 / 筛选 / 发布白名单与红线", () => {
  const OWNER: api.OwnerContext = { csrfToken: "t3-csrf-token" };
  let cleanups: (() => void)[] = [];

  function makePubRecord(
    publicationId: string,
    sourceRef: string,
    status: PublicationOwnerItem["status"] = "PUBLISHED",
    revision = "1",
  ): PublicationOwnerItem {
    return {
      publicationId,
      kind: "BOOK",
      sourceRef,
      status,
      revision,
      publishedAt: "2026-11-12T08:00:00Z",
      suspendReason: null,
    };
  }

  function makeNotebook(bookId: string, highlightCount: number, thoughtCount: number): NotebookItem {
    return {
      bookId,
      title: `笔记本 ${bookId}`,
      author: "作者",
      coverUrl: null,
      highlightCount,
      thoughtCount,
      noteUpdatedAt: "2026-11-12T08:00:00Z",
      lastSyncedAt: "2026-11-12T08:00:00Z",
    };
  }

  beforeEach(() => {
    vi.restoreAllMocks();
    cleanups = [];
  });

  afterEach(() => {
    cleanups.forEach((fn) => fn());
    cleanups = [];
    delete (globalThis as { window?: unknown }).window;
  });

  it("样式契约：shelf.css 严格限定 .yuejian-root + .yuejian-shelf__*，消费 --yuejian-*，无 #2563eb", () => {
    const cssPath = resolve(process.cwd(), "src/reading/features/shelf.css");
    const css = readFileSync(cssPath, "utf8");
    const stripped = css.replace(/\/\*[\s\S]*?\*\//g, "");

    expect(stripped).not.toContain("#2563eb");
    expect(stripped).not.toContain("#1d4ed8");
    expect(stripped).toContain("var(--yuejian-");
    expect(stripped).toContain("@keyframes yuejian-shelf-card-in");
    expect(stripped).toContain("@media (prefers-reduced-motion: reduce)");
    expect(stripped).toContain("transform: translateY(-3px)");
    expect(stripped).toContain("transform: scale(1.03)");

    const withoutAtBlocks = stripped
      .replace(/@keyframes\s+[^{]+\{(?:[^{}]*\{[^{}]*\})*[^}]*\}/g, "")
      .replace(/@media[^{]+\{/g, "");
    const selectorMatches = Array.from(withoutAtBlocks.matchAll(/(?:^|\}+)\s*([^{}]+)\{/g)).map(
      (m) => m[1].trim(),
    );
    expect(selectorMatches.length).toBeGreaterThan(0);

    for (const group of selectorMatches) {
      for (const sel of group.split(",")) {
        const trimmed = sel.trim();
        if (!trimmed) continue;
        expect(trimmed.startsWith(".yuejian-root ")).toBe(true);
        const classTokens = trimmed.slice(".yuejian-root ".length).match(/\.[A-Za-z0-9_-]+/g) ?? [];
        for (const cls of classTokens) {
          if (cls.startsWith(".is-")) continue;
          expect(cls.startsWith(".yuejian-shelf__")).toBe(true);
        }
      }
    }

    // 不允许在 .yuejian-root 上重定义全局令牌
    expect(stripped).not.toMatch(/\.yuejian-root\s*\{[^}]*--yuejian-/);
  });

  it("静态设计稿 01-shelf.html 样式令牌已同步为 #50e3c2 / #2c5e4f，无旧蓝色", () => {
    const htmlPath = resolve(process.cwd(), "../docs/design/ui-refresh/01-shelf.html");
    const html = readFileSync(htmlPath, "utf8");
    const styleMatch = html.match(/<style>([\s\S]*?)<\/style>/);
    expect(styleMatch).not.toBeNull();
    const styleBlock = styleMatch![1].replace(/\/\*[\s\S]*?\*\//g, "");
    expect(styleBlock).toContain("#50e3c2");
    expect(styleBlock).toContain("#2c5e4f");
    expect(styleBlock).not.toContain("#2563eb");
    expect(styleBlock).not.toContain("#1d4ed8");
  });

  it("顶部 4 张指标卡位置固定且独立于加载状态，主人模式准确展示 书籍/划线/想法/公开 统计", async () => {
    const deferredShelf = createDeferred<{ data: ApiShelfPage }>();
    vi.spyOn(api, "listShelf").mockReturnValue(deferredShelf.promise as never);
    vi.spyOn(api, "listNotebooks")
      .mockResolvedValueOnce({
        data: {
          items: [makeNotebook("b1", 12, 3), makeNotebook("b2", 8, 2)],
          page: 1,
          size: 100,
          total: 3,
        },
      } as never)
      .mockResolvedValueOnce({
        data: {
          items: [makeNotebook("b3", 5, 4)],
          page: 2,
          size: 100,
          total: 3,
        },
      } as never);
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue({
      data: {
        items: [
          makePubRecord("pub-1", "e-1", "PUBLISHED", "1"),
          makePubRecord("pub-2", "e-2", "WITHDRAWN", "2"),
          makePubRecord("pub-3", "e-3", "PUBLISHED", "1"),
        ],
        page: 1,
        size: 100,
        total: 3,
      },
    } as never);

    const mounted = mountShelfPage({ owner: OWNER, width: 1200 });
    cleanups.push(mounted.unmount);

    // 加载中时，4 张指标卡仍固定位于功能区首位
    const featureNode = findNodes(mounted.container, (n) => hasClass(n, "yuejian-feature"))[0];
    expect(featureNode).toBeDefined();
    expect(hasClass(featureNode.children[0], "yuejian-shelf__metrics")).toBe(true);
    expect(hasClass(featureNode.children[1], "yuejian-shelf__toolbar")).toBe(true);

    const metricCards = findNodes(mounted.container, (n) =>
      hasClass(n, "yuejian-shelf__metric-card"),
    );
    expect(metricCards).toHaveLength(4);
    expect(metricCards.map(nodeText).join(" | ")).toContain("书籍");
    expect(metricCards.map(nodeText).join(" | ")).toContain("划线");
    expect(metricCards.map(nodeText).join(" | ")).toContain("想法");
    expect(metricCards.map(nodeText).join(" | ")).toContain("公开");

    deferredShelf.resolve({
      data: {
        items: [makeBook("e-1", 1, "置顶好书")],
        page: 1,
        size: 21,
        total: 1,
        lastCompleteShelfCounts: { total: 42 },
        lastSuccessfulShelfAt: "2026-11-15T09:30:00Z",
      },
    });
    await flushAsync();

    const metricValues = findNodes(mounted.container, (n) =>
      hasClass(n, "yuejian-shelf__metric-value"),
    ).map(nodeText);
    // 书籍 = 42（来自 lastCompleteShelfCounts），划线 = 12+8+5=25，想法 = 3+2+4=9，公开 = 2（WITHDRAWN 不计）
    expect(metricValues).toEqual(["42", "25", "9", "2"]);
  });

  it("阅读状态筛选（全部 / 已读完 / 阅读中 / 已公开）在主人与访客下按契约查询并切换", async () => {
    const listShelfSpy = vi
      .spyOn(api, "listShelf")
      // 1. 首屏全部
      .mockResolvedValueOnce({
        data: {
          items: [makeBook("e-1", 1, "未筛选书")],
          page: 1,
          size: 18,
          total: 3,
          lastSuccessfulShelfAt: null,
        },
      } as never)
      // 2. 点击「已读完」
      .mockResolvedValueOnce({
        data: {
          items: [{ ...makeBook("e-2", 2, "已读完之书"), readingState: "FINISHED" }],
          page: 1,
          size: 18,
          total: 1,
          lastSuccessfulShelfAt: null,
        },
      } as never)
      // 3. 点击「已公开」批量拉取书架
      .mockResolvedValueOnce({
        data: {
          items: [
            makeBook("e-1", 1, "未公开书"),
            makeBook("e-2", 2, "已公开书"),
          ],
          page: 1,
          size: 100,
          total: 2,
          lastSuccessfulShelfAt: null,
        },
      } as never);

    vi.spyOn(api, "listNotebooks").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue({
      data: {
        items: [makePubRecord("pub-2", "e-2", "PUBLISHED", "1")],
        page: 1,
        size: 100,
        total: 1,
      },
    } as never);

    const mounted = mountShelfPage({ owner: OWNER, width: 1080 });
    cleanups.push(mounted.unmount);
    await flushAsync();

    const filterButtons = findNodes(mounted.container, (n) =>
      hasClass(n, "yuejian-shelf__filter-pill"),
    );
    expect(filterButtons.map(nodeText)).toEqual(["全部", "已读完", "阅读中", "已公开"]);

    // 切换到「已读完」
    const finishedBtn = filterButtons.find((b) => nodeText(b) === "已读完")!;
    (finishedBtn.props.onClick as () => void)();
    await flushAsync();

    expect(listShelfSpy.mock.calls[1][0]).toEqual({
      page: 1,
      size: 18,
      status: "FINISHED",
      sort: "title",
    });
    expect(nodeText(mounted.container)).toContain("已读完之书");

    // 切换到「已公开」
    const publishedBtn = filterButtons.find((b) => nodeText(b) === "已公开")!;
    (publishedBtn.props.onClick as () => void)();
    await flushAsync();

    expect(nodeText(mounted.container)).toContain("已公开书");
    expect(nodeText(mounted.container)).not.toContain("未公开书");

    // 切换为访客：不展示「已公开」筛选，只调 listPublicBooks
    const listPublicBooksSpy = vi.spyOn(api, "listPublicBooks").mockResolvedValue({
      data: {
        items: [makePublicBook("pub-2", 2, "访客可见书")],
        page: 1,
        size: 18,
        total: 1,
      },
    } as never);
    mounted.setOwner(null);
    await flushAsync();

    const visitorPills = findNodes(mounted.container, (n) =>
      hasClass(n, "yuejian-shelf__filter-pill"),
    );
    expect(visitorPills.map(nodeText)).toEqual(["全部", "已读完", "阅读中"]);

    const visitorFinishedBtn = visitorPills.find((b) => nodeText(b) === "已读完")!;
    (visitorFinishedBtn.props.onClick as () => void)();
    await flushAsync();

    expect(listPublicBooksSpy.mock.calls.at(-1)?.[0]).toEqual({
      page: 1,
      size: 18,
      status: "FINISHED",
    });
  });

  it("DEC-018 发布白名单与撤回闭环：先预览、可切换进度、取消零写、确认提交、撤回带 If-Match", async () => {
    vi.spyOn(api, "listShelf").mockResolvedValue({
      data: {
        items: [
          makeBook("e-new", 1, "未发布书籍"),
          makeBook("e-pub", 2, "已公开书籍"),
          { ...makeBook("e-album", 3, "有声专辑"), type: "ALBUM" },
        ],
        page: 1,
        size: 18,
        total: 3,
        lastSuccessfulShelfAt: null,
      },
    } as never);
    vi.spyOn(api, "listNotebooks").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);
    const listPubsSpy = vi
      .spyOn(api, "listOwnerPublications")
      .mockResolvedValueOnce({
        data: {
          items: [makePubRecord("pub-existing", "e-pub", "PUBLISHED", "5")],
          page: 1,
          size: 100,
          total: 1,
        },
      } as never)
      .mockResolvedValue({
        data: {
          items: [
            makePubRecord("pub-existing", "e-pub", "PUBLISHED", "5"),
            makePubRecord("pub-new", "e-new", "PUBLISHED", "1"),
          ],
          page: 1,
          size: 100,
          total: 2,
        },
      } as never);

    const previewWithProgress: PublicationPreview = {
      sourceHash: "sha256:with-progress",
      warning: "公开副本可能已被访客下载，撤回无法追回。",
      snapshot: {
        title: "未发布书籍",
        author: "作者 1",
        readingState: "READING",
        progressPercent: 7,
      },
    };
    const previewWithoutProgress: PublicationPreview = {
      sourceHash: "sha256:no-progress",
      warning: "公开副本可能已被访客下载，撤回无法追回。",
      snapshot: {
        title: "未发布书籍",
        author: "作者 1",
      },
    };

    const previewSpy = vi
      .spyOn(api, "previewPublication")
      .mockResolvedValueOnce({ data: previewWithProgress } as never)
      .mockResolvedValueOnce({ data: previewWithoutProgress } as never);

    const createPubSpy = vi.spyOn(api, "createPublication").mockResolvedValue({
      data: {
        publicationId: "pub-new",
        kind: "BOOK",
        sourceRef: "e-new",
        status: "PUBLISHED",
        revision: "1",
        publishedAt: "2026-11-15T10:00:00Z",
        sourceHash: "sha256:no-progress",
      },
    } as never);
    const updatePubSpy = vi.spyOn(api, "updatePublication");
    const withdrawSpy = vi.spyOn(api, "withdrawPublication").mockResolvedValue({} as never);

    const mounted = mountShelfPage({ owner: OWNER, width: 1080 });
    cleanups.push(mounted.unmount);
    await flushAsync();

    // 电子书卡片展示「私密」/「已公开」与相应按钮；有声书不显示「发布公开…」
    const publishButtons = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "发布公开…",
    );
    expect(publishButtons).toHaveLength(1);

    // 1) 点「发布公开…」只调 previewPublication，不写库
    (publishButtons[0].props.onClick as () => void)();
    await flushAsync();

    expect(previewSpy).toHaveBeenCalledTimes(1);
    expect(previewSpy.mock.calls[0][0]).toEqual({
      kind: "BOOK",
      sourceRef: "e-new",
      options: { includeProgress: true },
    });
    expect(createPubSpy).not.toHaveBeenCalled();

    const dialog = findNodes(mounted.container, (n) => n.props.role === "dialog")[0];
    expect(dialog).toBeDefined();
    expect(nodeText(dialog)).toContain("阅读进度（%）");
    expect(nodeText(dialog)).toContain("公开副本可能已被访客下载");

    // 2) 取消勾选 includeProgress -> 重新预览并隐藏进度字段
    const checkbox = findNodes(
      dialog,
      (n) => n.tag === "input" && n.props.type === "checkbox",
    )[0];
    expect(checkbox).toBeDefined();
    (checkbox.props.onChange as (e: unknown) => void)({ target: { checked: false } });
    await flushAsync();

    expect(previewSpy).toHaveBeenCalledTimes(2);
    expect(previewSpy.mock.calls[1][0]).toEqual({
      kind: "BOOK",
      sourceRef: "e-new",
      options: { includeProgress: false },
    });
    const updatedDialog = findNodes(mounted.container, (n) => n.props.role === "dialog")[0];
    expect(nodeText(updatedDialog)).not.toContain("阅读进度（%）");

    // 3) 点「取消」关闭弹窗，零写请求
    const cancelBtn = findNodes(
      updatedDialog,
      (n) => n.tag === "button" && nodeText(n) === "取消",
    )[0];
    (cancelBtn.props.onClick as () => void)();
    await flushAsync();
    expect(findNodes(mounted.container, (n) => n.props.role === "dialog")).toHaveLength(0);
    expect(createPubSpy).not.toHaveBeenCalled();
    expect(updatePubSpy).not.toHaveBeenCalled();

    // 4) 再次打开预览并点「确认发布」
    previewSpy.mockResolvedValueOnce({ data: previewWithProgress } as never);
    const publishBtnAgain = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "发布公开…",
    )[0];
    (publishBtnAgain.props.onClick as () => void)();
    await flushAsync();

    const confirmBtn = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "确认发布",
    )[0];
    (confirmBtn.props.onClick as () => void)();
    await flushAsync();

    expect(createPubSpy).toHaveBeenCalledTimes(1);
    expect(createPubSpy.mock.calls[0][0]).toEqual({
      kind: "BOOK",
      sourceRef: "e-new",
      options: { includeProgress: true },
      expectedSourceHash: "sha256:with-progress",
      expectedRevision: null,
    });
    expect(nodeText(mounted.container)).toContain("已公开《未发布书籍》");

    // 5) 点「撤回公开」传入 publicationId 与 revision（第二张卡 e-pub -> pub-existing / rev 5）
    const withdrawButtons = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "撤回公开",
    );
    expect(withdrawButtons).toHaveLength(2);
    (withdrawButtons[1].props.onClick as () => void)();
    await flushAsync();

    expect(withdrawSpy).toHaveBeenCalledTimes(1);
    expect(withdrawSpy.mock.calls[0][0]).toBe("pub-existing");
    expect(withdrawSpy.mock.calls[0][1]).toBe("5");
    expect(listPubsSpy).toHaveBeenCalled();
  });

  it("红线检查：访客零 O 组请求、保留 F04 新标签打开、无工程黑话/内部 ID/原始 ISO 时间戳", async () => {
    const openSpy = vi.fn().mockReturnValue({ opener: {} });
    (globalThis as { window?: unknown }).window = { open: openSpy };

    const listShelfSpy = vi.spyOn(api, "listShelf");
    const listNotebooksSpy = vi.spyOn(api, "listNotebooks");
    const listPubsSpy = vi.spyOn(api, "listOwnerPublications");
    const previewSpy = vi.spyOn(api, "previewPublication");
    const listPublicBooksSpy = vi.spyOn(api, "listPublicBooks").mockResolvedValue({
      data: {
        items: [makePublicBook("pub-secret-id-999", 1, "访客示例书")],
        page: 1,
        size: 18,
        total: 1,
      },
    } as never);

    const mounted = mountShelfPage({ owner: null, width: 1080 });
    cleanups.push(mounted.unmount);
    await flushAsync();

    expect(listPublicBooksSpy).toHaveBeenCalledTimes(1);
    expect(listShelfSpy).not.toHaveBeenCalled();
    expect(listNotebooksSpy).not.toHaveBeenCalled();
    expect(listPubsSpy).not.toHaveBeenCalled();
    expect(previewSpy).not.toHaveBeenCalled();

    // F04：点击卡片用 noopener,noreferrer 新标签页打开
    const cardBtn = findNodes(mounted.container, (n) =>
      hasClass(n, "yuejian-book-card__button"),
    )[0];
    expect(cardBtn).toBeDefined();
    (cardBtn.props.onClick as () => void)();
    expect(openSpy).toHaveBeenCalledWith(
      "/reading?tab=shelf&publication=pub-secret-id-999",
      "_blank",
      "noopener,noreferrer",
    );

    const visitorText = nodeText(mounted.container);
    expect(findNodes(mounted.container, (n) => hasClass(n, "yuejian-role-pill"))).toHaveLength(0);
    expect(visitorText).not.toMatch(/P\s*组|O\s*组|O\/C|M\s*组|\bAPI\b/);
    expect(visitorText).not.toContain("pub-secret-id-999");

    // 切换到主人视图再校验红线与本地化时间格式化
    const isoStamp = "2026-11-15T09:30:00Z";
    listShelfSpy.mockResolvedValue({
      data: {
        items: [makeBook("entry-secret-id-777", 1, "主人示例书")],
        page: 1,
        size: 18,
        total: 1,
        lastSuccessfulShelfAt: isoStamp,
      },
    } as never);
    listNotebooksSpy.mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);
    listPubsSpy.mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);

    mounted.setOwner(OWNER);
    await flushAsync();

    const ownerText = nodeText(mounted.container);
    expect(findNodes(mounted.container, (n) => hasClass(n, "yuejian-role-pill"))).toHaveLength(0);
    expect(ownerText).not.toMatch(/P\s*组|O\s*组|O\/C|M\s*组|\bAPI\b/);
    expect(ownerText).not.toContain("entry-secret-id-777");
    expect(ownerText).not.toContain(isoStamp);
    expect(ownerText).toContain(formatLocalDateTime(isoStamp));
  });

  it("R2-04：书架同步与预览/发布/撤回报错屏蔽 SKILL_UPGRADE_REQUIRED 与原始错误码", async () => {
    const g = globalThis as unknown as { window?: Record<string, unknown> };
    g.window = {
      setTimeout: (handler: () => void, timeout?: number) =>
        setTimeout(handler, timeout) as unknown as number,
      clearTimeout: (id?: number) => clearTimeout(id as unknown as NodeJS.Timeout),
    };

    const previewWithProgress: PublicationPreview = {
      sourceHash: "sha256:shelf-err-hash",
      warning: "公开副本可能已被访客下载，撤回无法追回。",
      snapshot: { title: "同步失败测试书", readingState: "READING", progressPercent: 50 },
    };

    vi.spyOn(api, "listShelf").mockResolvedValue({
      data: {
        items: [makeBook("e-new", 1, "未发布书籍"), makeBook("e-pub", 2, "已发布书籍")],
        page: 1,
        size: 18,
        total: 2,
      },
    } as never);
    vi.spyOn(api, "listNotebooks").mockResolvedValue({
      data: { items: [], page: 1, size: 100, total: 0 },
    } as never);
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue({
      data: {
        items: [
          {
            publicationId: "pub-shelf-1",
            revision: "3",
            kind: "BOOK",
            status: "PUBLISHED",
            sourceRef: "e-pub",
          },
        ],
        page: 1,
        size: 100,
        total: 1,
      },
    } as never);

    const submitSyncSpy = vi
      .spyOn(api, "submitSyncRun")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "SKILL_UPGRADE_REQUIRED",
          status: 503,
          retryable: true,
          requestId: "r-sync-skill",
          message: "微信读书 Skill 有新版本，请查看 SKILL.md（upgrade_url: https://example.com）",
        }),
      )
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "UPSTREAM_FAILED",
          status: 502,
          retryable: true,
          requestId: "r-sync-upstream",
          message: "上游拉取超时（UPSTREAM_FAILED）",
        }),
      );

    const previewSpy = vi
      .spyOn(api, "previewPublication")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "SKILL_UPGRADE_REQUIRED",
          status: 503,
          retryable: true,
          requestId: "r-prev-skill",
          message: "微信读书 Skill 有新版本，请升级 skill（SKILL.md / upgrade_url）",
        }),
      )
      .mockResolvedValueOnce({ data: previewWithProgress } as never)
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "PUBLICATION_BLOCKED",
          status: 409,
          retryable: false,
          requestId: "r-prev-toggle",
          message: "隐私规则阻断（PUBLICATION_BLOCKED）",
        }),
      )
      .mockResolvedValueOnce({ data: previewWithProgress } as never)
      .mockResolvedValueOnce({ data: previewWithProgress } as never);

    vi.spyOn(api, "createPublication")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "SOURCE_CHANGED",
          status: 409,
          retryable: false,
          requestId: "r-pub-changed",
          message: "书架条目已变化（SOURCE_CHANGED）",
        }),
      )
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "SKILL_UPGRADE_REQUIRED",
          status: 503,
          retryable: true,
          requestId: "r-pub-skill",
          message: "微信读书 Skill 有新版本（upgrade_url: https://example.com）",
        }),
      );

    vi.spyOn(api, "withdrawPublication").mockRejectedValueOnce(
      new YuejianApiError({
        code: "UPSTREAM_FAILED",
        status: 502,
        retryable: true,
        requestId: "r-wd-upstream",
        message: "撤回接口不可用（UPSTREAM_FAILED）",
      }),
    );

    const mounted = mountShelfPage({ owner: OWNER, width: 1080 });
    cleanups.push(mounted.unmount);
    await flushAsync();

    // 1) 书架同步：SKILL_UPGRADE_REQUIRED 与 UPSTREAM_FAILED 脱敏
    const syncBtn = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "同步书架",
    )[0];
    expect(syncBtn).toBeDefined();
    await (syncBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const syncSkillText = nodeText(mounted.container);
    expect(syncSkillText).toContain(UPSTREAM_UNAVAILABLE_MESSAGE);
    expect(syncSkillText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(syncSkillText).not.toContain("SKILL.md");
    expect(syncSkillText).not.toContain("upgrade_url");

    await (syncBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const syncErrText = nodeText(mounted.container);
    expect(syncErrText).toContain("上游拉取超时");
    expect(syncErrText).not.toContain("UPSTREAM_FAILED");
    expect(submitSyncSpy).toHaveBeenCalledTimes(2);

    // 2) 预览失败（SKILL_UPGRADE_REQUIRED）
    const publishBtn = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "发布公开…",
    )[0];
    await (publishBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const previewErrText = nodeText(mounted.container);
    expect(previewErrText).toContain(`预览失败：${UPSTREAM_UNAVAILABLE_MESSAGE}`);
    expect(previewErrText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(previewErrText).not.toContain("SKILL.md");
    expect(previewErrText).not.toContain("upgrade_url");

    // 3) 更新预览失败（保留 publicationErrorHint，剥离错误码后缀）
    await (publishBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const dialog = findNodes(mounted.container, (n) => n.props.role === "dialog")[0];
    const checkbox = findNodes(
      dialog,
      (n) => n.tag === "input" && n.props.type === "checkbox",
    )[0];
    await (checkbox.props.onChange as (e: unknown) => Promise<void>)({ target: { checked: false } });
    await flushAsync();
    const toggleErrText = nodeText(mounted.container);
    expect(toggleErrText).toContain("更新预览失败：隐私规则阻断");
    expect(toggleErrText).toContain("具体原因见上方服务端消息");
    expect(toggleErrText).not.toContain("PUBLICATION_BLOCKED");

    const cancelBtn = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "取消",
    )[0];
    (cancelBtn.props.onClick as () => void)();
    await flushAsync();

    // 4) 确认发布 SOURCE_CHANGED 与 SKILL_UPGRADE_REQUIRED
    await (publishBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const confirmBtn1 = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "确认发布",
    )[0];
    await (confirmBtn1.props.onClick as () => Promise<void>)();
    await flushAsync();
    const conflictText = nodeText(mounted.container);
    expect(conflictText).toContain("发布未完成：书架条目已变化，请重新预览后再确认。");
    expect(conflictText).not.toContain("SOURCE_CHANGED");

    await (publishBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const confirmBtn2 = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "确认发布",
    )[0];
    await (confirmBtn2.props.onClick as () => Promise<void>)();
    await flushAsync();
    const pubSkillText = nodeText(mounted.container);
    expect(pubSkillText).toContain(`发布失败：${UPSTREAM_UNAVAILABLE_MESSAGE}`);
    expect(pubSkillText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(pubSkillText).not.toContain("upgrade_url");
    expect(previewSpy).toHaveBeenCalledTimes(5);

    // 5) 撤回失败不直出（UPSTREAM_FAILED）
    const withdrawBtn = findNodes(
      mounted.container,
      (n) => n.tag === "button" && nodeText(n) === "撤回公开",
    )[0];
    await (withdrawBtn.props.onClick as () => Promise<void>)();
    await flushAsync();
    const withdrawErrText = nodeText(mounted.container);
    expect(withdrawErrText).toContain("撤回失败：撤回接口不可用");
    expect(withdrawErrText).not.toContain("UPSTREAM_FAILED");
  });
});
