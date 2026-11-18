/**
 * F07 验证：发现页书籍封面接入与失败回退测试。
 * UX-06 验证：发现页搜索结果改为搜索框正下方下拉浮层（防抖、固定 key 竞态、四态、关闭与卸载清理）。
 *
 * 【测试范围】
 * 1. 协议白名单校验（isHttpUrl）：
 *    - 仅允许 http: 与 https: 绝对 URL；
 *    - 拒绝 null、undefined、空字符串、空白字符串、相对路径；
 *    - 拒绝非法协议（javascript:、data:、ftp:、file:、blob: 等），杜绝 XSS 与本地文件泄露。
 * 2. 发现页封面组件（DiscoverCover）：
 *    - 合法 URL 下渲染 img 标签，具备 loading="lazy" 与 decoding="async"；
 *    - 空值或缺图直接回退到稳定占位（📖），不渲染 img 标签；
 *    - 运行时图片加载失败（触发 onError）安全回退至稳定占位，避免布局塌陷；
 *    - 防死循环重试：同一 URL 失败后保持占位状态，不反复重试；
 *    - 响应式恢复：仅当 coverUrl 发生变化时才重置失败标记并重新尝试加载。
 * 3. 渲染项与业务完整性（renderItem）：
 *    - 推荐与搜索共享同一渲染路径；
 *    - 封面加载成败均不影响书籍标题、作者、评分、在架状态的正常展示；
 *    - 封面失败时不影响已在架书籍的「同步这本书」操作按钮与交互流程；
 *    - 搜索与推荐列表彼此独立，互不阻塞。
 * 4. UX-06 搜索下拉浮层与竞态控制：
 *    - 移除页面底部独立「搜索结果」区域，保留「为你推荐」原位置与行为；
 *    - 300ms 防抖触发搜索；Enter 与「搜索」按钮立即执行并取消待执行防抖，不重复请求；
 *    - 固定请求 key，快速换词取消旧请求，旧响应不覆盖新结果；
 *    - 换词防抖窗口期立即作废在途旧请求，300ms 前旧响应不得写入当前结果；
 *    - 旧词结果尚在时换词重置/隐藏旧结果且分页不以「新词 + 旧 token」请求更多；
 *    - 空关键词清空结果并关闭浮层、不发请求；
 *    - 浮层内四态（加载中 / 无结果 / 失败重试 / 有数据+加载更多+同步按钮）；
 *    - Escape 与外部点击关闭浮层，容器内部点击不误关；
 *    - 卸载时清理防抖计时器、移除 document 监听、取消在途请求。
 * 5. UI-R2（t8）发现页落地补充：
 *    - 浮层开合标记（is-open / is-dropdown-open）、「收起」按钮与清空关键词；
 *    - 关键词高亮（mark 包裹、正则元字符安全、无 innerHTML 注入）；
 *    - 搜索与推荐的加载更多（nextPageToken 追加、终点禁用）；
 *    - 单书同步（BOOK+entryId 提交、中文状态、不直出内部 runId）；
 *    - 读者面向红线（无角色胶囊、无内部 ID / 工程自白 / ISO 直出）；
 *    - discover.css 分层与 06 设计稿色板守护。
 *
 * 注：testNodeText 按真实 DOM textContent 语义拼接（join("")）——关键词高亮把标题拆成
 * 多个文本节点，旧 join(" ") 会在词中间插入空格，造成与真实渲染不符的断言偏差。
 */

import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { createRenderer, h, nextTick, reactive, type VNode } from "vue";
import {
  DiscoverCover,
  isHttpUrl,
  renderItem,
  highlightText,
  DiscoverPage,
} from "../src/reading/features/discover-page";
import type { DiscoveryItem, DiscoveryPageData } from "../src/shared/contract";
import * as api from "../src/shared/api";
import { YuejianApiError } from "../src/shared/http";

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

