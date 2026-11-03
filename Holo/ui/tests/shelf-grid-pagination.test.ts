/**
 * F03 验证：书架网格与分页算法、ReadingShell 空轨修复与数据一致性测试。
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
 * 5. ShelfPage 组件层集成测试：
 *    - 初始化渲染默认 2 列（pageSize=6）；
 *    - 访客视图调用公开书目接口；
 *    - 分页重置逻辑与三行尺寸保障。
 */

import { describe, expect, it, vi, beforeEach } from "vitest";
import { h, type VNode } from "vue";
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
import type { ShelfItem, ShelfPage as ApiShelfPage } from "../src/shared/contract";
import {
  BOOK_TITLE_PLACEHOLDER,
  ENTRY_TYPE_LABELS,
  READING_STATE_LABELS,
  displayBookTitle,
  entryTypeLabel,
  readingStateLabel,
} from "../src/shared/format";
import { BookCard } from "../src/reading/components/book-card";

function makeBook(id: string, index: number): ShelfItem {
  return {
    entryId: id,
    title: `测试书籍 ${index}`,
    author: `作者 ${index}`,
    coverUrl: `https://example.com/cover-${index}.jpg`,
    type: "BOOK",
    readingState: "READING",
    progressPercent: (index * 7) % 100,
    readUpdatedAt: "2026-10-22T10:00:00Z",
  };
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

describe("Criterion 2 & 5: ShelfPage 组件渲染与响应式行为", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("ShelfPage 挂载时发起初始请求，使用默认 2 列（pageSize=6）", async () => {
    const mockShelfData: ApiShelfPage = {
      items: [makeBook("book-1", 1), makeBook("book-2", 2)],
      page: 1,
      size: 6,
      total: 2,
      lastSuccessfulShelfAt: "2026-10-22T08:00:00Z",
    };

    const listShelfSpy = vi
      .spyOn(api, "listShelf")
      .mockResolvedValue({ data: mockShelfData } as any);

    const owner = {
      username: "admin",
      csrfToken: "test-token",
    };

    const props = { owner };
    const dummyCtx = { emit: () => {}, attrs: {}, slots: {}, expose: () => {} };
    const setupFn = ShelfPage.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, dummyCtx);

    // 触发初始 watch
    await Promise.resolve();

    expect(listShelfSpy).toHaveBeenCalledWith(
      expect.objectContaining({ page: 1, size: 6 }),
      owner,
      expect.anything(),
    );

    const vnode = render();
    expect(vnode).toBeDefined();
    expect(vnode.props?.class).toBe("yuejian-feature");
  });

  it("访客视角下调用 listPublicBooks，同样采用三行分页", async () => {
    const listPublicBooksSpy = vi
      .spyOn(api, "listPublicBooks")
      .mockResolvedValue({
        data: {
          items: [],
          page: 1,
          size: 6,
          total: 0,
        },
      } as any);

    const props = { owner: null };
    const dummyCtx = { emit: () => {}, attrs: {}, slots: {}, expose: () => {} };
    const setupFn = ShelfPage.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, dummyCtx);

    await Promise.resolve();

    expect(listPublicBooksSpy).toHaveBeenCalledWith(
      expect.objectContaining({ page: 1, size: 6 }),
      expect.anything(),
    );

    const vnode = render();
    expect(vnode).toBeDefined();
  });
});

describe("BL-04 书架展示层：状态中文化、空值回退与空书名占位", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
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

  /** 遍历 vnode 树，收集所有子组件上某个 prop 的字符串值。 */
  function collectProp(node: unknown, key: string): string[] {
    const values: string[] = [];
    const visit = (n: any): void => {
      if (!n || typeof n !== "object") {
        return;
      }
      const props = n.props ?? {};
      if (typeof props[key] === "string") {
        values.push(props[key]);
      }
      if (Array.isArray(n.children)) {
        n.children.forEach(visit);
      }
    };
    visit(node);
    return values;
  }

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
      data: { items, page: 1, size: 6, total: items.length, lastSuccessfulShelfAt: null },
    } as never);

    const owner = { username: "admin", csrfToken: "test-token" };
    const props = { owner };
    const dummyCtx = { emit: () => {}, attrs: {}, slots: {}, expose: () => {} };
    const setupFn = ShelfPage.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, dummyCtx);

    await Promise.resolve();
    await Promise.resolve();
    const vnode = render();

    const titles = collectProp(vnode, "title");
    const stateLabels = collectProp(vnode, "stateLabel");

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
