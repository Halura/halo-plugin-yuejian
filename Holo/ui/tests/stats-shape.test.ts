/**
 * F02 验证：`GET O/stats` 响应形状校验（前端防御层）与 UX-05 统计展示。
 *
 * 【测试范围】
 * 1. `statsDataIssue()`：契约 OkStats.data 的平铺形状、必填 non-empty periodKey、合法 mode；
 * 2. 旧实现（data 直接是 CR 模型：{apiVersion,kind,metadata,spec}）必须被识别为结构非法；
 * 3. `getStats()`：合法响应当成功能取到 periodKey；非法响应抛 CLIENT_BAD_RESPONSE，
 *    使 stats-page 进入错误态、发布按钮保持禁用，不会把 undefined 当 sourceRef 发写请求；
 * 4. UX-05：`formatStatsPeriod()` 四周期与跨年/跨月/非法键回退，以及 `StatsPage`
 *    自然语言周期与 `readSummary` 书目列表展示（空书名显示「书名暂缺」，不出现 entryId）。
 *
 * 【反作弊与诚实边界】
 * - 本测试证明了：前端在读取统计响应时会做局部运行时校验，而不是用类型断言强行放行；
 *   也证明了造成 F02 的那个“错误形状”会被识别（回归护栏）。
 * - 本测试不能证明：真实 Halo 实例返回的 body（那需要隔离实例上的真实 HTTP，
 *   属 T0/T8 验收范围）；也不代表发布链路本身的权限与冲突语义。
 */

import { afterEach, describe, expect, it, vi } from "vitest";
import * as api from "../src/shared/api";
import { getStats, statsDataIssue } from "../src/shared/api";
import {
  BOOK_TITLE_PLACEHOLDER,
  formatBucketLabel,
  formatChineseDateTime,
  formatStatsPeriod,
} from "../src/shared/format";
import { isYuejianApiError } from "../src/shared/http";

type AnyVNode = { type: unknown; props?: Record<string, unknown>; children?: unknown };

const meta = { requestId: "r-shape", fetchedAt: "2026-10-23T00:00:00Z", stale: false };

function textOf(node: unknown): string {
  const parts: string[] = [];
  const walk = (current: unknown): void => {
    if (!current || typeof current !== "object") {
      return;
    }
    const vnode = current as AnyVNode;
    const children = vnode.children;
    if (Array.isArray(children)) {
      children.forEach(walk);
    } else if (children && typeof children === "object") {
      walk(children);
    } else if (typeof children === "string") {
      parts.push(children);
    }
  };
  walk(node);
  return parts.join(" ");
}

async function flush(rounds = 12): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await Promise.resolve();
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

/** 服务端修复后的真实形状（field 顺序不影响断言）。 */
function flatStats(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    mode: "weekly",
    periodKey: "2026-W42",
    periodStart: "2026-10-12T00:00:00Z",
    periodEnd: "2026-10-18T15:59:59Z",
    totalReadSeconds: 3725,
    readDays: 3,
    dayAverageReadSeconds: 1241,
    fetchedAt: "2026-10-19T01:02:03Z",
    buckets: [{ key: "2026-10-12", readSeconds: 1800, readCount: 2 }],
    readSummary: [
      {
        entryId: "e-" + "a".repeat(64),
        title: "测试书",
        author: "作者",
        coverUrl: "https://example.com/c.jpg",
        readSeconds: 1800,
        progressPercent: 66,
      },
    ],
    categories: [{ category: "文学", readSeconds: 1800, readCount: 2 }],
    ...overrides,
  };
}

/** F02 修复前的实际响应形状：data = Halo CR 模型。 */
function legacyNestedStats(): Record<string, unknown> {
  return {
    apiVersion: "uc.api.yuejian.tuchuan.xyz/v1alpha1",
    kind: "YuejianReadingStats",
    metadata: { name: "s-0123456789abcdef" },
    spec: { mode: "weekly", periodKey: "2026-W42", totalReadSeconds: 3725 },
  };
}