function findByType(root: unknown, type: string): Record<string, unknown> | undefined {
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

function findAllByClass(root: unknown, className: string): Record<string, unknown>[] {
  const results: Record<string, unknown>[] = [];
  walk(root, (n) => {
    const cls = n.props && (n.props as Record<string, unknown>).class;
    if (typeof cls === "string" && cls.split(" ").includes(className)) {
      results.push(n);
    }
  });
  return results;
}

function findAllByType(root: unknown, type: unknown): Record<string, unknown>[] {
  const results: Record<string, unknown>[] = [];
  walk(root, (n) => {
    if (n.type === type) {
      results.push(n);
    }
  });
  return results;
}

/** vnode 树文本（与 testNodeText 同语义：textContent 拼接，不在词中插空格）。
 * 注意：vnode 的 children 数组里可能直接混着字符串（高亮拆分后的非命中段），
 * 必须按序收集，不能只走对象节点。 */
function vnodeText(root: unknown): string {
  const parts: string[] = [];
  const visit = (node: unknown): void => {
    if (typeof node === "string") {
      parts.push(node);
      return;
    }
    if (!node || typeof node !== "object") {
      return;
    }
    const children = (node as Record<string, unknown>).children;
    if (typeof children === "string") {
      parts.push(children);
    } else if (Array.isArray(children)) {
      children.forEach(visit);
    } else if (children && typeof children === "object") {
      visit(children);
    }
  };
  visit(root);
  return parts.join("").replace(/\s+/g, " ").trim();
}

function makeDiscoveryItem(overrides: Partial<DiscoveryItem> = {}): DiscoveryItem {
  return {
    bookId: "bk-1001",
    title: "三体",
    author: "刘慈欣",
    coverUrl: "https://example.com/santi.jpg",
    ratingPercent: 92,
    inShelf: true,
    entryId: "e-santi-001",
    ...overrides,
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
  contains: (target: unknown) => boolean;
}

function createTestNode(
  kind: TestNode["kind"],
  tagOrText?: string,
): TestNode {
  const node: TestNode = {
    kind,
    tag: kind === "element" ? tagOrText : undefined,
    text: kind !== "element" ? tagOrText ?? "" : undefined,
    props: {},
    children: [],
    parentNode: null,
    contains(target: unknown): boolean {
      if (target === node) {
        return true;
      }
      return node.children.some((child) => child.contains(target));
    },
  };
  return node;
}

function hasTestClass(node: TestNode, className: string): boolean {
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

function findTestNodes(root: TestNode, predicate: (node: TestNode) => boolean): TestNode[] {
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

function testNodeText(node: TestNode): string {
  if (node.kind === "text") {
    return node.text ?? "";
  }
  // 与真实 DOM textContent 一致：相邻文本节点直接拼接（关键词高亮会把标题拆成多段，
  // 旧 join(" ") 会在词中间插入空格，造成断言与真实渲染不符）。
  return node.children.map(testNodeText).join("").replace(/\s+/g, " ").trim();
}

async function flushAsync(rounds = 6): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
}

function createDocumentStub() {
  const listeners = new Map<string, Set<EventListenerOrEventListenerObject>>();
  const addEventListener = vi.fn(
    (type: string, listener: EventListenerOrEventListenerObject) => {
      let set = listeners.get(type);
      if (!set) {
        set = new Set();
        listeners.set(type, set);
      }
      set.add(listener);
    },
  );
  const removeEventListener = vi.fn(
    (type: string, listener: EventListenerOrEventListenerObject) => {
      listeners.get(type)?.delete(listener);
    },
  );
  const dispatch = (type: string, event: Record<string, unknown>) => {
    const registered = Array.from(listeners.get(type) ?? []);
    for (const listener of registered) {
      if (typeof listener === "function") {
        listener(event as unknown as Event);
      } else {
        listener.handleEvent(event as unknown as Event);
      }
    }
  };
  return {
    listeners,
    addEventListener,
    removeEventListener,
    dispatch,
  };
}

function mountDiscoverPage(owner: api.OwnerContext | null) {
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
    createElement: (tag) => createTestNode("element", tag),
    createText: (text) => createTestNode("text", text),
    createComment: (text) => createTestNode("comment", text),
    setText(node, text) {
      node.text = text;
    },
    setElementText(el, text) {
      el.children.forEach((c) => {
        c.parentNode = null;
      });
      el.children = text ? [createTestNode("text", text)] : [];
    },
    parentNode: (node) => node.parentNode,
    nextSibling(node) {
      const parent = node.parentNode;
      if (!parent) return null;
      const idx = parent.children.indexOf(node);
      return idx >= 0 && idx + 1 < parent.children.length ? parent.children[idx + 1] : null;
    },
  });

  const container = createTestNode("element", "div");
  const app = renderer.createApp(DiscoverPage, { owner });
  app.mount(container);

  return {
    container,
    unmount: () => app.unmount(),
  };
}

describe("Criterion 4: 封面 URL 协议安全白名单校验（isHttpUrl）", () => {
  it("合法 http/https 地址通过校验（支持前后空白自动去除）", () => {
    expect(isHttpUrl("http://example.com/cover.jpg")).toBe(true);
    expect(isHttpUrl("https://wfqqreader-1252317822.image.myqcloud.com/cover/1.jpg")).toBe(true);
    expect(isHttpUrl("  https://example.com/cover.jpg  ")).toBe(true);
    expect(isHttpUrl("https://example.com/path?param=1&foo=bar")).toBe(true);
  });

  it("空值、非字符串、空白字符串一律判定为非法", () => {
    expect(isHttpUrl(null)).toBe(false);
    expect(isHttpUrl(undefined)).toBe(false);
    expect(isHttpUrl("")).toBe(false);
    expect(isHttpUrl("   ")).toBe(false);
    expect(isHttpUrl(123 as unknown as string)).toBe(false);
  });

  it("非 http/https 协议一律拦截，防范 XSS 与本地探测", () => {
    expect(isHttpUrl("javascript:alert(1)")).toBe(false);
    expect(isHttpUrl("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA")).toBe(false);
    expect(isHttpUrl("ftp://example.com/book.jpg")).toBe(false);
    expect(isHttpUrl("file:///etc/passwd")).toBe(false);
    expect(isHttpUrl("blob:https://example.com/uuid")).toBe(false);
  });

  it("相对路径与非 URL 格式字符串一律拦截", () => {
    expect(isHttpUrl("/images/book.jpg")).toBe(false);
    expect(isHttpUrl("relative/cover.png")).toBe(false);
    expect(isHttpUrl("not-a-valid-url")).toBe(false);
  });
});

describe("Criterion 1 & 2: DiscoverCover 封面组件渲染与回退防护", () => {
  it("合法 coverUrl 渲染具备懒加载与异步解码属性的 img 标签", () => {
    const props = {
      coverUrl: "https://example.com/valid.jpg",
      title: "三体",
    };
    const setupFn = DiscoverCover.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });
    const vnode = render();

    const img = findByType(vnode, "img");
    expect(img).toBeDefined();
    expect(img!.props?.src).toBe("https://example.com/valid.jpg");
    expect(img!.props?.alt).toBe("《三体》封面");
    expect(img!.props?.loading).toBe("lazy");
    expect(img!.props?.decoding).toBe("async");
    expect(img!.props?.class).toBe("yuejian-discover__cover-image");
  });

  it("空值或缺图直接回退至稳定占位符 📖，绝不渲染 img 标签", () => {
    for (const emptyUrl of [null, undefined, "", "   "]) {
      const props = { coverUrl: emptyUrl, title: "未知书" };
      const setupFn = DiscoverCover.setup as (p: typeof props, ctx: any) => () => VNode;
      const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });
      const vnode = render();

      const img = findByType(vnode, "img");
      expect(img).toBeUndefined();

      const fallback = findByClass(vnode, "yuejian-discover__cover-fallback");
      expect(fallback).toBeDefined();
      expect(fallback!.children).toBe("📖");
    }
  });

  it("非法协议（javascript:/data: 等）直接回退至占位符，不发起网络请求", () => {
    const props = { coverUrl: "javascript:alert('xss')", title: "危险书" };
    const setupFn = DiscoverCover.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });
    const vnode = render();

    expect(findByType(vnode, "img")).toBeUndefined();
    const fallback = findByClass(vnode, "yuejian-discover__cover-fallback");
    expect(fallback).toBeDefined();
    expect(fallback!.children).toBe("📖");
  });

  it("图片加载报错（404/网络失败触发 onError）后优雅切换为占位符", () => {
    const props = { coverUrl: "https://example.com/404.jpg", title: "测试书" };
    const setupFn = DiscoverCover.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });

    // 初始渲染有 img
    const vnode1 = render();
    const img = findByType(vnode1, "img");
    expect(img).toBeDefined();

    // 触发 onError
    const onError = img!.props?.onError as () => void;
    expect(onError).toBeTypeOf("function");
    onError();

    // 重新渲染已转为占位符
    const vnode2 = render();
    expect(findByType(vnode2, "img")).toBeUndefined();
    const fallback = findByClass(vnode2, "yuejian-discover__cover-fallback");
    expect(fallback).toBeDefined();
    expect(fallback!.children).toBe("📖");
  });

  it("防死循环重试：同一 URL 失败后保持占位符状态，只有在 URL 变更时才重置", () => {
    const props = reactive({
      coverUrl: "https://example.com/broken.jpg" as string | null,
      title: "测试书",
    });
    const setupFn = DiscoverCover.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });

    // 1. 初始有 img
    const vnode1 = render();
    const img1 = findByType(vnode1, "img");
    expect(img1).toBeDefined();

    // 2. 模拟加载失败
    (img1!.props?.onError as () => void)();

    // 3. 再次渲染输出占位符，不重新产生 img
    const vnode2 = render();
    expect(findByType(vnode2, "img")).toBeUndefined();
    expect(findByClass(vnode2, "yuejian-discover__cover-fallback")).toBeDefined();

    // 4. 重复渲染同一 URL，仍保持占位符，不反复创建 img
    const vnode3 = render();
    expect(findByType(vnode3, "img")).toBeUndefined();

    // 5. URL 发生变化（换成新书封面）
    props.coverUrl = "https://example.com/new-book.jpg";

    // 6. 重新生成新的 img
    const vnode4 = render();
    const imgNew = findByType(vnode4, "img");
    expect(imgNew).toBeDefined();
    expect(imgNew!.props?.src).toBe("https://example.com/new-book.jpg");
  });
});

