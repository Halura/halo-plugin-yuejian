/**
 * F07 验证：发现页书籍封面接入与失败回退测试。
 *
 * 【测试范围】
 * 1. 协议白名单校验（isHttpUrl）：
 *    - 仅允许 http: 与 https: 绝对 URL；
 *    - 拒绝 null、undefined、空字符串、空白字符串、相对路径；
 *    - 拒绝非法协议（javascript:、data:、ftp:、file:、blob: 等），杜绝 XSS 与本地文件泄露。
 * 2. 发现页封面组件（DiscoverCover）：
 *    - 合法 URL 下渲染 img 标签，具备 loading="lazy" 与 decoding="async"；
 *    - 空值、缺图、非法协议直接回退到稳定占位（📖），不渲染 img 标签；
 *    - 运行时图片加载失败（触发 onError）安全回退至稳定占位，避免布局塌陷；
 *    - 防死循环重试：同一 URL 失败后保持占位状态，不反复重试；
 *    - 响应式恢复：仅当 coverUrl 发生变化时才重置失败标记并重新尝试加载。
 * 3. 渲染项与业务完整性（renderItem）：
 *    - 推荐与搜索共享同一渲染路径；
 *    - 封面加载成败均不影响书籍标题、作者、评分、在架状态的正常展示；
 *    - 封面失败时不影响已在架书籍的「同步这本书」操作按钮与交互流程；
 *    - 搜索与推荐列表彼此独立，互不阻塞。
 */

import { describe, expect, it, vi, beforeEach } from "vitest";
import { h, reactive, type VNode } from "vue";
import {
  DiscoverCover,
  isHttpUrl,
  renderItem,
  DiscoverPage,
} from "../src/reading/features/discover-page";
import type { DiscoveryItem, DiscoveryPageData } from "../src/shared/contract";
import * as api from "../src/shared/api";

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
    expect(img!.props?.class).toBe("yuejian-feature__discover-cover-image");
  });

  it("空值或缺图直接回退至稳定占位符 📖，绝不渲染 img 标签", () => {
    for (const emptyUrl of [null, undefined, "", "   "]) {
      const props = { coverUrl: emptyUrl, title: "未知书" };
      const setupFn = DiscoverCover.setup as (p: typeof props, ctx: any) => () => VNode;
      const render = setupFn(props, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });
      const vnode = render();

      const img = findByType(vnode, "img");
      expect(img).toBeUndefined();

      const fallback = findByClass(vnode, "yuejian-feature__discover-cover-fallback");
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
    const fallback = findByClass(vnode, "yuejian-feature__discover-cover-fallback");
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
    const fallback = findByClass(vnode2, "yuejian-feature__discover-cover-fallback");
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
    expect(findByClass(vnode2, "yuejian-feature__discover-cover-fallback")).toBeDefined();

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
  it("renderItem 包含封面、标题、元数据以及操作按钮", () => {
    const item = makeDiscoveryItem();
    const mockSyncButton = h("button", { class: "mock-sync" }, "同步这本书");
    const vnode = renderItem(item, [mockSyncButton]) as VNode;

    expect(vnode.props?.class).toContain("yuejian-feature__discover-item");

    // 包含封面子组件
    const coverNode = findByType(vnode, DiscoverCover as any);
    expect(coverNode).toBeDefined();
    expect(coverNode!.props?.coverUrl).toBe(item.coverUrl);
    expect(coverNode!.props?.title).toBe(item.title);

    // 包含标题与元数据
    const titleNode = findByClass(vnode, "yuejian-feature__list-title");
    expect(titleNode).toBeDefined();
    expect(titleNode!.children).toBe("三体");

    const metaNode = findByClass(vnode, "yuejian-feature__list-meta");
    expect(metaNode).toBeDefined();
    expect(metaNode!.children).toContain("刘慈欣");
    expect(metaNode!.children).toContain("推荐值 92%");
    expect(metaNode!.children).toContain("已在书架");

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

  it("未在书架的书目不渲染操作栏，但封面与元数据照常展示", () => {
    const item = makeDiscoveryItem({ inShelf: false, entryId: null });
    const vnode = renderItem(item, []) as VNode;

    const coverNode = findByType(vnode, DiscoverCover as any);
    expect(coverNode).toBeDefined();

    const actionsNode = findByClass(vnode, "yuejian-feature__actions");
    expect(actionsNode).toBeUndefined();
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

    // 发现列表项中包含 DiscoverCover
    const covers = findAllByClass(vnode, "yuejian-feature__discover-item");
    expect(covers.length).toBe(2);
  });
});
