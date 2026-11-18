/**
 * UI-R2（t2）：共享组件与样式分层的守护测试。
 *
 * 【测试范围】
 * 1. features.css 分层：只保留跨页面复用的共享样式，不再包含六页专属选择器；
 *    颜色只走 --yuejian-* 令牌，不出现旧蓝 #2563eb、不出现站点导航栏选择器。
 * 2. StatePanel：四态类名/role/aria-live/aria-busy 契约不变，图标与骨架行按设计稿呈现，
 *    动作按钮仍 emit("action")。
 * 3. renderPublishConfirmPanel：DEC-018 白名单确认语义不变（role=dialog、逐字段清单、
 *    固定撤回提示、二次确认），视觉改为设计稿的卡片结构，且不直出内部 publicationId。
 *
 * 【诚实边界】本文件只验证 vnode 结构与 CSS 文本，不替代真机浏览器里的视觉验收。
 */

import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { describe, expect, it, vi } from "vitest";
import type { VNode } from "vue";

import { STATE_PANEL_CLASS, StatePanel } from "../src/reading/components/state-panel";
import { renderPublishConfirmPanel } from "../src/reading/features/publication-confirm-panel";
import type { PublicationPreview } from "../src/shared/contract";

type AnyNode = Record<string, unknown>;

function walk(node: unknown, visit: (n: AnyNode) => void): void {
  if (!node || typeof node !== "object") {
    return;
  }
  const current = node as AnyNode;
  visit(current);
  const children = current.children;
  if (Array.isArray(children)) {
    children.forEach((child) => walk(child, visit));
  } else if (children && typeof children === "object") {
    walk(children, visit);
  }
}

function classListOf(node: AnyNode): string[] {
  const raw = node.props && (node.props as AnyNode).class;
  if (typeof raw === "string") {
    return raw.split(/\s+/).filter(Boolean);
  }
  if (Array.isArray(raw)) {
    return raw.flatMap((item) =>
      typeof item === "string" ? item.split(/\s+/).filter(Boolean) : [],
    );
  }
  return [];
}

function findAll(root: unknown, predicate: (n: AnyNode) => boolean): AnyNode[] {
  const found: AnyNode[] = [];
  walk(root, (node) => {
    if (predicate(node)) {
      found.push(node);
    }
  });
  return found;
}

function textOf(root: unknown): string {
  const parts: string[] = [];
  walk(root, (node) => {
    if (typeof node.children === "string") {
      parts.push(node.children);
    }
  });
  return parts.join(" ");
}

function renderPanel(props: Record<string, unknown>, emit = vi.fn()): VNode {
  const setupFn = StatePanel.setup as unknown as (
    p: Record<string, unknown>,
    c: Record<string, unknown>,
  ) => () => VNode;
  return setupFn(props, { emit, attrs: {}, slots: {}, expose: () => {} })();
}

function previewFixture(over: Partial<PublicationPreview> = {}): PublicationPreview {
  return {
    kind: "BOOK",
    sourceRef: "e-1",
    sourceHash: "a".repeat(64),
    parentBookPublicationId: null,
    sourceFetchedAt: null,
    snapshot: { title: "示例书名", progressPercent: 42 },
    warning: "公开副本可能已被访客下载或缓存，撤回无法追回",
    ...over,
  };
}