describe("Criterion 1 & 3: renderItem 渲染链路与业务操作无损集成", () => {
  it("renderItem 包含封面、标题、作者、推荐值/在架徽章与操作按钮", () => {
    const item = makeDiscoveryItem();
    const mockSyncButton = h("button", { class: "mock-sync" }, "同步这本书");
    const vnode = renderItem(item, [mockSyncButton]) as VNode;

    expect(vnode.props?.class).toContain("yuejian-feature__discover-item");

    // 包含封面子组件
    const coverNode = findByType(vnode, DiscoverCover as any);
    expect(coverNode).toBeDefined();
    expect(coverNode!.props?.coverUrl).toBe(item.coverUrl);
    expect(coverNode!.props?.title).toBe(item.title);

    // 标题与作者（UI-R2：推荐值/在架状态改为徽章，不再混排进 meta 行）
    const titleNode = findByClass(vnode, "yuejian-feature__list-title");
    expect(titleNode).toBeDefined();
    expect(titleNode!.children).toBe("三体");

    const metaNode = findByClass(vnode, "yuejian-feature__list-meta");
    expect(metaNode).toBeDefined();
    expect(metaNode!.children).toContain("刘慈欣");

    const text = vnodeText(vnode);
    expect(text).toContain("推荐值 92%");
    expect(text).toContain("已在书架");
    // 红线：不直出内部 entryId
    expect(text).not.toContain("e-santi-001");

    // 包含同步按钮
    const actionsNode = findByClass(vnode, "yuejian-feature__actions");
    expect(actionsNode).toBeDefined();
    const syncBtn = findByClass(actionsNode, "mock-sync");
    expect(syncBtn).toBeDefined();
  });

  it("封面缺失（coverUrl=null）时不影响书籍文字信息与同步操作展示", () => {
    const item = makeDiscoveryItem({ coverUrl: null, inShelf: true });
    const mockSyncButton = h("button", { class: "mock-sync" }, "同步这本书");
    const vnode = renderItem(item, [mockSyncButton]) as VNode;

    const coverNode = findByType(vnode, DiscoverCover as any);
    expect(coverNode).toBeDefined();
    expect(coverNode!.props?.coverUrl).toBeNull();

    const titleNode = findByClass(vnode, "yuejian-feature__list-title");
    expect(titleNode!.children).toBe("三体");

    const actionsNode = findByClass(vnode, "yuejian-feature__actions");
    expect(actionsNode).toBeDefined();
  });

  it("未在书架的书目不渲染操作栏，但封面与徽章照常展示", () => {
    const item = makeDiscoveryItem({ inShelf: false, entryId: null });
    const vnode = renderItem(item, []) as VNode;

    const coverNode = findByType(vnode, DiscoverCover as any);
    expect(coverNode).toBeDefined();

    const actionsNode = findByClass(vnode, "yuejian-feature__actions");
    expect(actionsNode).toBeUndefined();
    expect(vnodeText(vnode)).toContain("未在书架");
    expect(vnodeText(vnode)).toContain("需先在微信读书加书架后同步");
  });

  it("传入关键词时标题命中段被 mark 包裹；未命中保持单一文本节点", () => {
    const item = makeDiscoveryItem({ title: "三体全集" });
    const highlighted = renderItem(item, [], "三体") as VNode;
    const marks = findAllByClass(highlighted, "yuejian-discover__hl");
    expect(marks.length).toBeGreaterThanOrEqual(1);
    expect(marks[0].children).toBe("三体");
    expect(vnodeText(highlighted)).toContain("三体全集");

    const plain = renderItem(item, [], "不相关词") as VNode;
    const titleNode = findByClass(plain, "yuejian-feature__list-title");
    expect(titleNode!.children).toBe("三体全集");
  });
});

describe("Criterion 3: DiscoverPage 整体加载与推荐/搜索协同", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("DiscoverPage 挂载后推荐列表调用渲染项并展示封面", async () => {
    const mockRecs: DiscoveryPageData = {
      items: [
        makeDiscoveryItem({ bookId: "b1", title: "第一本书", coverUrl: "https://example.com/1.jpg" }),
        makeDiscoveryItem({ bookId: "b2", title: "第二本书（无封面）", coverUrl: null }),
      ],
      nextPageToken: "token-123",
      complete: false,
    };

    vi.spyOn(api, "listRecommendations").mockResolvedValue({ data: mockRecs } as any);

    const owner = { username: "admin", csrfToken: "csrf-val" };
    const props = { owner };
    const setupFn = DiscoverPage.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });

    // 等待推荐数据加载
    await Promise.resolve();
    await Promise.resolve();

    const vnode = render();
    expect(vnode).toBeDefined();

    // 包含搜索输入框与按钮
    const searchInput = findByType(vnode, "input");
    expect(searchInput).toBeDefined();

    // UI-R2：推荐区改为卡片网格，每张卡片包含 DiscoverCover
    const cards = findAllByClass(vnode, "yuejian-discover__card");
    expect(cards.length).toBe(2);
    expect(findAllByType(vnode, DiscoverCover as any).length).toBe(2);
  });
});

