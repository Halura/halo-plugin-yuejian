/**
 * B08 验证一：请求时序控制、乱序防覆盖与四态可见渲染测试
 *
 * 【测试范围】
 * 1. RequestSequencer：同一 key 连续发起的请求，前请求立即被中止 (aborted)，只有最新请求为 current。
 * 2. 过时响应/慢请求不覆盖新输入（用真实 setTimeout 异步延迟与乱序响应构造竞态实测）。
 * 3. 乱序异常隔离：迟到的慢请求异常不会冲掉更新的成功状态；迟到的慢请求成功不会覆盖更新的错误状态。
 * 4. errorState 异常收敛：标准 YuejianApiError 与非标准异常的安全规范化。
 * 5. renderLoadState 可见性渲染（反静默空白）：
 *    - error 态：渲染 StatePanel(variant="error", title="加载失败", description, actionLabel)；
 *    - loading 态：渲染 StatePanel(variant="loading") 骨架；
 *    - empty 态：渲染 StatePanel(variant="empty", title)；
 *    - 无论何种异常均严禁输出 null / undefined / 空白。
 *
 * 【反作弊与诚实边界说明】
 * - 本测试证明了：
 *   a) createLoader 和 RequestSequencer 在遭遇真实 JavaScript 事件循环乱序返回时，
 *      通过单调递增 token id 与 AbortController 严格过滤过期响应，保证界面状态只反映最新操作；
 *   b) renderLoadState 在 error 态下始终输出完整的 Vue VNode 树结构，保证用户可见失败提示与重试入口；
 *   c) 错误收敛函数在遇到任意非预期对象时都不会崩溃抛出，而是安全降级为可重试错误态。
 * - 本测试不能证明：
 *   a) 真实网络环境下网关的 TCP 重传和 HTTP/2 多路复用排队；
 *   b) 浏览器在慢网下渲染真实 CSS 动画骨架屏的帧率表现。
 */

import { describe, expect, it, vi } from "vitest";
import type { VNode } from "vue";
import {
  createLoader,
  errorState,
  pageSummary,
  renderLoadState,
  type LoadState,
} from "../src/reading/features/loadable";
import { StatePanel } from "../src/reading/components/state-panel";
import {
  formatUserErrorMessage,
  UPSTREAM_UNAVAILABLE_MESSAGE,
} from "../src/shared/format";
import {
  RequestAbortedError,
  RequestSequencer,
  YuejianApiError,
  type RequestToken,
} from "../src/shared/http";

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

describe("Area 4: RequestSequencer 请求时序与中止控制器", () => {
  it("同 key 新请求立即使先前的 token 中止并失效", () => {
    const sequencer = new RequestSequencer();
    const token1 = sequencer.begin("search-query");

    expect(token1.id).toBe(1);
    expect(token1.signal.aborted).toBe(false);
    expect(sequencer.isCurrent("search-query", token1)).toBe(true);

    // 快速发起第二次请求（如用户快速输入下一个字符）
    const token2 = sequencer.begin("search-query");

    expect(token2.id).toBe(2);
    expect(token2.signal.aborted).toBe(false);
    expect(sequencer.isCurrent("search-query", token2)).toBe(true);

    // token1 必须已被中止且不再被认定为 current
    expect(token1.signal.aborted).toBe(true);
    expect(sequencer.isCurrent("search-query", token1)).toBe(false);
  });

  it("不同 key 的请求互不影响独立运作", () => {
    const sequencer = new RequestSequencer();
    const tokenShelf = sequencer.begin("shelf");
    const tokenNotes = sequencer.begin("notes");

    expect(sequencer.isCurrent("shelf", tokenShelf)).toBe(true);
    expect(sequencer.isCurrent("notes", tokenNotes)).toBe(true);
    expect(tokenShelf.signal.aborted).toBe(false);
    expect(tokenNotes.signal.aborted).toBe(false);

    // 释放 notes，shelf 依然有效
    sequencer.finish("notes", tokenNotes);
    expect(sequencer.isCurrent("notes", tokenNotes)).toBe(false);
    expect(sequencer.isCurrent("shelf", tokenShelf)).toBe(true);
  });

  it("cancel 与 cancelAll 正确中止在途请求并清理追踪", () => {
    const sequencer = new RequestSequencer();
    const t1 = sequencer.begin("key1");
    const t2 = sequencer.begin("key2");

    sequencer.cancel("key1");
    expect(t1.signal.aborted).toBe(true);
    expect(sequencer.isCurrent("key1", t1)).toBe(false);
    expect(sequencer.isCurrent("key2", t2)).toBe(true);

    sequencer.cancelAll();
    expect(t2.signal.aborted).toBe(true);
    expect(sequencer.isCurrent("key2", t2)).toBe(false);
  });
});

