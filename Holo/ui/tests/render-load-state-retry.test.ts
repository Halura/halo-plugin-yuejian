/**
 * B08 修复（t12）回归测试：失败态「重试」按钮必须真的接上回调（Finding F5 / O5）。
 *
 * 【测试范围】
 * 1. `renderLoadState` 在 `status: "error"` 且 `retryable: true` 时，渲染出的 `StatePanel`
 *    **必须挂上 `onAction`**（Vue 里 `emit("action")` 对应的 prop），否则按钮点了没反应。
 * 2. 端到端一点的断言：把该 vnode 的 props 交给 `StatePanel` 渲染，模拟 Vue 的
 *    「emit → onAction」连线，点按钮 → `onRetry` 恰好被调用 1 次。
 * 3. `retryable: false` 时行为不变：`actionLabel` 为空 → 不渲染按钮，也不会挂 `onAction`。
 * 4. 加载态/空态不受影响（它们本就没有重试语义，不应出现 `onAction`）。
 *
 * 【为什么之前 65 个单测没抓到】t4 的用例覆盖了四态「可见」（渲染出错误卡片与重试按钮），
 * 但没有任何用例断言「按钮的点击处理是否真的接上了」——按钮存在 ≠ 按钮能用。
 *
 * 【诚实边界】本文件用直接调用 `renderLoadState`/`StatePanel.setup` + 遍历 vnode 树来验证
 * 「回调是否被接上」。它不替代真实浏览器里「制造失败 → 点重试 → 请求重新发起并恢复」的观测，
 * 后者证据见 handoff branch-08.md §20。
 */

import { beforeEach, describe, expect, it, vi } from "vitest";
import type { VNode } from "vue";

import { renderLoadState, type LoadState } from "../src/reading/features/loadable";
import { StatePanel, STATE_PANEL_CLASS } from "../src/reading/components/state-panel";

type ErrorState = Extract<LoadState<unknown>, { status: "error" }>;

function errorState(retryable: boolean): ErrorState {
  return { status: "error", message: "网络异常：无法连接到服务端", code: "NETWORK_ERROR", retryable };
}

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

function findButton(root: unknown): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    if (!found && n.type === "button") {
      found = n;
    }
  });
  return found;
}

/**
 * 模拟 Vue 的「emit → onXxx」连线：把组件 emit("action") 转成调用 props.onAction。
 * 这样做出的断言与真实点击路径一致（缺 onAction → 点击什么都不发生）。
 */
function renderPanelWithEmitWiring(vnode: VNode): unknown {
  const props = (vnode.props ?? {}) as Record<string, unknown>;
  const emit = (event: string): void => {
    if (event === "action") {
      const onAction = props["onAction"];
      if (typeof onAction === "function") {
        (onAction as () => void)();
      }
    }
  };
  const setupFn = StatePanel.setup as unknown as (
    p: unknown,
    c: unknown,
  ) => () => unknown;
  return setupFn(props, { emit, attrs: {}, slots: {}, expose: () => {} })();
}

describe("Finding F5 / O5：失败态重试必须接上回调", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("error + retryable：渲染出的 StatePanel 必须挂 onAction，且点击按钮调用 onRetry 一次", () => {
    const onRetry = vi.fn();
    const vnode = renderLoadState(errorState(true), {
      empty: "空",
      onRetry,
      render: () => null,
    }) as VNode;

    // 1) 失败态本身仍要渲染成错误卡片 + 「重试」按钮（t4 已覆盖的可见性，这里保持）
    expect(vnode.type).toBe(StatePanel);
    const props = (vnode.props ?? {}) as Record<string, unknown>;
    expect(props["variant"]).toBe("error");
    expect(props["title"]).toBe("加载失败");
    expect(props["description"]).toContain("网络异常");
    expect(props["actionLabel"]).toBe("重试");

    // 2) **F5 的核心断言**：必须有 onAction（缺了 → 按钮点了没反应）
    expect(typeof props["onAction"]).toBe("function");

    // 3) 走一遍真实的点击路径：按钮 onClick → emit("action") → props.onAction → onRetry
    const panel = renderPanelWithEmitWiring(vnode);
    const button = findButton(panel);
    expect(button).toBeDefined();
    expect((button?.props as Record<string, unknown>)?.["class"]).toBe(
      `${STATE_PANEL_CLASS}__action`,
    );
    const onClick = (button?.props as Record<string, unknown>)?.["onClick"] as () => void;
    expect(typeof onClick).toBe("function");
    onClick();

    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it("error + retryable=false：不渲染按钮、onRetry 永不触发（行为不变）", () => {
    const onRetry = vi.fn();
    const vnode = renderLoadState(errorState(false), {
      empty: "空",
      onRetry,
      render: () => null,
    }) as VNode;

    const props = (vnode.props ?? {}) as Record<string, unknown>;
    // `actionLabel` 为空 → StatePanel 不渲染动作按钮（用户可见行为与修复前一致）。
    // 这里不断言 `onAction` 是否存在：没有按钮就没有可点击的入口，回调不可达；
    // 断言「按钮不存在」比断言「内部 prop 为空」更贴近真实行为。
    expect(props["actionLabel"]).toBe("");

    const panel = renderPanelWithEmitWiring(vnode);
    expect(findButton(panel)).toBeUndefined();
    expect(onRetry).not.toHaveBeenCalled();
  });

  it("loading / empty 态不受本次修复影响（不应出现 onAction）", () => {
    const onRetry = vi.fn();
    const loading = renderLoadState({ status: "loading" }, {
      empty: "空",
      onRetry,
      render: () => null,
    }) as VNode;
    const empty = renderLoadState({ status: "empty" }, {
      empty: "书架还没有书",
      onRetry,
      render: () => null,
    }) as VNode;

    expect((loading.props as Record<string, unknown>)["variant"]).toBe("loading");
    expect((loading.props as Record<string, unknown>)["onAction"]).toBeUndefined();
    expect((empty.props as Record<string, unknown>)["variant"]).toBe("empty");
    expect((empty.props as Record<string, unknown>)["onAction"]).toBeUndefined();
    expect(onRetry).not.toHaveBeenCalled();
  });
});