describe("statsDataIssue：形状校验", () => {
  it("合法平铺响应（四周期通用的完整字段）不报问题", () => {
    expect(statsDataIssue(flatStats(), "weekly")).toBeNull();
  });

  it("overall 允许 periodStart/periodEnd 为 null，也允许桶/摘要/分类缺失（不编造零值）", () => {
    const overall = flatStats({
      mode: "overall",
      periodKey: "overall-current",
      periodStart: null,
      periodEnd: null,
      totalReadSeconds: null,
      readDays: null,
      dayAverageReadSeconds: null,
      buckets: null,
      readSummary: null,
      categories: null,
    });
    expect(statsDataIssue(overall, "overall")).toBeNull();
  });

  it("旧实现形状（data={apiVersion,kind,metadata,spec}）必须被判为非法（F02 回归护栏）", () => {
    const issue = statsDataIssue(legacyNestedStats(), "weekly");
    expect(issue).not.toBeNull();
    expect(issue).toContain("嵌套");
  });

  it("data 不是对象、为 null 或数组时报问题", () => {
    expect(statsDataIssue(null)).not.toBeNull();
    expect(statsDataIssue("weekly")).not.toBeNull();
    expect(statsDataIssue([])).not.toBeNull();
  });

  it("periodKey 缺失 / 空字符串 / 非字符串 都被拒绝", () => {
    expect(statsDataIssue(flatStats({ periodKey: undefined }))).toContain("periodKey");
    expect(statsDataIssue(flatStats({ periodKey: "   " }))).toContain("periodKey");
    expect(statsDataIssue(flatStats({ periodKey: 42 }))).toContain("periodKey");
  });

  it("mode 非法或与请求周期不一致时拒绝（防止把别的周期发出去）", () => {
    expect(statsDataIssue(flatStats({ mode: "daily" }), "weekly")).toContain("mode");
    const mismatch = statsDataIssue(flatStats({ mode: "monthly" }), "weekly");
    expect(mismatch).toContain("不一致");
  });

  it("契约字段类型不合时拒绝：总数非整数、buckets 非数组、桶缺 key", () => {
    expect(statsDataIssue(flatStats({ totalReadSeconds: "3725" }))).toContain(
      "totalReadSeconds",
    );
    expect(statsDataIssue(flatStats({ buckets: {} }))).toContain("buckets");
    expect(statsDataIssue(flatStats({ buckets: [{ readSeconds: 1, readCount: 1 }] }))).toContain(
      "buckets[].key",
    );
  });
});

describe("getStats：读取即校验（不发写请求的前置防线）", () => {
  const originalFetch = globalThis.fetch;

  afterEach(() => {
    globalThis.fetch = originalFetch;
    vi.restoreAllMocks();
  });

  function stubFetch(body: unknown, status = 200): void {
    globalThis.fetch = vi.fn(
      async () =>
        new Response(JSON.stringify(body), {
          status,
          headers: { "Content-Type": "application/json" },
        }),
    ) as unknown as typeof fetch;
  }

  it("合法响应：data.periodKey 能直接作为发布 sourceRef", async () => {
    stubFetch({ data: flatStats(), meta: { requestId: "r-1", stale: false } });

    const { data } = await getStats("weekly", { csrfToken: "t" });

    expect(data.periodKey).toBe("2026-W42");
    expect(data.periodKey.trim()).not.toBe("");
  });

  it("旧实现响应（data=CR 模型）→ 抛 CLIENT_BAD_RESPONSE，不会返回可用的 periodKey", async () => {
    stubFetch({ data: legacyNestedStats(), meta: { requestId: "r-2", stale: false } });

    await expect(getStats("weekly", { csrfToken: "t" })).rejects.toSatisfy(
      (error: unknown) => isYuejianApiError(error) && error.code === "CLIENT_BAD_RESPONSE",
    );
  });

  it("缺 periodKey 的负向 fixture → 拒绝，发布按钮因此保持禁用且不发写请求", async () => {
    const { periodKey: _dropped, ...withoutPeriodKey } = flatStats();
    stubFetch({ data: withoutPeriodKey, meta: { requestId: "r-3", stale: false } });

    await expect(getStats("weekly", { csrfToken: "t" })).rejects.toSatisfy(
      (error: unknown) =>
        isYuejianApiError(error) &&
        error.code === "CLIENT_BAD_RESPONSE" &&
        error.message.includes("periodKey"),
    );
    // 只发生了这一次统计读取；没有发生任何 JSON 写请求（POST/PUT）。
    expect(globalThis.fetch).toHaveBeenCalledTimes(1);
  });
});