describe("Area 4: createLoader 乱序并发真实时间对抗（慢请求不覆盖新输入）", () => {
  it("慢响应（50ms）后到达，绝不覆盖先到达的快响应（15ms）数据", async () => {
    const sequencer = new RequestSequencer();
    const loader = createLoader<string>(sequencer, (d) => d.length === 0);

    // 1. 发起慢请求 A（先发起，但耗时 50ms）
    const slowRun = loader.load("query:search", async (token: RequestToken) => {
      await sleep(50);
      if (token.signal.aborted) {
        throw new RequestAbortedError();
      }
      return "SLOW_OLD_RESULT";
    });

    // 2. 稍微延迟 10ms 后，发起快请求 B（后发起，但耗时仅 15ms，将在 ~25ms 完成）
    await sleep(10);
    const fastRun = loader.load("query:search", async (token: RequestToken) => {
      await sleep(15);
      if (token.signal.aborted) {
        throw new RequestAbortedError();
      }
      return "FAST_NEW_RESULT";
    });

    // 3. 等待快请求完成
    await fastRun;
    expect(loader.state.value).toEqual({
      status: "ready",
      data: "FAST_NEW_RESULT",
    });

    // 4. 等待慢请求彻底完成（到 ~60ms）
    await slowRun;

    // 5. 核心断言：loader.state.value 必须依然是 FAST_NEW_RESULT，绝不能被 SLOW_OLD_RESULT 冲掉！
    expect(loader.state.value).toEqual({
      status: "ready",
      data: "FAST_NEW_RESULT",
    });
  });

  it("慢失败（50ms 抛错）后到达，绝不冲掉先到达的快成功状态", async () => {
    const sequencer = new RequestSequencer();
    const loader = createLoader<string>(sequencer, (d) => d.length === 0);

    // 慢请求抛错
    const slowFailing = loader.load("query:shelf", async () => {
      await sleep(50);
      throw new YuejianApiError({
        code: "INTERNAL_ERROR",
        status: 500,
        retryable: true,
        requestId: "r-500",
        message: "旧请求失败",
      });
    });

    await sleep(10);
    // 快请求成功
    const fastSucceeding = loader.load("query:shelf", async () => {
      await sleep(15);
      return "SUCCESS_DATA";
    });

    await fastSucceeding;
    expect(loader.state.value).toEqual({
      status: "ready",
      data: "SUCCESS_DATA",
    });

    await slowFailing;

    // 慢请求的 500 异常被抛弃，状态保持 SUCCESS_DATA
    expect(loader.state.value).toEqual({
      status: "ready",
      data: "SUCCESS_DATA",
    });
  });

  it("慢成功（50ms）后到达，绝不冲掉更新的快失败状态", async () => {
    const sequencer = new RequestSequencer();
    const loader = createLoader<string>(sequencer, (d) => d.length === 0);

    // 慢请求成功
    const slowSucceeding = loader.load("query:stats", async () => {
      await sleep(50);
      return "OLD_STATS";
    });

    await sleep(10);
    // 快请求失败（404）
    const fastFailing = loader.load("query:stats", async () => {
      await sleep(15);
      throw new YuejianApiError({
        code: "NOT_FOUND",
        status: 404,
        retryable: false,
        requestId: "r-404",
        message: "统计不存在",
      });
    });

    await fastFailing;
    expect(loader.state.value.status).toBe("error");

    await slowSucceeding;

    // 保持最新的 error 态，旧的 slowSucceeding 被丢弃
    expect(loader.state.value.status).toBe("error");
    if (loader.state.value.status === "error") {
      expect(loader.state.value.code).toBe("NOT_FOUND");
    }
  });
});

describe("Area 5: errorState 异常收敛函数", () => {
  it("对 YuejianApiError 提取契约结构", () => {
    const apiError = new YuejianApiError({
      code: "PUBLICATION_BLOCKED",
      status: 409,
      retryable: false,
      requestId: "r-pub",
      message: "所属书籍未发布",
    });

    const state = errorState(apiError);
    expect(state).toEqual({
      status: "error",
      message: "所属书籍未发布",
      code: "PUBLICATION_BLOCKED",
      retryable: false,
    });
  });

  it("对未知异常安全提供兜底文案并标记可重试", () => {
    const state = errorState("something went wrong");
    expect(state).toEqual({
      status: "error",
      message: "请求失败，请稍后重试",
      code: null,
      retryable: true,
    });
  });
});