describe("UX-06: 发现页搜索下拉浮层、防抖、固定 key 竞态与卸载清理", () => {
  const OWNER: api.OwnerContext = { csrfToken: "test-csrf" };
  let docStub: ReturnType<typeof createDocumentStub>;
  let cleanups: (() => void)[] = [];

  beforeEach(() => {
    vi.restoreAllMocks();
    vi.useFakeTimers();
    docStub = createDocumentStub();
    vi.stubGlobal("document", docStub);
    cleanups = [];
  });

  afterEach(() => {
    cleanups.forEach((fn) => fn());
    cleanups = [];
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("删除页面底部独立「搜索结果」区域，保留「为你推荐」原位置、封面与翻页", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "rec-1", title: "推荐书甲" })],
        nextPageToken: "rec-next",
        complete: false,
      },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const headings = findTestNodes(mounted.container, (n) => n.tag === "h3").map(testNodeText);
    expect(headings).toEqual(["为你推荐"]);
    expect(headings).not.toContain("搜索结果");

    // 初始无关键词时，浮层未渲染，也不存在「还没有搜索」底部独立区块
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);
    expect(testNodeText(mounted.container)).not.toContain("还没有搜索");
    expect(testNodeText(mounted.container)).toContain("推荐书甲");
    expect(testNodeText(mounted.container)).toContain("加载更多推荐");
  });

  it("输入经 300ms 防抖触发搜索，结果在搜索框容器内的下拉浮层展示", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const searchDeferred = createDeferred<{ data: DiscoveryPageData }>();
    const searchSpy = vi
      .spyOn(api, "searchBooks")
      .mockReturnValue(searchDeferred.promise as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];
    expect(input).toBeDefined();

    // 连续输入：前一个定时器应被重置
    (input.props.onInput as (e: unknown) => void)({ target: { value: "三" } });
    vi.advanceTimersByTime(150);
    expect(searchSpy).not.toHaveBeenCalled();

    (input.props.onInput as (e: unknown) => void)({ target: { value: "三体" } });
    vi.advanceTimersByTime(299);
    expect(searchSpy).not.toHaveBeenCalled();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);

    // 满 300ms 触发一次请求
    vi.advanceTimersByTime(1);
    await flushAsync();

    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(searchSpy.mock.calls[0][0]).toBe("三体");

    // 浮层位于搜索容器内且先呈加载态
    const searchBox = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search"),
    )[0];
    expect(searchBox).toBeDefined();
    const dropdownLoading = findTestNodes(searchBox, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    );
    expect(dropdownLoading).toHaveLength(1);
    expect(
      findTestNodes(dropdownLoading[0], (n) => hasTestClass(n, "yuejian-state--loading")),
    ).toHaveLength(1);

    // 解析结果后浮层展示列表项（含封面与同步按钮）
    searchDeferred.resolve({
      data: {
        items: [makeDiscoveryItem({ bookId: "s-1", title: "三体全集", entryId: "e-santi-1", inShelf: true })],
        nextPageToken: "next-tok",
        complete: false,
      },
    });
    await flushAsync();

    const dropdownReady = findTestNodes(searchBox, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdownReady).toBeDefined();
    expect(testNodeText(dropdownReady)).toContain("三体全集");
    expect(testNodeText(dropdownReady)).toContain("同步这本书");
    expect(testNodeText(dropdownReady)).toContain("加载更多结果");
  });

  it("Enter 与「搜索」按钮立即执行并取消待执行防抖，不产生重复请求", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const searchSpy = vi
      .spyOn(api, "searchBooks")
      .mockResolvedValueOnce({
        data: { items: [makeDiscoveryItem({ bookId: "k-1", title: "沙丘" })], nextPageToken: null, complete: true },
      } as any)
      .mockResolvedValueOnce({
        data: { items: [makeDiscoveryItem({ bookId: "k-2", title: "银河帝国" })], nextPageToken: null, complete: true },
      } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];
    const searchBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "搜索",
    )[0];
    expect(searchBtn).toBeDefined();

    // 1) 输入后立即按 Enter
    (input.props.onInput as (e: unknown) => void)({ target: { value: "沙丘" } });
    vi.advanceTimersByTime(100);
    expect(searchSpy).not.toHaveBeenCalled();

    (input.props.onKeyup as (e: unknown) => void)({ key: "Enter" });
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(searchSpy.mock.calls[0][0]).toBe("沙丘");
    const dropdown1 = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdown1).toBeDefined();
    expect(testNodeText(dropdown1)).toContain("沙丘");

    // 原 300ms 到期后不得再发第二次请求
    vi.advanceTimersByTime(500);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(1);

    // 2) 输入后立即点击「搜索」按钮
    (input.props.onInput as (e: unknown) => void)({ target: { value: "银河帝国" } });
    vi.advanceTimersByTime(50);
    (searchBtn.props.onClick as () => void)();
    await flushAsync();

    expect(searchSpy).toHaveBeenCalledTimes(2);
    expect(searchSpy.mock.calls[1][0]).toBe("银河帝国");
    const dropdown2 = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdown2).toBeDefined();
    expect(testNodeText(dropdown2)).toContain("银河帝国");

    vi.advanceTimersByTime(500);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(2);
  });

  it("固定请求 key：快速换词取消旧请求，慢速旧响应不覆盖新结果", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const slowOld = createDeferred<{ data: DiscoveryPageData }>();
    const fastNew = createDeferred<{ data: DiscoveryPageData }>();
    const tokens: Array<{ signal: AbortSignal }> = [];

    const searchSpy = vi.spyOn(api, "searchBooks").mockImplementation((q, _owner, _tokenParam, token) => {
      if (token) tokens.push(token);
      if (q === "旧词") return slowOld.promise as any;
      return fastNew.promise as any;
    });

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];

    // 发「旧词」请求
    (input.props.onInput as (e: unknown) => void)({ target: { value: "旧词" } });
    vi.advanceTimersByTime(300);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(tokens[0].signal.aborted).toBe(false);

    // 快速换词「新词」：固定 key 必须立即 abort 旧请求
    (input.props.onInput as (e: unknown) => void)({ target: { value: "新词" } });
    vi.advanceTimersByTime(300);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(2);
    expect(tokens[0].signal.aborted).toBe(true);
    expect(tokens[1].signal.aborted).toBe(false);

    // 新请求先返回
    fastNew.resolve({
      data: {
        items: [makeDiscoveryItem({ bookId: "new-1", title: "新词命中图书" })],
        nextPageToken: null,
        complete: true,
      },
    });
    await flushAsync();

    // 旧请求即使忽略 abort 后返回，也不得回写覆盖
    slowOld.resolve({
      data: {
        items: [makeDiscoveryItem({ bookId: "old-1", title: "过时旧词图书" })],
        nextPageToken: null,
        complete: true,
      },
    });
    await flushAsync();

    const dropdown = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdown).toBeDefined();
    expect(testNodeText(dropdown)).toContain("新词命中图书");
    expect(testNodeText(dropdown)).not.toContain("过时旧词图书");
  });

  it("换词防抖窗口期：输入新词后、300ms 前返回旧响应不得写入当前结果", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const oldInFlight = createDeferred<{ data: DiscoveryPageData }>();
    const newDeferred = createDeferred<{ data: DiscoveryPageData }>();
    const tokens: Array<{ signal: AbortSignal }> = [];

    const searchSpy = vi.spyOn(api, "searchBooks").mockImplementation((q, _owner, _tokenParam, token) => {
      if (token) tokens.push(token);
      if (q === "旧词") return oldInFlight.promise as any;
      return newDeferred.promise as any;
    });

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];

    // 1) 触发「旧词」请求并在途
    (input.props.onInput as (e: unknown) => void)({ target: { value: "旧词" } });
    vi.advanceTimersByTime(300);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(tokens[0].signal.aborted).toBe(false);

    // 2) 改为输入「新词」，尚未满 300ms：在途旧请求必须立即作废
    (input.props.onInput as (e: unknown) => void)({ target: { value: "新词" } });
    vi.advanceTimersByTime(100);
    await flushAsync();

    expect(tokens[0].signal.aborted).toBe(true);
    expect(searchSpy).toHaveBeenCalledTimes(1);

    // 3) 300ms 到期前旧响应返回：绝不允许写入当前结果或展示在浮层
    oldInFlight.resolve({
      data: {
        items: [makeDiscoveryItem({ bookId: "stale-old", title: "迟到旧词书籍" })],
        nextPageToken: "stale-tok",
        complete: false,
      },
    });
    await flushAsync();

    expect(testNodeText(mounted.container)).not.toContain("迟到旧词书籍");
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);

    // 4) 补足 300ms 后发起「新词」请求并正常渲染
    vi.advanceTimersByTime(200);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(2);
    expect(searchSpy.mock.calls[1][0]).toBe("新词");

    newDeferred.resolve({
      data: {
        items: [makeDiscoveryItem({ bookId: "new-1", title: "新词正式书籍" })],
        nextPageToken: null,
        complete: true,
      },
    });
    await flushAsync();

    const dropdown = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdown).toBeDefined();
    expect(testNodeText(dropdown)).toContain("新词正式书籍");
    expect(testNodeText(dropdown)).not.toContain("迟到旧词书籍");
  });

  it("旧词结果尚在时换词：重置/隐藏旧结果，绝不以「新词 + 旧 token」请求更多", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const searchSpy = vi
      .spyOn(api, "searchBooks")
      .mockResolvedValueOnce({
        data: {
          items: [makeDiscoveryItem({ bookId: "old-p1", title: "旧词第一页书" })],
          nextPageToken: "old-page-2-token",
          complete: false,
        },
      } as any)
      .mockResolvedValueOnce({
        data: {
          items: [makeDiscoveryItem({ bookId: "new-p1", title: "新词首页书" })],
          nextPageToken: null,
          complete: true,
        },
      } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];

    // 1) 「旧词」已有第一页结果及分页 token
    (input.props.onInput as (e: unknown) => void)({ target: { value: "旧词" } });
    vi.advanceTimersByTime(300);
    await flushAsync();

    const dropdownOld = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdownOld).toBeDefined();
    expect(testNodeText(dropdownOld)).toContain("旧词第一页书");
    const oldMoreBtn = findTestNodes(
      dropdownOld,
      (n) => n.tag === "button" && testNodeText(n) === "加载更多结果",
    )[0];
    expect(oldMoreBtn).toBeDefined();

    // 2) 换词为「新词」（300ms 防抖窗口内）：旧结果与「加载更多结果」应立即重置/隐藏
    (input.props.onInput as (e: unknown) => void)({ target: { value: "新词" } });
    vi.advanceTimersByTime(100);
    await flushAsync();

    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);
    expect(testNodeText(mounted.container)).not.toContain("旧词第一页书");

    // 防御性验证：即使旧「加载更多结果」回调被意外触发，也绝不能以「新词 + old-page-2-token」发请求
    (oldMoreBtn.props.onClick as () => void)();
    await flushAsync();
    const mixedCalls = searchSpy.mock.calls.filter(
      (call) => call[0] === "新词" && call[2] === "old-page-2-token",
    );
    expect(mixedCalls).toHaveLength(0);

    // 3) 300ms 到期后应以「新词」且无分页 token 重新搜索第一页
    vi.advanceTimersByTime(200);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(2);
    expect(searchSpy.mock.calls[1][0]).toBe("新词");
    expect(searchSpy.mock.calls[1][2]).toBeUndefined();

    const dropdownNew = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdownNew).toBeDefined();
    expect(testNodeText(dropdownNew)).toContain("新词首页书");
  });

  it("空关键词清空结果并关闭浮层、不发请求，并取消在途请求", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const inFlight = createDeferred<{ data: DiscoveryPageData }>();
    const tokens: Array<{ signal: AbortSignal }> = [];
    const searchSpy = vi.spyOn(api, "searchBooks").mockImplementation((_q, _o, _p, token) => {
      if (token) tokens.push(token);
      return inFlight.promise as any;
    });

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];

    // 先触发一次请求，使其处于加载态
    (input.props.onInput as (e: unknown) => void)({ target: { value: "三体" } });
    vi.advanceTimersByTime(300);
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(1);

    // 清空为空白字符：取消在途请求、关闭浮层、不发新请求
    (input.props.onInput as (e: unknown) => void)({ target: { value: "   " } });
    vi.advanceTimersByTime(500);
    await flushAsync();

    expect(tokens[0].signal.aborted).toBe(true);
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);

    // 即使旧在途请求随后强行 resolve，浮层仍保持关闭
    inFlight.resolve({
      data: {
        items: [makeDiscoveryItem({ bookId: "late-1", title: "迟到书籍" })],
        nextPageToken: null,
        complete: true,
      },
    });
    await flushAsync();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);

    // 空输入按 Enter 或点「搜索」也不发请求
    const searchBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "搜索",
    )[0];
    (input.props.onKeyup as (e: unknown) => void)({ key: "Enter" });
    (searchBtn.props.onClick as () => void)();
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(1);
  });

  it("浮层内呈现空态、失败重试与加载更多（且加载更多沿用固定 key）", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    const moreDeferred = createDeferred<{ data: DiscoveryPageData }>();
    const tokens: Array<{ signal: AbortSignal }> = [];

    const searchSpy = vi
      .spyOn(api, "searchBooks")
      .mockImplementationOnce(async (_q, _o, _p, token) => {
        if (token) tokens.push(token);
        return { data: { items: [], nextPageToken: null, complete: true } } as any;
      })
      .mockImplementationOnce(async (_q, _o, _p, token) => {
        if (token) tokens.push(token);
        throw new YuejianApiError({
          code: "UPSTREAM_FAILED",
          status: 502,
          retryable: true,
          requestId: "req-1",
          message: "上游暂时不可用",
        });
      })
      .mockImplementationOnce(async (_q, _o, _p, token) => {
        if (token) tokens.push(token);
        return {
          data: {
            items: [makeDiscoveryItem({ bookId: "p1", title: "第一页书" })],
            nextPageToken: "page-2-token",
            complete: false,
          },
        } as any;
      })
      .mockImplementationOnce((_q, _o, _p, token) => {
        if (token) tokens.push(token);
        return moreDeferred.promise as any;
      })
      .mockImplementationOnce(async (_q, _o, _p, token) => {
        if (token) tokens.push(token);
        return {
          data: {
            items: [makeDiscoveryItem({ bookId: "q2", title: "换词后新书" })],
            nextPageToken: null,
            complete: true,
          },
        } as any;
      });

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];

    // 1) 无结果空态在浮层内
    (input.props.onInput as (e: unknown) => void)({ target: { value: "不存在的书" } });
    vi.advanceTimersByTime(300);
    await flushAsync();

    let dropdown = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdown).toBeDefined();
    expect(findTestNodes(dropdown, (n) => hasTestClass(n, "yuejian-state--empty"))).toHaveLength(1);

    // 2) 失败态在浮层内
    (input.props.onInput as (e: unknown) => void)({ target: { value: "故障词" } });
    vi.advanceTimersByTime(300);
    await flushAsync();

    dropdown = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(findTestNodes(dropdown, (n) => hasTestClass(n, "yuejian-state--error"))).toHaveLength(1);
    expect(testNodeText(dropdown)).toContain("上游暂时不可用");

    // 3) 点击浮层内「重试」按钮恢复为第一页数据
    const retryBtn = findTestNodes(
      dropdown,
      (n) => n.tag === "button" && testNodeText(n) === "重试",
    )[0];
    expect(retryBtn).toBeDefined();
    (retryBtn.props.onClick as () => void)();
    await flushAsync();

    dropdown = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(testNodeText(dropdown)).toContain("第一页书");

    // 4) 点击浮层内「加载更多结果」触发加载更多（在途），随后快速换词必须 abort 该加载更多请求
    const moreBtn = findTestNodes(
      dropdown,
      (n) => n.tag === "button" && testNodeText(n) === "加载更多结果",
    )[0];
    expect(moreBtn).toBeDefined();
    (moreBtn.props.onClick as () => void)();
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(4);
    expect(searchSpy.mock.calls[3][2]).toBe("page-2-token");
    expect(tokens[3].signal.aborted).toBe(false);

    // 加载更多未返回时换新词，固定 key 取消加载更多旧请求
    (input.props.onInput as (e: unknown) => void)({ target: { value: "全新词" } });
    vi.advanceTimersByTime(300);
    await flushAsync();

    expect(tokens[3].signal.aborted).toBe(true);
    expect(searchSpy).toHaveBeenCalledTimes(5);
    dropdown = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(testNodeText(dropdown)).toContain("换词后新书");
    expect(testNodeText(dropdown)).not.toContain("第一页书");
  });

  it("Escape 与外部点击关闭浮层；容器内点击不误关", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
    vi.spyOn(api, "searchBooks").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "d1", title: "测试关闭图书" })],
        nextPageToken: null,
        complete: true,
      },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];
    const searchBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "搜索",
    )[0];

    // 触发搜索打开浮层
    (input.props.onInput as (e: unknown) => void)({ target: { value: "测试" } });
    (searchBtn.props.onClick as () => void)();
    await flushAsync();

    const dropdownNode = findTestNodes(mounted.container, (n) =>
      hasTestClass(n, "yuejian-feature__search-dropdown"),
    )[0];
    expect(dropdownNode).toBeDefined();

    // 容器内部点击（例如浮层内或输入框）：不关闭
    docStub.dispatch("pointerdown", { target: dropdownNode });
    await flushAsync();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(1);

    // 外部点击（例如推荐区标题或文档空白处）：关闭
    const outsideNode = createTestNode("element", "div");
    docStub.dispatch("pointerdown", { target: outsideNode });
    await flushAsync();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);

    // 再次点「搜索」重新打开，然后按 Escape 关闭
    (searchBtn.props.onClick as () => void)();
    await flushAsync();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(1);

    docStub.dispatch("keydown", { key: "a" });
    await flushAsync();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(1);

    docStub.dispatch("keydown", { key: "Escape" });
    await flushAsync();
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown")),
    ).toHaveLength(0);
  });

  it("卸载时清理防抖计时器、移除 document 事件监听并取消在途请求", async () => {
    const recDeferred = createDeferred<{ data: DiscoveryPageData }>();
    const recTokens: Array<{ signal: AbortSignal }> = [];
    vi.spyOn(api, "listRecommendations").mockImplementation((_o, _p, token) => {
      if (token) recTokens.push(token);
      return recDeferred.promise as any;
    });
    const searchSpy = vi.spyOn(api, "searchBooks").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    await flushAsync();

    // 确认已注册 document 监听
    expect(docStub.addEventListener).toHaveBeenCalled();
    const addedEvents = docStub.addEventListener.mock.calls.map((c) => c[0]);
    expect(addedEvents).toContain("keydown");
    expect(addedEvents).toContain("pointerdown");

    // 启动未到期的 300ms 防抖
    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];
    (input.props.onInput as (e: unknown) => void)({ target: { value: "未发出词" } });
    expect(recTokens[0].signal.aborted).toBe(false);

    // 卸载组件
    mounted.unmount();

    // 1) 移除监听
    const removedEvents = docStub.removeEventListener.mock.calls.map((c) => c[0]);
    expect(removedEvents).toContain("keydown");
    expect(removedEvents).toContain("pointerdown");
    expect(docStub.listeners.get("keydown")?.size ?? 0).toBe(0);
    expect(docStub.listeners.get("pointerdown")?.size ?? 0).toBe(0);

    // 2) 取消在途请求
    expect(recTokens[0].signal.aborted).toBe(true);

    // 3) 清理防抖计时器：推进时间后不再发 searchBooks
    vi.advanceTimersByTime(500);
    await flushAsync();
    expect(searchSpy).not.toHaveBeenCalled();
  });
});

