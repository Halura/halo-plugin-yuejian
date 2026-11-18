import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { describe, expect, it, vi } from "vitest";
import { reactive, type VNode } from "vue";

import { TAB_NAV_CLASS, TabNav, type ReadingTab } from "../src/reading/components/tab-nav";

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

describe("UI-R2 基础层：TabNav 无障碍与交互", () => {
  const tabs: ReadingTab[] = [
    { key: "shelf", label: "书架", count: 12 },
    { key: "notes", label: "私人笔记" },
    { key: "stats", label: "阅读足迹" },
  ];

  it("保留 role=tablist/tab、aria-selected、aria-controls、走动式 tabindex 与指示条节点", () => {
    const emit = vi.fn();
    const setupFn = TabNav.setup as (
      p: { tabs: ReadingTab[]; active: string; label?: string },
      ctx: unknown,
    ) => () => VNode;
    const render = setupFn({ tabs, active: "notes", label: "阅读栏目分区" }, { emit });
    const vnode = render();

    expect(vnode.props?.role).toBe("tablist");
    expect(vnode.props?.["aria-label"]).toBe("阅读栏目分区");

    const buttons: Record<string, unknown>[] = [];
    let indicator: Record<string, unknown> | undefined;
    walk(vnode, (n) => {
      if (n.type === "button") {
        buttons.push(n);
      }
      const cls = n.props && (n.props as Record<string, unknown>).class;
      if (typeof cls === "string" && cls.includes(`${TAB_NAV_CLASS}__indicator`)) {
        indicator = n;
      }
    });

    expect(buttons).toHaveLength(3);
    expect(indicator).toBeDefined();
    expect((indicator?.props as Record<string, unknown>)["aria-hidden"]).toBe("true");

    expect((buttons[0].props as Record<string, unknown>)["aria-selected"]).toBe("false");
    expect((buttons[0].props as Record<string, unknown>).tabindex).toBe(-1);

    expect((buttons[1].props as Record<string, unknown>).role).toBe("tab");
    expect((buttons[1].props as Record<string, unknown>)["aria-selected"]).toBe("true");
    expect((buttons[1].props as Record<string, unknown>)["aria-controls"]).toBe("yuejian-panel-notes");
    expect((buttons[1].props as Record<string, unknown>).tabindex).toBe(0);
  });

  it("键盘 ArrowRight / ArrowLeft / Home / End 正确触发 update:active", () => {
    const props = reactive({ tabs, active: "shelf" });
    const emit = vi.fn((event: string, key: string) => {
      if (event === "update:active") {
        props.active = key;
      }
    });
    const setupFn = TabNav.setup as (
      p: { tabs: ReadingTab[]; active: string },
      ctx: unknown,
    ) => () => VNode;
    const render = setupFn(props, { emit });
    const vnode = render();

    const buttons: Record<string, unknown>[] = [];
    walk(vnode, (n) => {
      if (n.type === "button") buttons.push(n);
    });

    const onKeydown0 = (buttons[0].props as Record<string, unknown>).onKeydown as (
      e: Partial<KeyboardEvent>,
    ) => void;
    const preventDefault = vi.fn();

    onKeydown0({ key: "ArrowRight", preventDefault });
    expect(preventDefault).toHaveBeenCalledTimes(1);
    expect(emit).toHaveBeenLastCalledWith("update:active", "notes");

    onKeydown0({ key: "ArrowLeft", preventDefault });
    expect(emit).toHaveBeenLastCalledWith("update:active", "stats");

    props.active = "shelf";
    onKeydown0({ key: "End", preventDefault });
    expect(emit).toHaveBeenLastCalledWith("update:active", "stats");

    const onKeydown2 = (buttons[2].props as Record<string, unknown>).onKeydown as (
      e: Partial<KeyboardEvent>,
    ) => void;
    onKeydown2({ key: "Home", preventDefault });
    expect(emit).toHaveBeenLastCalledWith("update:active", "shelf");
  });
});

describe("UI-R2 基础层：reading.css 设计令牌与红线守护", () => {
  const cssPath = resolve(import.meta.dirname, "../src/reading/reading.css");
  const css = readFileSync(cssPath, "utf8");

  it("不包含站点导航栏选择器与旧蓝色 #2563eb", () => {
    expect(css).not.toContain("halo-site-navbar");
    expect(css).not.toContain(".nav-link");
    expect(css.toLowerCase()).not.toContain("#2563eb");
  });

  it("包含新色板令牌、深色模式、圆角、动效降级与骨架屏基类", () => {
    expect(css).toContain("--yuejian-bg: var(--bg-color");
    expect(css).toContain("--yuejian-text: var(--text-color");
    expect(css).toContain("--yuejian-text-secondary: var(--text-secondary");
    expect(css).toContain("--yuejian-link: var(--link-color");
    expect(css).toContain("#50e3c2");
    expect(css).toContain("--yuejian-accent-strong: #2c5e4f");
    expect(css).toContain("--yuejian-accent-soft: color-mix(in srgb, var(--yuejian-accent)");
    expect(css).toContain('html[data-theme="dark"] .yuejian-root');
    expect(css).toContain("#151922");
    expect(css).toContain("#1c212d");
    expect(css).toContain("#f1f5f9");
    expect(css).toContain("--yuejian-radius-sm: 6px");
    expect(css).toContain("--yuejian-radius: 12px");
    expect(css).toContain("--yuejian-radius-lg: 16px");
    expect(css).toContain("200ms var(--yuejian-ease-out)");
    expect(css).toContain("prefers-reduced-motion: reduce");
    expect(css).toContain("1ms");
    expect(css).toContain(".yuejian-skeleton");
  });

  it("不引入页面专属类前缀（shelf/detail/notes/annotations/stats/discover）", () => {
    expect(css).not.toMatch(/\.yuejian-(shelf|detail|notes|annotations|stats|discover)/);
    expect(css).not.toMatch(/\.yuejian-feature__(shelf|detail|notes|annotations|stats|discover)/);
  });
});
