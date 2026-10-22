/**
 * F02 验证：`GET O/stats` 响应形状校验（前端防御层）。
 *
 * 【测试范围】
 * 1. `statsDataIssue()`：契约 OkStats.data 的平铺形状、必填 non-empty periodKey、合法 mode；
 * 2. 旧实现（data 直接是 CR 模型：{apiVersion,kind,metadata,spec}）必须被识别为结构非法；
 * 3. `getStats()`：合法响应当成功能取到 periodKey；非法响应抛 CLIENT_BAD_RESPONSE，
 *    使 stats-page 进入错误态、发布按钮保持禁用，不会把 undefined 当 sourceRef 发写请求。
 *
 * 【反作弊与诚实边界】
 * - 本测试证明了：前端在读取统计响应时会做局部运行时校验，而不是用类型断言强行放行；
 *   也证明了造成 F02 的那个“错误形状”会被识别（回归护栏）。
 * - 本测试不能证明：真实 Halo 实例返回的 body（那需要隔离实例上的真实 HTTP，
 *   属 T0/T8 验收范围）；也不代表发布链路本身的权限与冲突语义。
 */

import { afterEach, describe, expect, it, vi } from "vitest";
import { getStats, statsDataIssue } from "../src/shared/api";
import { isYuejianApiError } from "../src/shared/http";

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