describe("Area 5: renderLoadState 四态渲染（反静默空白保证）", () => {
  const dummyOptions = {
    empty: "暂无数据",
    emptyDescription: "请稍后查看",
    rows: 4,
    onRetry: vi.fn(),
    render: (data: string) => `Data: ${data}`,
  };

  it("error 态（retryable=true）：必须渲染 StatePanel 错误态，含重试按钮，严禁输出空白", () => {
    const errState: LoadState<string> = {
      status: "error",
      message: "加载失败：网络超时",
      code: "UPSTREAM_TIMEOUT",
      retryable: true,
    };

    const vnode = renderLoadState(errState, dummyOptions) as VNode;
    expect(vnode).toBeDefined();
    expect(vnode).not.toBeNull();
    expect(vnode.type).toBe(StatePanel);
    expect(vnode.props?.variant).toBe("error");
    expect(vnode.props?.title).toBe("加载失败");
    expect(vnode.props?.description).toBe("加载失败：网络超时");
    expect(vnode.props?.actionLabel).toBe("重试");
  });

  it("error 态（retryable=false）：渲染 StatePanel 错误态，actionLabel 为空，仍可见", () => {
    const nonRetryableState: LoadState<string> = {
      status: "error",
      message: "无权访问此内容",
      code: "OWNER_REQUIRED",
      retryable: false,
    };

    const vnode = renderLoadState(nonRetryableState, dummyOptions) as VNode;
    expect(vnode).toBeDefined();
    expect(vnode.type).toBe(StatePanel);
    expect(vnode.props?.variant).toBe("error");
    expect(vnode.props?.title).toBe("加载失败");
    expect(vnode.props?.description).toBe("无权访问此内容");
    expect(vnode.props?.actionLabel).toBe("");
  });

  it("loading 态：渲染 StatePanel 骨架态，指定 rows，严禁输出空白", () => {
    const loadingState: LoadState<string> = { status: "loading" };
    const vnode = renderLoadState(loadingState, dummyOptions) as VNode;

    expect(vnode).toBeDefined();
    expect(vnode.type).toBe(StatePanel);
    expect(vnode.props?.variant).toBe("loading");
    expect(vnode.props?.title).toBe("正在加载…");
    expect(vnode.props?.rows).toBe(4);
  });

  it("empty 态：渲染 StatePanel 空数据态，显示 empty 标题与描述，严禁输出空白", () => {
    const emptyState: LoadState<string> = { status: "empty" };
    const vnode = renderLoadState(emptyState, dummyOptions) as VNode;

    expect(vnode).toBeDefined();
    expect(vnode.type).toBe(StatePanel);
    expect(vnode.props?.variant).toBe("empty");
    expect(vnode.props?.title).toBe("暂无数据");
    expect(vnode.props?.description).toBe("请稍后查看");
  });

  it("ready 态：正常调用 render 渲染数据", () => {
    const readyState: LoadState<string> = { status: "ready", data: "hello" };
    const result = renderLoadState(readyState, dummyOptions);
    expect(result).toBe("Data: hello");
  });
});

describe("pageSummary 分页文本辅助", () => {
  it("总数 0 时提示共 0 条", () => {
    expect(pageSummary(1, 20, 0)).toBe("共 0 条");
  });

  it("正向区间计算", () => {
    expect(pageSummary(1, 10, 25)).toBe("第 1—10 条，共 25 条");
    expect(pageSummary(2, 10, 25)).toBe("第 11—20 条，共 25 条");
    expect(pageSummary(3, 10, 25)).toBe("第 21—25 条，共 25 条");
  });
});

describe("R2-04: formatUserErrorMessage 与四态错误脱敏", () => {
  it("遇到 SKILL_UPGRADE_REQUIRED 或 Skill 升级提示时统一隐藏为服务暂不可用", () => {
    expect(
      formatUserErrorMessage(
        "微信读书 Skill 有新版本，请参考 SKILL.md 升级（upgrade_url: https://internal.example）",
        "SKILL_UPGRADE_REQUIRED",
      ),
    ).toBe(UPSTREAM_UNAVAILABLE_MESSAGE);
    expect(
      formatUserErrorMessage("服务提示：upgrade_info 需要处理", "UPSTREAM_FAILED"),
    ).toBe(UPSTREAM_UNAVAILABLE_MESSAGE);
    expect(
      formatUserErrorMessage("请升级 skill 后再试"),
    ).toBe(UPSTREAM_UNAVAILABLE_MESSAGE);
  });

  it("剥离末尾（ERROR_CODE）原始错误码，同时保留可读中文业务提示", () => {
    expect(formatUserErrorMessage("上游拉取章节失败（UPSTREAM_FAILED）")).toBe("上游拉取章节失败");
    expect(formatUserErrorMessage("请求失败 (INTERNAL_ERROR)")).toBe("请求失败");
    expect(formatUserErrorMessage("所属书籍未发布", "PUBLICATION_BLOCKED")).toBe("所属书籍未发布");
    expect(formatUserErrorMessage("", "UNKNOWN_ERR", "默认兜底")).toBe("默认兜底");
  });

  it("errorState 与 renderLoadState 对 SKILL_UPGRADE_REQUIRED 不泄露原始错误细节", () => {
    const err = new YuejianApiError({
      code: "SKILL_UPGRADE_REQUIRED",
      status: 503,
      retryable: true,
      requestId: "r-skill-1",
      message: "微信读书 Skill 有新版本，详见 SKILL.md（upgrade_url: https://example.com）",
    });
    const state = errorState(err);
    expect(state).toEqual({
      status: "error",
      message: UPSTREAM_UNAVAILABLE_MESSAGE,
      code: "SKILL_UPGRADE_REQUIRED",
      retryable: true,
    });

    const vnode = renderLoadState(
      {
        status: "error",
        message: "微信读书 Skill 有新版本（SKILL_UPGRADE_REQUIRED）",
        code: "SKILL_UPGRADE_REQUIRED",
        retryable: true,
      },
      { empty: "空", onRetry: vi.fn(), render: () => null },
    ) as VNode;
    expect(vnode.props?.description).toBe(UPSTREAM_UNAVAILABLE_MESSAGE);
  });
});