describe("UI-R2（t8）：发现页浮层开合、关键词高亮、加载更多与单书同步", () => {
  const OWNER: api.OwnerContext = { csrfToken: "test-csrf" };
  let docStub: ReturnType<typeof createDocumentStub>;
  let cleanups: (() => void)[] = [];

  beforeEach(() => {
    vi.restoreAllMocks();
    vi.useFakeTimers();
    docStub = createDocumentStub();
    vi.stubGlobal("document", docStub);
    cleanups = [];
  });

  afterEach(() => {
    cleanups.forEach((fn) => fn());
    cleanups = [];
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  const emptyRecs = () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: { items: [], nextPageToken: null, complete: true },
    } as any);
  };

  const findSearchBox = (container: TestNode) =>
    findTestNodes(container, (n) => hasTestClass(n, "yuejian-feature__search"))[0];
  const findDropdowns = (container: TestNode) =>
    findTestNodes(container, (n) => hasTestClass(n, "yuejian-feature__search-dropdown"));
  const findSearchBtn = (container: TestNode) =>
    findTestNodes(container, (n) => n.tag === "button" && testNodeText(n) === "搜索")[0];

  /** 输入关键词并点「搜索」立即触发（与 UX-06 既有路径一致）。 */
  const openDropdown = async (container: TestNode, keyword: string) => {
    const input = findTestNodes(container, (n) => n.tag === "input")[0];
    (input.props.onInput as (e: unknown) => void)({ target: { value: keyword } });
    (findSearchBtn(container).props.onClick as () => void)();
    await flushAsync();
    return input;
  };

  it("浮层开合：is-open/is-dropdown-open 随开合切换，收起按钮关闭且保留关键词，ESC/外部点击可关闭", async () => {
    emptyRecs();
    vi.spyOn(api, "searchBooks").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "o-1", title: "开合测试书" })],
        nextPageToken: null,
        complete: true,
      },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    // 初始收起：无浮层、容器无展开标记
    expect(findDropdowns(mounted.container)).toHaveLength(0);
    expect(hasTestClass(findSearchBox(mounted.container), "is-dropdown-open")).toBe(false);

    const input = await openDropdown(mounted.container, "马斯克");
    expect(findDropdowns(mounted.container)).toHaveLength(1);
    expect(hasTestClass(findDropdowns(mounted.container)[0], "is-open")).toBe(true);
    expect(hasTestClass(findSearchBox(mounted.container), "is-dropdown-open")).toBe(true);
    expect(input.props["aria-expanded"]).toBe("true");

    // 「收起 ✕」关闭浮层但保留关键词（可再次搜索）
    const closeBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "收起 ✕",
    )[0];
    expect(closeBtn).toBeDefined();
    (closeBtn.props.onClick as () => void)();
    await flushAsync();
    expect(findDropdowns(mounted.container)).toHaveLength(0);
    expect(hasTestClass(findSearchBox(mounted.container), "is-dropdown-open")).toBe(false);
    expect(input.props.value).toBe("马斯克");

    // 再次搜索重新展开；ESC 关闭
    (findSearchBtn(mounted.container).props.onClick as () => void)();
    await flushAsync();
    expect(findDropdowns(mounted.container)).toHaveLength(1);
    docStub.dispatch("keydown", { key: "Escape" });
    await flushAsync();
    expect(findDropdowns(mounted.container)).toHaveLength(0);

    // 重新展开后外部点击关闭
    (findSearchBtn(mounted.container).props.onClick as () => void)();
    await flushAsync();
    expect(findDropdowns(mounted.container)).toHaveLength(1);
    docStub.dispatch("pointerdown", { target: createTestNode("element", "div") });
    await flushAsync();
    expect(findDropdowns(mounted.container)).toHaveLength(0);
  });

  it("清空关键词按钮：关闭浮层、取消在途请求且不再发请求", async () => {
    emptyRecs();
    const inFlight = createDeferred<{ data: DiscoveryPageData }>();
    const tokens: Array<{ signal: AbortSignal }> = [];
    const searchSpy = vi.spyOn(api, "searchBooks").mockImplementation((_q, _o, _p, token) => {
      if (token) tokens.push(token);
      return inFlight.promise as any;
    });

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    await openDropdown(mounted.container, "三体");
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(findDropdowns(mounted.container)).toHaveLength(1);

    const clearBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && hasTestClass(n, "yuejian-discover__clear"),
    )[0];
    expect(clearBtn).toBeDefined();
    (clearBtn.props.onClick as () => void)();
    vi.advanceTimersByTime(500);
    await flushAsync();

    expect(tokens[0].signal.aborted).toBe(true);
    expect(searchSpy).toHaveBeenCalledTimes(1);
    expect(findDropdowns(mounted.container)).toHaveLength(0);
  });

  it("关键词高亮：标题/作者命中段包 mark，正则元字符按字面匹配，无 innerHTML 注入", async () => {
    emptyRecs();
    vi.spyOn(api, "searchBooks").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "h-1", title: "三体全集", author: "刘慈欣" })],
        nextPageToken: null,
        complete: true,
      },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    await openDropdown(mounted.container, "三体");
    const dropdown = findDropdowns(mounted.container)[0];
    const marks = findTestNodes(dropdown, (n) => hasTestClass(n, "yuejian-discover__hl"));
    expect(marks.length).toBeGreaterThanOrEqual(1);
    expect(marks.some((m) => testNodeText(m) === "三体")).toBe(true);
    // 高亮不改写文字内容
    expect(testNodeText(dropdown)).toContain("三体全集");
    expect(testNodeText(dropdown)).toContain("刘慈欣");

    // 作者关键词同样高亮
    await openDropdown(mounted.container, "慈欣");
    const dropdown2 = findDropdowns(mounted.container)[0];
    const marks2 = findTestNodes(dropdown2, (n) => hasTestClass(n, "yuejian-discover__hl"));
    expect(marks2.some((m) => testNodeText(m) === "慈欣")).toBe(true);

    // 正则元字符关键词：不抛错、按字面匹配
    vi.spyOn(api, "searchBooks").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "h-2", title: "C++ Primer 中文版", author: "斯坦利" })],
        nextPageToken: null,
        complete: true,
      },
    } as any);
    await openDropdown(mounted.container, "C++");
    const dropdown3 = findDropdowns(mounted.container)[0];
    const marks3 = findTestNodes(dropdown3, (n) => hasTestClass(n, "yuejian-discover__hl"));
    expect(marks3.some((m) => testNodeText(m) === "C++")).toBe(true);

    // 全树不得出现 innerHTML 之类注入入口
    const injected = findTestNodes(mounted.container, (n) =>
      Object.keys(n.props).some((k) => /innerHTML|dangerously/i.test(k)),
    );
    expect(injected).toHaveLength(0);
  });

  it("highlightText 单元契约：空词/未命中返回原文，大小写不敏感，元字符转义", () => {
    expect(highlightText("三体全集", "")).toBe("三体全集");
    expect(highlightText("三体全集", "   ")).toBe("三体全集");
    expect(highlightText("三体全集", "不存在")).toBe("三体全集");

    const nodes = highlightText("ABC 与 abc", "abc") as unknown[];
    expect(Array.isArray(nodes)).toBe(true);
    const marks = (nodes as Array<Record<string, unknown>>).filter(
      (n) =>
        n &&
        typeof n === "object" &&
        (n.props as Record<string, unknown>)?.class === "yuejian-discover__hl",
    );
    expect(marks.length).toBe(2);

    // 元字符关键词不抛错且按字面拆分
    const dotted = highlightText("a.b.c", ".") as unknown[];
    expect(Array.isArray(dotted)).toBe(true);
  });

  it("加载更多：搜索浮层按 nextPageToken 追加第二页并终点禁用；推荐网格同样追加", async () => {
    const recSpy = vi
      .spyOn(api, "listRecommendations")
      .mockResolvedValueOnce({
        data: {
          items: [makeDiscoveryItem({ bookId: "r-1", title: "推荐第一页" })],
          nextPageToken: "rec-page-2",
          complete: false,
        },
      } as any)
      .mockResolvedValueOnce({
        data: {
          items: [makeDiscoveryItem({ bookId: "r-2", title: "推荐第二页" })],
          nextPageToken: null,
          complete: true,
        },
      } as any);
    const searchSpy = vi
      .spyOn(api, "searchBooks")
      .mockResolvedValueOnce({
        data: {
          items: [makeDiscoveryItem({ bookId: "s-1", title: "搜索第一页" })],
          nextPageToken: "search-page-2",
          complete: false,
        },
      } as any)
      .mockResolvedValueOnce({
        data: {
          items: [makeDiscoveryItem({ bookId: "s-2", title: "搜索第二页" })],
          nextPageToken: null,
          complete: true,
        },
      } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    // 推荐加载更多：携带上一页 token，追加后终点禁用
    const recMoreBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "加载更多推荐",
    )[0];
    expect(recMoreBtn.props.disabled).toBe(false);
    (recMoreBtn.props.onClick as () => void)();
    await flushAsync();
    expect(recSpy).toHaveBeenCalledTimes(2);
    expect(recSpy.mock.calls[1][1]).toBe("rec-page-2");
    expect(testNodeText(mounted.container)).toContain("推荐第一页");
    expect(testNodeText(mounted.container)).toContain("推荐第二页");
    const recMoreAfter = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "加载更多推荐",
    )[0];
    expect(recMoreAfter.props.disabled).toBe(true);
    expect(testNodeText(mounted.container)).toContain("已加载全部推荐");

    // 搜索加载更多：沿用固定 key 追加，第二页保留关键词高亮
    await openDropdown(mounted.container, "第一页");
    const dropdown = () => findDropdowns(mounted.container)[0];
    const moreBtn = findTestNodes(
      dropdown(),
      (n) => n.tag === "button" && testNodeText(n) === "加载更多结果",
    )[0];
    (moreBtn.props.onClick as () => void)();
    await flushAsync();
    expect(searchSpy).toHaveBeenCalledTimes(2);
    expect(searchSpy.mock.calls[1][2]).toBe("search-page-2");
    expect(testNodeText(dropdown())).toContain("搜索第一页");
    expect(testNodeText(dropdown())).toContain("搜索第二页");
    const moreAfter = findTestNodes(
      dropdown(),
      (n) => n.tag === "button" && testNodeText(n) === "加载更多结果",
    )[0];
    expect(moreAfter.props.disabled).toBe(true);
    expect(testNodeText(dropdown())).toContain("已加载全部结果");
  });

  it("单书同步：提交 BOOK+entryId，轮询状态用中文短标签，不直出内部 runId", async () => {
    // sync-run 轮询用 window.setTimeout：最小 window 桩委托给（假）全局定时器
    const g = globalThis as unknown as { window?: Record<string, unknown> };
    g.window = {
      setTimeout: (handler: () => void, timeout?: number) =>
        setTimeout(handler, timeout) as unknown as number,
      clearTimeout: (id?: number) => clearTimeout(id as unknown as NodeJS.Timeout),
    };
    cleanups.push(() => {
      delete g.window;
    });

    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: {
        items: [
          makeDiscoveryItem({ bookId: "sync-1", title: "可同步的书", entryId: "e-santi-001", inShelf: true }),
        ],
        nextPageToken: null,
        complete: true,
      },
    } as any);
    const submitSpy = vi.spyOn(api, "submitSyncRun").mockResolvedValue({
      data: { runId: "run-internal-9527", created: true },
    } as any);
    vi.spyOn(api, "getSyncRun").mockResolvedValue({
      data: { state: "SUCCEEDED", message: "", components: [] },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const syncBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "同步这本书",
    )[0];
    expect(syncBtn).toBeDefined();
    (syncBtn.props.onClick as () => void)();
    await flushAsync();

    expect(submitSpy).toHaveBeenCalledTimes(1);
    expect(submitSpy.mock.calls[0][0]).toEqual({
      kind: "BOOK",
      entryId: "e-santi-001",
      components: ["DETAIL", "PROGRESS", "ANNOTATIONS"],
    });

    // 轮询等待期：按钮忙碌禁用并显示「同步中…」
    const busyBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "同步中…",
    )[0];
    expect(busyBtn).toBeDefined();
    expect(busyBtn.props.disabled).toBe(true);

    // 推进一个轮询间隔到达终态：中文状态、无内部 runId/枚举直出
    vi.advanceTimersByTime(1500);
    await flushAsync();
    const text = testNodeText(mounted.container);
    expect(text).toContain("成功");
    expect(text).not.toContain("run-internal-9527");
    expect(text).not.toContain("SUCCEEDED");
    expect(text).not.toContain("QUEUED");
  });

  it("单书同步失败：SYNC_BUSY 给读者面向提示，不直出内部 ID", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: {
        items: [
          makeDiscoveryItem({ bookId: "sync-2", title: "忙碌的书", entryId: "e-busy-1", inShelf: true }),
        ],
        nextPageToken: null,
        complete: true,
      },
    } as any);
    vi.spyOn(api, "submitSyncRun").mockRejectedValue(
      new YuejianApiError({
        code: "SYNC_BUSY",
        status: 409,
        retryable: true,
        requestId: "req-busy",
        message: "同类同步进行中",
      }),
    );

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();

    const syncBtn = findTestNodes(
      mounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "同步这本书",
    )[0];
    (syncBtn.props.onClick as () => void)();
    await flushAsync();

    const text = testNodeText(mounted.container);
    expect(text).toContain("已有同类同步在进行中，请等待完成后再试。");
    expect(text).not.toContain("e-busy-1");
    expect(text).not.toContain("req-busy");
  });

  it("读者面向红线：无角色胶囊、无内部 ID/工程自白/ISO 直出，输入框限长 100", async () => {
    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "bk-1001", title: "红线检查书", entryId: "e-santi-001" })],
        nextPageToken: "opaque-token-xyz",
        complete: false,
      },
    } as any);
    vi.spyOn(api, "searchBooks").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "bk-2002", title: "红线搜索书", entryId: "e-search-002" })],
        nextPageToken: null,
        complete: true,
      },
    } as any);

    const mounted = mountDiscoverPage(OWNER);
    cleanups.push(mounted.unmount);
    await flushAsync();
    await openDropdown(mounted.container, "红线");

    // 无角色胶囊
    expect(
      findTestNodes(mounted.container, (n) => hasTestClass(n, "yuejian-role-pill")),
    ).toHaveLength(0);

    const text = testNodeText(mounted.container);
    // 内部 ID / token / 工程自白 / ISO 一律不直出
    expect(text).not.toContain("e-santi-001");
    expect(text).not.toContain("e-search-002");
    expect(text).not.toContain("bk-1001");
    expect(text).not.toContain("bk-2002");
    expect(text).not.toContain("opaque-token-xyz");
    expect(text).not.toContain("nextPageToken");
    expect(text).not.toContain("token 10 分钟");
    expect(text).not.toContain("主人视角");
    expect(text).not.toContain("访客");
    expect(text).not.toMatch(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/);

    // q 上限 100：输入框 maxlength 兜底
    const input = findTestNodes(mounted.container, (n) => n.tag === "input")[0];
    expect(input.props.maxlength).toBe(100);
  });

  it("R2-04：推荐加载与单书同步错误屏蔽 SKILL_UPGRADE_REQUIRED 与原始错误码", async () => {
    vi.spyOn(api, "listRecommendations").mockRejectedValueOnce(
      new YuejianApiError({
        code: "SKILL_UPGRADE_REQUIRED",
        status: 503,
        retryable: true,
        requestId: "req-rec-skill",
        message: "微信读书 Skill 有新版本，详见 SKILL.md（upgrade_url: https://example.com）",
      }),
    );

    const errMounted = mountDiscoverPage(OWNER);
    cleanups.push(errMounted.unmount);
    await flushAsync();

    const errText = testNodeText(errMounted.container);
    expect(errText).toContain("微信读书服务暂时不可用，请稍后重试。");
    expect(errText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(errText).not.toContain("upgrade_url");
    expect(errText).not.toContain("SKILL.md");

    vi.restoreAllMocks();

    vi.spyOn(api, "listRecommendations").mockResolvedValue({
      data: {
        items: [makeDiscoveryItem({ bookId: "sync-r204", title: "同步脱敏书", entryId: "e-r204", inShelf: true })],
        nextPageToken: null,
        complete: true,
      },
    } as any);
    vi.spyOn(api, "submitSyncRun").mockRejectedValue(
      new YuejianApiError({
        code: "UPSTREAM_FAILED",
        status: 502,
        retryable: true,
        requestId: "req-sync-r204",
        message: "上游同步超时",
      }),
    );

    const syncMounted = mountDiscoverPage(OWNER);
    cleanups.push(syncMounted.unmount);
    await flushAsync();

    const syncBtn = findTestNodes(
      syncMounted.container,
      (n) => n.tag === "button" && testNodeText(n) === "同步这本书",
    )[0];
    (syncBtn.props.onClick as () => void)();
    await flushAsync();

    const syncText = testNodeText(syncMounted.container);
    expect(syncText).toContain("上游同步超时");
    expect(syncText).not.toContain("UPSTREAM_FAILED");
  });
});

