// 页面取数的统一「加载 / 空 / 失败 / 有数据」四态与过时响应处理（Branch B08 / T09）。
//
// 依据 DEVELOPMENT_PLAN.md §6.2：每个页面都必须有加载态、空数据态、失败态与有数据态；
// 失败必须落成**可见**失败态（不得静默空白），且过时响应不得覆盖新输入。
//
// 本模块只做两件事：把一次取数收敛成 `LoadState`，以及把 `LoadState` 渲染成 `StatePanel`
// 或真实内容。业务取数仍由各页面通过 `shared/api.ts` 发起。
//
// UI-R2（t2）：`LoadState` 契约与返回结构保持不变（页面与单测都依赖它），四态的视觉与文案
// 呈现由 `StatePanel` + `features.css` 承担；这里只补一条加载中的说明文案，
// 所有文案均面向读者，不出现内部实现细节。

import { h, shallowRef, type Ref, type VNodeChild } from "vue";

import { StatePanel } from "../components/state-panel";
import { formatUserErrorMessage } from "../../shared/format";
import {
  isRequestAbortedError,
  isYuejianApiError,
  type RequestSequencer,
  type RequestToken,
} from "../../shared/http";

export type LoadState<T> =
  | { status: "loading" }
  | { status: "empty" }
  | { status: "error"; message: string; code: string | null; retryable: boolean }
  | { status: "ready"; data: T };

/** 把任意异常转成可见失败态（契约错误码保留在 state.code，展示文案经过读者安全映射）。 */
export function errorState(error: unknown): LoadState<never> {
  if (isYuejianApiError(error)) {
    return {
      status: "error",
      message: formatUserErrorMessage(error.message, error.code),
      code: error.code,
      retryable: error.retryable,
    };
  }
  return {
    status: "error",
    message: "请求失败，请稍后重试",
    code: null,
    retryable: true,
  };
}

export interface Loader<T> {
  readonly state: Ref<LoadState<T>>;
  /**
   * 取数。`key` 是「数据位」标识（例如 `shelf:page:1`、`note:e-abc`）：
   * 同 key 的新请求会取消旧请求，旧响应回来时 `isCurrent` 为假 → 直接丢弃。
   */
  load(key: string, run: (token: RequestToken) => Promise<T>): Promise<void>;
}

export function createLoader<T>(
  sequencer: RequestSequencer,
  isEmpty: (data: T) => boolean,
  initial: LoadState<T> = { status: "loading" },
): Loader<T> {
  const state = shallowRef<LoadState<T>>(initial);

  const load = async (key: string, run: (token: RequestToken) => Promise<T>) => {
    const token = sequencer.begin(key);
    state.value = { status: "loading" };
    try {
      const data = await run(token);
      if (!sequencer.isCurrent(key, token)) {
        return; // 过时响应：丢弃，不覆盖新输入/新结果
      }
      sequencer.finish(key, token);
      state.value = isEmpty(data) ? { status: "empty" } : { status: "ready", data };
    } catch (error) {
      if (isRequestAbortedError(error) || !sequencer.isCurrent(key, token)) {
        return;
      }
      sequencer.finish(key, token);
      state.value = errorState(error);
    }
  };

  return { state, load };
}

export interface RenderOptions<T> {
  /** 空态标题（例如「书架还没有书」）。 */
  empty: string;
  emptyDescription?: string;
  /** 加载态骨架行数。 */
  rows?: number;
  /** 失败态重试回调（必给：失败态必须可重试，除非 `retryable === false`）。 */
  onRetry: () => void;
  render: (data: T) => VNodeChild;
}

/** 把 `LoadState` 渲染成 StatePanel（加载/空/失败）或真实内容（有数据）。 */
export function renderLoadState<T>(state: LoadState<T>, options: RenderOptions<T>): VNodeChild {
  switch (state.status) {
    case "loading":
      return h(StatePanel, {
        variant: "loading",
        title: "正在加载…",
        description: "正在获取最新数据，请稍候。",
        rows: options.rows ?? 3,
      });
    case "empty":
      return h(StatePanel, {
        variant: "empty",
        title: options.empty,
        description: options.emptyDescription ?? "",
      });
    case "error":
      return h(StatePanel, {
        variant: "error",
        title: "加载失败",
        description: formatUserErrorMessage(state.message, state.code, "请求失败，请稍后重试"),
        actionLabel: state.retryable ? "重试" : "",
        // F5/O5 修复：StatePanel 的 emit 名是 `action`（Vue 里对应 prop `onAction`）。
        // 这里过去漏了连线：按钮渲染出来但点了没反应。`retryable === false` 时
        // `actionLabel` 为空、按钮不渲染，因此这个回调不会被用到，行为不变。
        onAction: options.onRetry,
      });
    default:
      return options.render(state.data);
  }
}

/** 分页控件的统一文案（列表页复用）。 */
export function pageSummary(page: number, size: number, total: number): string {
  if (total === 0) {
    return "共 0 条";
  }
  const from = (page - 1) * size + 1;
  const to = Math.min(total, page * size);
  return `第 ${from}—${to} 条，共 ${total} 条`;
}