describe("UI-R2 分层：features.css 只保留共享样式", () => {
  const css = readFileSync(
    resolve(import.meta.dirname, "../src/reading/features/features.css"),
    "utf8",
  );

  it("不再包含六页专属选择器（网格/详情/目录/划线/统计/发现/搜索）", () => {
    const pageOwned = [
      "yuejian-feature__grid",
      "yuejian-feature__detail",
      "yuejian-feature__chapters",
      "yuejian-feature__chapter-item",
      "yuejian-feature__back-button",
      "yuejian-feature__annotation",
      "yuejian-feature__stats",
      "yuejian-feature__card",
      "yuejian-feature__discover",
      "yuejian-feature__search",
      "yuejian-feature__kv",
    ];
    for (const selector of pageOwned) {
      expect(css).not.toContain(selector);
    }
  });

  it("保留共享锚点、状态面板、确认面板与只读笔记正文样式", () => {
    for (const anchor of [
      ".yuejian-feature__panel",
      ".yuejian-feature__button",
      ".yuejian-feature__notice",
      ".yuejian-state",
      ".yuejian-state--error",
      ".yuejian-confirm-panel",
      ".yuejian-confirm-field",
      ".yuejian-feature__note-body",
      ".yuejian-feature__actions",
      ".yuejian-feature__split",
      ".yuejian-feature__pager",
    ]) {
      expect(css).toContain(anchor);
    }
    // 衬线正文与深绿主按钮（Jyf 主题变量优先，不用旧蓝）
    expect(css).toContain("font-family: var(--yuejian-font-serif)");
    expect(css).toContain("var(--yuejian-accent-strong)");
    expect(css.toLowerCase()).not.toContain("#2563eb");
    expect(css).not.toContain("halo-site-navbar");
  });

  it("选择器全部限定在 .yuejian-root 作用域内", () => {
    const withoutComments = css.replace(/\/\*[\s\S]*?\*\//g, "");
    const topLevel = withoutComments
      .split("\n")
      .map((line) => line.trim())
      .filter((line) => line.startsWith(".yuejian-"));
    expect(topLevel.length).toBeGreaterThan(0);
    for (const line of topLevel) {
      expect(line.startsWith(".yuejian-root")).toBe(true);
    }
  });
});

describe("UI-R2 状态面板：四态结构与语义", () => {
  it("失败态：alert + assertive + 图标 aria-hidden + 动作按钮", () => {
    const emit = vi.fn();
    const vnode = renderPanel(
      { variant: "error", title: "加载失败", description: "网络异常", actionLabel: "重试" },
      emit,
    );

    expect(classListOf(vnode)).toEqual([STATE_PANEL_CLASS, `${STATE_PANEL_CLASS}--error`]);
    expect(vnode.props?.role).toBe("alert");
    expect(vnode.props?.["aria-live"]).toBe("assertive");
    expect(vnode.props?.["aria-busy"]).toBe("false");

    const icons = findAll(vnode, (node) => node.type === "svg");
    expect(icons).toHaveLength(1);
    expect((icons[0].props as AnyNode)["aria-hidden"]).toBe("true");

    const titles = findAll(vnode, (node) => classListOf(node).includes(`${STATE_PANEL_CLASS}__title`));
    expect(titles).toHaveLength(1);
    expect((titles[0].props as AnyNode).class).toBe(`${STATE_PANEL_CLASS}__title`);

    const buttons = findAll(vnode, (node) => node.type === "button");
    expect(buttons).toHaveLength(1);
    expect((buttons[0].props as AnyNode).class).toBe(`${STATE_PANEL_CLASS}__action`);
    (buttons[0].props as AnyNode).onClick as () => void;
    ((buttons[0].props as AnyNode).onClick as () => void)();
    expect(emit).toHaveBeenCalledWith("action");
  });

  it("加载态：status + aria-busy=true + 骨架行数按 rows 渲染、不出现图标", () => {
    const vnode = renderPanel({ variant: "loading", title: "正在加载…", rows: 2 });

    expect(classListOf(vnode)).toEqual([STATE_PANEL_CLASS, `${STATE_PANEL_CLASS}--loading`]);
    expect(vnode.props?.role).toBe("status");
    expect(vnode.props?.["aria-busy"]).toBe("true");
    expect(findAll(vnode, (node) => node.type === "svg")).toHaveLength(0);

    const rows = findAll(
      vnode,
      (node) => classListOf(node).includes(`${STATE_PANEL_CLASS}__skeleton-row`),
    );
    expect(rows).toHaveLength(2);
    for (const row of rows) {
      expect((row.props as AnyNode)["aria-hidden"]).toBe("true");
    }
  });

  it("空态与说明态：polite + 有图标、无动作按钮时不渲染 button", () => {
    for (const variant of ["empty", "info"] as const) {
      const vnode = renderPanel({ variant, title: "标题", description: "说明" });
      expect(classListOf(vnode)).toEqual([STATE_PANEL_CLASS, `${STATE_PANEL_CLASS}--${variant}`]);
      expect(vnode.props?.["aria-live"]).toBe("polite");
      expect(vnode.props?.["aria-busy"]).toBe("false");
      expect(findAll(vnode, (node) => node.type === "svg")).toHaveLength(1);
      expect(findAll(vnode, (node) => node.type === "button")).toHaveLength(0);
    }
  });
});

describe("UI-R2 发布确认面板：DEC-018 白名单语义与卡片结构", () => {
  it("role=dialog + 标题 + 逐字段清单 + 固定撤回提示 + 二次确认", () => {
    const onConfirm = vi.fn();
    const onCancel = vi.fn();
    const vnode = renderPublishConfirmPanel({
      label: "发布本书",
      preview: previewFixture(),
      busy: false,
      onConfirm,
      onCancel,
    });

    expect(classListOf(vnode)).toEqual(["yuejian-confirm-panel"]);
    expect(vnode.props?.role).toBe("dialog");

    const text = textOf(vnode);
    expect(text).toContain("确认发布：发布本书");
    expect(text).toContain("以下字段将公开给匿名访客");
    expect(text).toContain("书名");
    expect(text).toContain("阅读进度（%）");
    expect(text).toContain("撤回无法追回");

    const items = findAll(vnode, (node) => classListOf(node).includes("yuejian-confirm-field"));
    expect(items).toHaveLength(2);
    for (const item of items) {
      expect((item.props as AnyNode).class).toBe("yuejian-confirm-field");
    }

    const warning = findAll(
      vnode,
      (node) => classListOf(node).includes("yuejian-notice") && classListOf(node).includes("is-warn"),
    );
    expect(warning).toHaveLength(1);
    expect((warning[0].props as AnyNode).role).toBe("status");

    const buttons = findAll(vnode, (node) => node.type === "button");
    expect(buttons).toHaveLength(2);
    expect(textOf(buttons[0])).toBe("确认发布");
    expect(textOf(buttons[1])).toBe("取消");
    (buttons[0].props as AnyNode).onClick as () => void;
    ((buttons[0].props as AnyNode).onClick as () => void)();
    ((buttons[1].props as AnyNode).onClick as () => void)();
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(onCancel).toHaveBeenCalledTimes(1);
  });

  it("busy 时两个按钮都禁用，取消不发请求（回调由调用方负责）", () => {
    const onCancel = vi.fn();
    const vnode = renderPublishConfirmPanel({
      label: "发布摘录",
      preview: previewFixture({ kind: "ANNOTATION" }),
      busy: true,
      onConfirm: vi.fn(),
      onCancel,
    });

    const buttons = findAll(vnode, (node) => node.type === "button");
    for (const button of buttons) {
      expect((button.props as AnyNode).disabled).toBe(true);
    }
    expect(onCancel).not.toHaveBeenCalled();
  });

  it("父书依赖不直出内部 publicationId（红线：禁止内部 ID 直出）", () => {
    const vnode = renderPublishConfirmPanel({
      label: "发布摘录",
      preview: previewFixture({
        kind: "ANNOTATION",
        parentBookPublicationId: "pub-internal-9527",
      }),
      busy: false,
      onConfirm: vi.fn(),
      onCancel: vi.fn(),
    });

    const text = textOf(vnode);
    expect(text).toContain("依赖父书");
    expect(text).not.toContain("pub-internal-9527");
  });

  it("BOOK 的附加区域（进度勾选）照旧透传", () => {
    const vnode = renderPublishConfirmPanel({
      label: "发布本书",
      preview: previewFixture(),
      busy: false,
      onConfirm: vi.fn(),
      onCancel: vi.fn(),
      extra: { type: "label", props: { class: "yuejian-feature__field is-inline" }, children: "同时公开阅读进度" },
    });

    expect(textOf(vnode)).toContain("同时公开阅读进度");
  });
});
