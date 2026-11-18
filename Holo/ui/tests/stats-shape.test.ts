/**
 * F02 验证：`GET O/stats` 响应形状校验（前端防御层）、UX-05 统计展示与 UI-R2（t7）渲染契约。
 *
 * 【测试范围】
 * 1. `statsDataIssue()`：契约 OkStats.data 的平铺形状、必填 non-empty periodKey、合法 mode；
 * 2. 旧实现（data 直接是 CR 模型：{apiVersion,kind,metadata,spec}）必须被识别为结构非法；
 * 3. `getStats()`：合法响应当成功能取到 periodKey；非法响应抛 CLIENT_BAD_RESPONSE，
 *    使 stats-page 进入错误态、发布按钮保持禁用，不会把 undefined 当 sourceRef 发写请求；
 * 4. UX-05：`formatStatsPeriod()` 四周期与跨年/跨月/非法键回退，以及 `StatsPage`
 *    自然语言周期与 `readSummary` 书目列表展示（空书名显示「书名暂缺」，不出现 entryId）；
 * 5. UI-R2（t7）：stats.css 作用域与令牌、05-stats.html 色板同步、4 张指标卡 + tabular-nums、
 *    垂直柱状图中文日期/真实 0/生长动画、周期 pill 切换、404 空态、访客 P/summaries 零泄漏。
 *
 * 【反作弊与诚实边界】
 * - 本测试证明了：前端在读取统计响应时会做局部运行时校验，而不是用类型断言强行放行；
 *   也证明了造成 F02 的那个“错误形状”会被识别（回归护栏）。
 * - 本测试不能证明：真实 Halo 实例返回的 body（那需要隔离实例上的真实 HTTP，
 *   属 T0/T8 验收范围）；也不代表发布链路本身的权限与冲突语义。
 */

import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { afterEach, describe, expect, it, vi } from "vitest";
import * as api from "../src/shared/api";
import { getStats, statsDataIssue } from "../src/shared/api";
import {
  BOOK_TITLE_PLACEHOLDER,
  formatBucketLabel,
  formatChineseDateTime,
  formatStatsPeriod,
} from "../src/shared/format";
import { isYuejianApiError, YuejianApiError } from "../src/shared/http";
import { BarChart } from "../src/reading/components/bar-chart";

type AnyVNode = { type: unknown; props?: Record<string, unknown>; children?: unknown };

const meta = { requestId: "r-shape", fetchedAt: "2026-10-23T00:00:00Z", stale: false };

function expandComponent(vnode: AnyVNode): unknown {
  const comp = vnode.type as { setup?: (props: Record<string, unknown>, ctx: unknown) => () => unknown; props?: Record<string, { default?: unknown }> } | null;
  if (!comp || typeof comp !== "object" || typeof comp.setup !== "function") {
    return null;
  }
  const resolvedProps: Record<string, unknown> = { ...(vnode.props ?? {}) };
  if (comp.props) {
    for (const [k, def] of Object.entries(comp.props)) {
      if (resolvedProps[k] === undefined && def && typeof def === "object" && "default" in def) {
        resolvedProps[k] = typeof def.default === "function" ? (def.default as () => unknown)() : def.default;
      }
    }
  }
  const render = comp.setup(resolvedProps, { emit: () => {}, attrs: {}, slots: {}, expose: () => {} });
  return typeof render === "function" ? render() : null;
}