describe("UI-R2（t8）：discover.css 分层与 06 设计稿色板守护", () => {
  const css = readFileSync(
    resolve(import.meta.dirname, "../src/reading/features/discover.css"),
    "utf8",
  );

  it("只使用 .yuejian-discover__* 前缀选择器，且全部限定在 .yuejian-root 内", () => {
    expect(css).toContain(".yuejian-discover__");
    // 逐行检查选择器行（跳过 @规则、注释与 keyframes 步骤）
    const selectorLines = css
      .split("\n")
      .map((line) => line.trim())
      .filter(
        (line) =>
          line.endsWith("{") &&
          !line.startsWith("@") &&
          !line.startsWith("/*") &&
          !line.startsWith("*") &&
          !/^(from|to)\s*\{$/.test(line),
      );
    expect(selectorLines.length).toBeGreaterThan(0);
    for (const line of selectorLines) {
      expect(line.startsWith(".yuejian-root")).toBe(true);
    }
    // 不越界：不样式化 UX-06 锚点旧类、不碰站点导航栏
    expect(css).not.toContain(".yuejian-feature__search");
    expect(css).not.toContain(".yuejian-feature__discover");
    expect(css).not.toContain(".halo-site-navbar");
    expect(css).not.toContain(".nav-link");
  });

  it("颜色只消费全局 --yuejian-* 令牌：无任何硬编码色值、不重定义令牌", () => {
    expect(css.toLowerCase()).not.toContain("#2563eb");
    expect(css).not.toMatch(/#[0-9a-f]{3,8}\b/i);
    expect(css).toContain("var(--yuejian-");
    expect(css).not.toMatch(/--yuejian-[a-z-]+\s*:/);
  });

  it("06 设计稿色板已补齐：Jyf 变量优先 + 薄荷绿后备 + 墨绿深色强调，无旧蓝", () => {
    const design = readFileSync(
      resolve(import.meta.dirname, "../../docs/design/ui-refresh/06-discover.html"),
      "utf8",
    );
    expect(design.toLowerCase()).not.toContain("#2563eb");
    expect(design).toContain("--yuejian-fallback-link: #50e3c2");
    expect(design).toContain("--yuejian-accent: var(--link-color, var(--yuejian-fallback-link))");
    expect(design).toContain("--yuejian-bg: var(--bg-color, var(--yuejian-fallback-bg))");
    expect(design).toContain("--yuejian-accent-strong: #2c5e4f");
    expect(design).toContain('html[data-theme="dark"] .yuejian-root');
  });
});