describe("UX-05 formatStatsPeriod：统计周期自然语言展示", () => {
  it("weekly 正确换算为 ISO 周一至周日（含 2026-W45 与跨月周）", () => {
    expect(formatStatsPeriod("weekly", "2026-W45")).toBe("2026年11月2日—11月8日");
    expect(formatStatsPeriod("weekly", "2026-W44")).toBe("2026年10月26日—11月1日");
    expect(formatStatsPeriod("weekly", "2026-W42")).toBe("2026年10月12日—10月18日");
  });

  it("weekly 正确处理 ISO 跨年周（2020-W53、2021-W01、2019-W01）", () => {
    expect(formatStatsPeriod("weekly", "2020-W53")).toBe("2020年12月28日—2021年1月3日");
    expect(formatStatsPeriod("weekly", "2021-W01")).toBe("2021年1月4日—1月10日");
    expect(formatStatsPeriod("weekly", "2019-W01")).toBe("2018年12月31日—2019年1月6日");
  });

  it("monthly / annually / overall 返回对应自然语言周期", () => {
    expect(formatStatsPeriod("monthly", "2026-11")).toBe("2026年11月");
    expect(formatStatsPeriod("monthly", "2026-01")).toBe("2026年1月");
    expect(formatStatsPeriod("annually", "2026")).toBe("2026年");
    expect(formatStatsPeriod("overall", "overall-current")).toBe("累计阅读");
  });

  it("非法/缺失 periodKey 或未知 mode 回退到中文周期名，绝不直出原始标识且不抛异常", () => {
    const weeklyBad = formatStatsPeriod("weekly", "2025-W53");
    expect(weeklyBad).toContain("周");
    expect(weeklyBad).not.toContain("2025-W53");

    const weeklyMissing = formatStatsPeriod("weekly", "");
    expect(weeklyMissing).toContain("周");

    const monthlyBad = formatStatsPeriod("monthly", "2026-13");
    expect(monthlyBad).toContain("月");
    expect(monthlyBad).not.toContain("2026-13");

    const annuallyBad = formatStatsPeriod("annually", "bad-year");
    expect(annuallyBad).toContain("年");
    expect(annuallyBad).not.toContain("bad-year");

    const overallBad = formatStatsPeriod("overall", "weird-key");
    expect(overallBad).toContain("累计");
    expect(overallBad).not.toContain("weird-key");

    const unknownMode = formatStatsPeriod("daily", "2026-11-13");
    expect(unknownMode).not.toContain("daily");
    expect(unknownMode).not.toContain("2026-11-13");

    expect(() => formatStatsPeriod(null, undefined)).not.toThrow();
    expect(formatStatsPeriod(null, undefined)).not.toBe("");
  });
});

describe("UX-05 StatsPage：自然语言周期与 readSummary 书目列表", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("statsSummary 显示自然语言周期且不显示原始 periodKey；readSummary 显示真实书名、空书名占位且不出现 entryId", async () => {
    const entryA = "e-" + "1".repeat(64);
    const entryB = "e-" + "2".repeat(64);
    vi.spyOn(api, "getStats").mockResolvedValue({
      data: flatStats({
        mode: "weekly",
        periodKey: "2026-W45",
        readSummary: [
          {
            entryId: entryA,
            title: "三体",
            author: "刘慈欣",
            coverUrl: null,
            readSeconds: 3690,
            progressPercent: 80,
          },
          {
            entryId: entryB,
            title: "   ",
            author: null,
            coverUrl: null,
            readSeconds: 89,
            progressPercent: null,
          },
        ],
      }),
      meta,
    } as never);
    vi.spyOn(api, "listPublicSummaries").mockResolvedValue({
      data: { items: [], page: 1, size: 20, total: 0 },
      meta,
    } as never);
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue({
      data: { items: [], page: 1, size: 20, total: 0 },
      meta,
    } as never);

    const { StatsPage } = await import("../src/reading/features/stats-page");
    const setupFn = StatsPage.setup as unknown as (
      props: unknown,
      ctx: unknown,
    ) => () => unknown;
    const render = setupFn({ owner: { csrfToken: "t" } }, {
      emit: vi.fn(),
      attrs: {},
      slots: {},
      expose: () => {},
    });
    await flush();

    const text = textOf(render());
    expect(text).toContain("2026年11月2日—11月8日");
    expect(text).not.toContain("周期 2026-W45");
    expect(text).not.toContain("2026-W45");

    expect(text).toContain("三体");
    expect(text).toContain("刘慈欣");
    expect(text).toContain("62 分钟");
    expect(text).toContain("80%");

    expect(text).toContain(BOOK_TITLE_PLACEHOLDER);
    expect(text).toContain("1 分钟");
    expect(text).not.toContain(entryA);
    expect(text).not.toContain(entryB);
    expect(text).not.toContain("进度 0%");
  });
});

describe("UX-04 评审：统计分桶标签人类可读", () => {
  it("epoch 秒转日期/年月，日期键与月键直读，无法识别原样返回", () => {
    expect(formatBucketLabel("1794153600", "weekly")).toMatch(/^\d{1,2}月\d{1,2}日$/);
    expect(formatBucketLabel("1794153600", "annually")).toMatch(/^\d{4}年\d{1,2}月$/);
    expect(formatBucketLabel("2026-10-12", "weekly")).toBe("10月12日");
    expect(formatBucketLabel("2026-10", "monthly")).toBe("2026年10月");
    expect(formatBucketLabel("unknown")).toBe("unknown");
    expect(formatBucketLabel("")).toBe("");
  });

  it("ISO 时间转中文日期时间，空值/非法值返回空串", () => {
    expect(formatChineseDateTime("2026-06-07T08:12:36Z")).toMatch(/^\d{4}年\d{1,2}月\d{1,2}日 \d{2}:\d{2}$/);
    expect(formatChineseDateTime("bad")).toBe("");
    expect(formatChineseDateTime(null)).toBe("");
    expect(formatChineseDateTime(undefined)).toBe("");
  });
});