function textOf(node: unknown): string {
  const parts: string[] = [];
  const walk = (current: unknown): void => {
    if (typeof current === "string") {
      parts.push(current);
      return;
    }
    if (!current || typeof current !== "object") {
      return;
    }
    const vnode = current as AnyVNode;
    const expanded = expandComponent(vnode);
    if (expanded) {
      walk(expanded);
      return;
    }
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

function findAll(root: unknown, predicate: (node: AnyVNode) => boolean): AnyVNode[] {
  const found: AnyVNode[] = [];
  const walk = (current: unknown): void => {
    if (!current || typeof current !== "object") {
      return;
    }
    const vnode = current as AnyVNode;
    if (predicate(vnode)) {
      found.push(vnode);
    }
    const expanded = expandComponent(vnode);
    if (expanded) {
      walk(expanded);
      return;
    }
    const children = vnode.children;
    if (Array.isArray(children)) {
      children.forEach(walk);
    } else if (children && typeof children === "object") {
      walk(children);
    }
  };
  walk(root);
  return found;
}

function classListOf(node: AnyVNode): string[] {
  const raw = node.props?.class;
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

  it("R2-03：overall 模式按年份输出 YYYY年，不显示 1月1日", () => {
    expect(formatBucketLabel("2025-01-01", "overall")).toBe("2025年");
    expect(formatBucketLabel("2026-10-12", "overall")).toBe("2026年");
    expect(formatBucketLabel("2026-10", "overall")).toBe("2026年");
    expect(formatBucketLabel("2024", "overall")).toBe("2024年");
    expect(formatBucketLabel(String(new Date(2025, 0, 1).getTime()), "overall")).toBe("2025年");
    expect(
      formatBucketLabel(String(Math.floor(new Date(2026, 0, 1).getTime() / 1000)), "overall"),
    ).toBe("2026年");
    // 其他周期格式不变
    expect(formatBucketLabel("2026-10-12", "monthly")).toBe("10月12日");
    expect(formatBucketLabel("2026-10", "annually")).toBe("2026年10月");
  });

  it("ISO 时间转中文日期时间，空值/非法值返回空串", () => {
    expect(formatChineseDateTime("2026-06-07T08:12:36Z")).toMatch(/^\d{4}年\d{1,2}月\d{1,2}日 \d{2}:\d{2}$/);
    expect(formatChineseDateTime("bad")).toBe("");
    expect(formatChineseDateTime(null)).toBe("");
    expect(formatChineseDateTime(undefined)).toBe("");
  });
});

describe("UI-R2（t7）阅读足迹样式、垂直柱状图、周期切换与访客隔离", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("stats.css 严格限定在 .yuejian-root，消费全局令牌、支持断点与 reduced-motion", () => {
    const css = readFileSync(
      resolve(import.meta.dirname, "../src/reading/features/stats.css"),
      "utf8",
    );
    const withoutComments = css.replace(/\/\*[\s\S]*?\*\//g, "");
    const lines = withoutComments
      .split("\n")
      .map((l) => l.trim())
      .filter((l) => l.startsWith(".yuejian-"));
    expect(lines.length).toBeGreaterThan(0);
    for (const line of lines) {
      expect(line.startsWith(".yuejian-root")).toBe(true);
    }

    expect(css).not.toMatch(/^\s*--yuejian-/m);
    expect(css.toLowerCase()).not.toContain("#2563eb");
    expect(css.toLowerCase()).not.toContain("#3b82f6");
    expect(css.toLowerCase()).not.toContain("#60a5fa");
    expect(css.toLowerCase()).not.toContain("#7c3aed");
    expect(css).not.toContain("halo-site-navbar");

    expect(css).toContain("var(--yuejian-accent-ink)");
    expect(css).toContain("var(--yuejian-accent-soft)");
    expect(css).toContain("tabular-nums");
    expect(css).toContain("yuejian-stats-bar-grow");
    expect(css).toContain("@media (max-width: 1023px)");
    expect(css).toContain("@media (max-width: 640px)");
    expect(css).toContain("@media (max-width: 375px)");
    expect(css).toContain("prefers-reduced-motion: reduce");
  });

  it("05-stats.html 设计稿已同步绿系令牌，不含旧蓝/紫硬编码主色", () => {
    const html = readFileSync(
      resolve(import.meta.dirname, "../../docs/design/ui-refresh/05-stats.html"),
      "utf8",
    );
    expect(html).toContain("#50e3c2");
    expect(html).toContain("#2c5e4f");
    expect(html).toContain("--yuejian-accent-ink");
    expect(html).toContain("#047857");
    expect(html).toContain("#b45309");
    expect(html).toContain("#b91c1c");
    expect(html.toLowerCase()).not.toContain("#2563eb");
    expect(html.toLowerCase()).not.toContain("#3b82f6");
    expect(html.toLowerCase()).not.toContain("#60a5fa");
    expect(html.toLowerCase()).not.toContain("#7c3aed");
  });

  it("BarChart 渲染垂直柱状图：中文日期横轴、高度比例、生长动画类，真实 0 显示 0 高度", () => {
    const setupFn = BarChart.setup as unknown as (
      props: { bars: Array<{ label: string; value: number }>; unit?: string; summary?: string },
      ctx: unknown,
    ) => () => unknown;
    const render = setupFn(
      {
        bars: [
          { label: "11月9日", value: 60 },
          { label: "11月10日", value: 0 },
          { label: "11月11日", value: 30 },
        ],
        unit: "分钟",
        summary: "本周共 90 分钟，分 3 个时间桶。",
      },
      { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} },
    );
    const vnode = render();

    const cols = findAll(vnode, (n) => classListOf(n).includes("yuejian-stats__chart-col"));
    expect(cols).toHaveLength(3);
    expect(textOf(cols[0])).toContain("11月9日");
    expect(textOf(cols[1])).toContain("0分钟");
    expect(textOf(cols[1])).toContain("11月10日");

    const fills = findAll(vnode, (n) => classListOf(n).includes("yuejian-stats__chart-fill"));
    expect(fills).toHaveLength(3);
    expect(classListOf(fills[0])).toContain("is-animated");
    expect((fills[0].props?.style as Record<string, string>).height).toBe("100%");
    expect(classListOf(fills[1])).toContain("is-zero");
    expect((fills[1].props?.style as Record<string, string>).height).toBe("0%");
    expect((fills[2].props?.style as Record<string, string>).height).toBe("50%");

    expect(textOf(vnode)).toContain("本周共 90 分钟，分 3 个时间桶。");
  });

  it("主人视角：渲染 4 张 tabular-nums 指标卡、周期 pill 切换、无角色胶囊与工程黑话", async () => {
    const getStatsSpy = vi.spyOn(api, "getStats").mockImplementation(async (requestedMode) => {
      if (requestedMode === "monthly") {
        return {
          data: flatStats({
            mode: "monthly",
            periodKey: "2026-11",
            totalReadSeconds: 5400,
            readDays: 8,
            dayAverageReadSeconds: 900,
            buckets: [{ key: "2026-11-09", readSeconds: 1800, readCount: 1 }],
          }),
          meta,
        } as never;
      }
      return {
        data: flatStats({
          mode: "weekly",
          periodKey: "2026-W46",
          totalReadSeconds: 3725,
          readDays: 3,
          dayAverageReadSeconds: 1241,
          buckets: [
            { key: "2026-11-09", readSeconds: 1800, readCount: 2 },
            { key: "2026-11-10", readSeconds: 0, readCount: 0 },
          ],
        }),
        meta,
      } as never;
    });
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

    const vnode = render();
    const metricCards = findAll(vnode, (n) => classListOf(n).includes("yuejian-stats__metric-card"));
    expect(metricCards).toHaveLength(4);
    const metricValues = findAll(vnode, (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(metricValues).toHaveLength(4);
    for (const valNode of metricValues) {
      expect(classListOf(valNode)).toContain("yuejian-tabular-nums");
    }

    const rolePills = findAll(vnode, (n) => classListOf(n).includes("yuejian-role-pill"));
    expect(rolePills).toHaveLength(0);

    const initialText = textOf(vnode);
    expect(initialText).toContain("11月9日");
    expect(initialText).toContain("11月10日");
    expect(initialText).not.toContain("O 组");
    expect(initialText).not.toContain("P 组");
    expect(initialText).not.toContain("Branch B08");

    const monthPill = findAll(
      vnode,
      (n) => n.type === "button" && textOf(n).trim() === "本月",
    )[0];
    expect(monthPill).toBeDefined();
    (monthPill.props?.onClick as () => void)();
    await flush();

    expect(getStatsSpy).toHaveBeenCalledWith("monthly", { csrfToken: "t" }, expect.anything());
    const monthText = textOf(render());
    expect(monthText).toContain("2026年11月");
    expect(monthText).toContain("90 分钟");
  });

  it("404 NOT_FOUND 视为正常空态而非失败态，不显示 UNFETCHED 工程黑话", async () => {
    vi.spyOn(api, "getStats").mockRejectedValue(
      new YuejianApiError({
        code: "NOT_FOUND",
        status: 404,
        retryable: false,
        requestId: "r-404",
        message: "UNFETCHED",
      }),
    );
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

    const vnode = render();
    const text = textOf(vnode);
    expect(text).toContain("该周期还没有同步数据");
    expect(text).not.toContain("UNFETCHED");
    expect(text).not.toContain("404");
    const errorPanels = findAll(vnode, (n) => classListOf(n).includes("yuejian-state--error"));
    expect(errorPanels).toHaveLength(0);
  });

  it("访客视角（owner=null）：只调 P/summaries，不直出原始 ISO 时间、内部 ID、角色胶囊或工程黑话", async () => {
    const getStatsSpy = vi.spyOn(api, "getStats");
    const listOwnerPubsSpy = vi.spyOn(api, "listOwnerPublications");
    const listPublicSpy = vi.spyOn(api, "listPublicSummaries").mockResolvedValue({
      data: {
        items: [
          {
            publicationId: "pub-stats-secret-9527",
            mode: "weekly",
            periodStart: "2026-10-12T00:00:00Z",
            periodEnd: "2026-10-18T15:59:59Z",
            totalReadSeconds: 3600,
            readDays: 5,
            sourceFetchedAt: "2026-10-19T01:02:03Z",
            publishedAt: "2026-10-19T08:30:00Z",
          },
        ],
        page: 1,
        size: 20,
        total: 1,
      },
      meta,
    } as never);

    const { StatsPage } = await import("../src/reading/features/stats-page");
    const setupFn = StatsPage.setup as unknown as (
      props: unknown,
      ctx: unknown,
    ) => () => unknown;
    const render = setupFn({ owner: null }, {
      emit: vi.fn(),
      attrs: {},
      slots: {},
      expose: () => {},
    });
    await flush();

    expect(listPublicSpy).toHaveBeenCalledTimes(1);
    expect(getStatsSpy).not.toHaveBeenCalled();
    expect(listOwnerPubsSpy).not.toHaveBeenCalled();

    const vnode = render();
    const rolePills = findAll(vnode, (n) => classListOf(n).includes("yuejian-role-pill"));
    expect(rolePills).toHaveLength(0);

    const text = textOf(vnode);
    expect(text).toContain("本周");
    expect(text).toContain("60 分钟");
    expect(text).toContain("阅读 5 天");
    expect(text).not.toContain("2026-10-12T00:00:00Z");
    expect(text).not.toContain("2026-10-18T15:59:59Z");
    expect(text).not.toContain("2026-10-19T08:30:00Z");
    expect(text).not.toContain("pub-stats-secret-9527");
    expect(text).not.toContain("P 组");
    expect(text).not.toContain("O 组");
  });
});

describe("R2-01 / R2-02 审校修复回归：主题主色派生与统计数字过渡", () => {
  const originalRaf = globalThis.requestAnimationFrame;
  const originalCancelRaf = globalThis.cancelAnimationFrame;
  const originalMatchMedia = globalThis.matchMedia;

  afterEach(() => {
    if (originalRaf) {
      globalThis.requestAnimationFrame = originalRaf;
    } else {
      delete (globalThis as { requestAnimationFrame?: unknown }).requestAnimationFrame;
    }
    if (originalCancelRaf) {
      globalThis.cancelAnimationFrame = originalCancelRaf;
    } else {
      delete (globalThis as { cancelAnimationFrame?: unknown }).cancelAnimationFrame;
    }
    if (originalMatchMedia) {
      globalThis.matchMedia = originalMatchMedia;
    } else {
      delete (globalThis as { matchMedia?: unknown }).matchMedia;
    }
    vi.restoreAllMocks();
  });

  it("R2-01：--yuejian-accent-ink 随 --yuejian-accent 派生并保证浅/深色对比度，README 记录例外与核验结论", () => {
    const readingCss = readFileSync(
      resolve(import.meta.dirname, "../src/reading/reading.css"),
      "utf8",
    );
    expect(readingCss).toContain("--yuejian-accent: var(--link-color, var(--yuejian-fallback-link));");
    expect(readingCss).toContain(
      "--yuejian-accent-ink: color-mix(in srgb, var(--yuejian-accent) 50%, var(--yuejian-text));",
    );
    expect(readingCss).toContain(
      "--yuejian-accent-ink: color-mix(in srgb, var(--yuejian-accent) 65%, var(--yuejian-text));",
    );
    expect(readingCss).not.toContain("--yuejian-accent-ink: var(--yuejian-accent-strong);");
    expect(readingCss.toLowerCase()).not.toContain("#2563eb");

    const readme = readFileSync(
      resolve(import.meta.dirname, "../../docs/design/ui-refresh/README.md"),
      "utf8",
    );
    expect(readme).toContain("2026-11-17");
    expect(readme).toContain("例外");
    expect(readme).toContain("--yuejian-accent-strong");
    expect(readme).toContain("#ffffff");
    expect(readme).toContain("#151922");
    expect(readme).toContain("4.86:1");
    expect(readme).toContain("12.28:1");
  });

  it("R2-02：StatsPage 使用 requestAnimationFrame 在 560ms 内 easeOutCubic 过渡计数并锁定数字位宽", async () => {
    let now = 1000;
    vi.spyOn(performance, "now").mockImplementation(() => now);
    globalThis.matchMedia = vi.fn(() => ({ matches: false }) as MediaQueryList);

    const rafQueue = new Map<number, FrameRequestCallback>();
    let nextHandle = 1;
    globalThis.requestAnimationFrame = vi.fn((cb: FrameRequestCallback) => {
      const handle = nextHandle++;
      rafQueue.set(handle, cb);
      return handle;
    });
    globalThis.cancelAnimationFrame = vi.fn((handle: number) => {
      rafQueue.delete(handle);
    });

    const stepFrameTo = (targetNow: number) => {
      now = targetNow;
      const pending = Array.from(rafQueue.entries());
      rafQueue.clear();
      for (const [, cb] of pending) {
        cb(now);
      }
    };

    vi.spyOn(api, "getStats").mockImplementation(async (requestedMode) => {
      if (requestedMode === "monthly") {
        return {
          data: flatStats({
            mode: "monthly",
            periodKey: "2026-11",
            totalReadSeconds: 5400, // 90 分钟
            readDays: 8,
            dayAverageReadSeconds: 900, // 15 分钟/日
          }),
          meta,
        } as never;
      }
      return {
        data: flatStats({
          mode: "weekly",
          periodKey: "2026-W46",
          totalReadSeconds: 3725, // 62 分钟
          readDays: 3,
          dayAverageReadSeconds: 1241, // 21 分钟/日
        }),
        meta,
      } as never;
    });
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

    // 首帧前：从 0 开始，且锁定最终数字位数防止布局跳动
    const startNodes = findAll(render(), (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(startNodes.map((n) => textOf(n).trim())).toEqual(["0", "0", "0", "0"]);
    expect((startNodes[0].props?.style as Record<string, string>)["--stats-value-digits"]).toBe(
      "2",
    );
    expect(rafQueue.size).toBe(1);

    // 半程 280ms：easeOutCubic(0.5) = 0.875 → 62 * 0.875 = 54.25 → 54
    stepFrameTo(1280);
    const midNodes = findAll(render(), (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(midNodes.map((n) => textOf(n).trim())).toEqual(["54", "3", "18", "1"]);
    expect(rafQueue.size).toBe(1);

    // 终帧 560ms：精确停在目标终值，不再继续调度 RAF
    stepFrameTo(1560);
    const endNodes = findAll(render(), (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(endNodes.map((n) => textOf(n).trim())).toEqual(["62", "3", "21", "1"]);
    expect(rafQueue.size).toBe(0);

    // 切换周期到本月（62 → 90）：从当前值平滑过渡到新周期终值
    const monthPill = findAll(
      render(),
      (n) => n.type === "button" && textOf(n).trim() === "本月",
    )[0];
    (monthPill.props?.onClick as () => void)();
    await flush();

    stepFrameTo(1840);
    const switchMid = findAll(render(), (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(Number(textOf(switchMid[0]).trim())).toBeGreaterThan(62);
    expect(Number(textOf(switchMid[0]).trim())).toBeLessThan(90);

    stepFrameTo(2120);
    const switchEnd = findAll(render(), (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(switchEnd.map((n) => textOf(n).trim())).toEqual(["90", "8", "15", "1"]);
  });

  it("R2-02：prefers-reduced-motion: reduce 时跳过 RAF 直接显示终值", async () => {
    globalThis.matchMedia = vi.fn(() => ({ matches: true }) as MediaQueryList);
    const rafSpy = vi.fn(() => 1);
    globalThis.requestAnimationFrame = rafSpy;

    vi.spyOn(api, "getStats").mockResolvedValue({
      data: flatStats({
        mode: "weekly",
        periodKey: "2026-W46",
        totalReadSeconds: 3725, // 62 分钟
        readDays: 3,
        dayAverageReadSeconds: 1241, // 21 分钟/日
      }),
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

    const nodes = findAll(render(), (n) =>
      classListOf(n).includes("yuejian-stats__metric-value"),
    );
    expect(nodes.map((n) => textOf(n).trim())).toEqual(["62", "3", "21", "1"]);
    expect(rafSpy).not.toHaveBeenCalled();
  });

  it("R2-03：切换到累计阅读（overall）时，年度柱状图横轴显示年份标签而非 1月1日", async () => {
    globalThis.matchMedia = vi.fn(() => ({ matches: true }) as MediaQueryList);
    vi.spyOn(api, "getStats").mockImplementation(async (requestedMode) => {
      if (requestedMode === "overall") {
        return {
          data: flatStats({
            mode: "overall",
            periodKey: "overall-current",
            periodStart: null,
            periodEnd: null,
            buckets: [
              { key: "2025-01-01", readSeconds: 1800, readCount: 2 },
              { key: String(Math.floor(new Date(2026, 0, 1).getTime() / 1000)), readSeconds: 3600, readCount: 3 },
            ],
          }),
          meta,
        } as never;
      }
      return {
        data: flatStats({ mode: "weekly", periodKey: "2026-W46" }),
        meta,
      } as never;
    });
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

    const overallPill = findAll(
      render(),
      (n) => n.type === "button" && textOf(n).trim() === "累计",
    )[0];
    (overallPill.props?.onClick as () => void)();
    await flush();

    const text = textOf(render());
    expect(text).toContain("2025年");
    expect(text).toContain("2026年");
    expect(text).not.toContain("1月1日");
  });
});
