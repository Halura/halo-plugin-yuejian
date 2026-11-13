/**
 * T6.5（Q17 决策 3A）：统计发布改为「预览 → 用户确认 → 提交」两步。
 *
 * 【测试范围】
 * 1. 点「发布本期统计」只发 `POST O/publication-previews`，未确认前不发 `POST O/publications`；
 * 2. 点「取消」不发任何提交请求；
 * 3. 点「确认发布」时 `expectedSourceHash` 必须等于预览返回的 `sourceHash`；
 * 4. 预览被拒（PUBLICATION_BLOCKED 等）时显示服务端文案、不出现确认步、不提交；
 * 5. UX-05：页面展示自然语言周期而非「周期 <periodKey>」，但发布 preview/commit 的 sourceRef 仍等于原 periodKey。
 *
 * 【反作弊与诚实边界】
 * - 本测试证明：页面把「预览」与「提交」拆成了两次独立动作，且提交携带的哈希来自预览
 *   （因此来源在预览后变化时服务端会以 409/VERSION_CONFLICT 拒绝，页面只提示重新预览）。
 * - 本测试不能证明：真实 Halo 实例上的 409 语义（那属 T7/T8 的运行态验收）。
 */

import { afterEach, describe, expect, it, vi } from "vitest";
import * as api from "../src/shared/api";
import { YuejianApiError } from "../src/shared/http";

type AnyVNode = { type: unknown; props?: Record<string, unknown>; children?: unknown };

const OWNER = { csrfToken: "csrf-token" } as never;

const meta = { requestId: "r", fetchedAt: "2026-10-23T00:00:00Z", stale: false };

function envelope<T>(data: T) {
  return { data, meta };
}

function pageOf<T>(items: T[], total = items.length) {
  return { items, page: 1, size: 20, total };
}

/** 服务端修复后的平铺统计形状（字段名与 OkStats.data 一致）。 */
function flatStats() {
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
    readSummary: [],
    categories: [],
  };
}

function previewFixture(over: Record<string, unknown> = {}) {
  return {
    kind: "STATS" as const,
    sourceRef: "2026-W42",
    sourceHash: "hash-from-preview-abc",
    parentBookPublicationId: null,
    sourceFetchedAt: "2026-10-19T01:02:03Z",
    snapshot: {
      mode: "weekly",
      periodStart: "2026-10-12T00:00:00Z",
      periodEnd: "2026-10-18T15:59:59Z",
      totalReadSeconds: 3725,
      readDays: 3,
    },
    warning: "公开副本可能已被访客下载，撤回无法追回；统计总量可能包括私密阅读活动",
    ...over,
  };
}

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

function button(root: unknown, label: string): AnyVNode | undefined {
  return findAll(
    root,
    (node) => node.type === "button" && textOf(node).replace(/\s+/g, " ").trim() === label,
  )[0];
}

function hasDialog(root: unknown): boolean {
  return findAll(root, (node) => node.props?.role === "dialog").length > 0;
}

async function flush(rounds = 12): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await Promise.resolve();
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

describe("T6.5 统计发布两步确认", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  async function mountPage() {
    vi.spyOn(api, "getStats").mockResolvedValue(envelope(flatStats()) as never);
    vi.spyOn(api, "listPublicSummaries").mockResolvedValue(
      envelope(pageOf([], 0)) as never,
    );
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(
      envelope(pageOf([], 0)) as never,
    );
    const { StatsPage } = await import("../src/reading/features/stats-page");
    const setupFn = StatsPage.setup as unknown as (
      props: unknown,
      ctx: unknown,
    ) => () => unknown;
    const render = setupFn({ owner: OWNER }, {
      emit: vi.fn(),
      attrs: {},
      slots: {},
      expose: () => {},
    });
    await flush();
    return render;
  }

  it("点发布只做预览：未确认前不调用提交，确认面板列出将公开字段", async () => {
    const preview = vi
      .spyOn(api, "previewPublication")
      .mockResolvedValue(envelope(previewFixture()) as never);
    const create = vi.spyOn(api, "createPublication");
    const render = await mountPage();

    const pageText = textOf(render());
    expect(pageText).toContain("2026年10月12日—10月18日");
    expect(pageText).not.toContain("周期 2026-W42");

    const publish = button(render(), "发布本期统计");
    expect(publish).toBeDefined();
    await (publish?.props?.onClick as () => Promise<void>)();
    await flush();

    expect(preview).toHaveBeenCalledTimes(1);
    expect(preview.mock.calls[0][0]).toMatchObject({ kind: "STATS", sourceRef: "2026-W42" });
    expect(create).not.toHaveBeenCalled();

    const text = textOf(render());
    expect(hasDialog(render())).toBe(true);
    expect(text).toContain("确认发布：发布本期统计");
    expect(text).toContain("以下字段将公开给匿名访客");
    expect(text).toContain("周期类型"); // 快照字段中文名（mode）
  });

  it("点取消不发任何提交请求，确认面板消失", async () => {
    vi.spyOn(api, "previewPublication").mockResolvedValue(envelope(previewFixture()) as never);
    const create = vi.spyOn(api, "createPublication");
    const render = await mountPage();

    await (button(render(), "发布本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();
    expect(hasDialog(render())).toBe(true);

    const cancel = button(render(), "取消");
    expect(cancel).toBeDefined();
    await (cancel?.props?.onClick as () => void)();
    await flush();

    expect(create).not.toHaveBeenCalled();
    expect(hasDialog(render())).toBe(false);
  });

  it("确认时提交携带的 expectedSourceHash 等于预览返回的 sourceHash，且 sourceRef 保持原 periodKey", async () => {
    const previewData = previewFixture({ sourceHash: "hash-verified-123" });
    const preview = vi
      .spyOn(api, "previewPublication")
      .mockResolvedValue(envelope(previewData) as never);
    const create = vi.spyOn(api, "createPublication").mockResolvedValue(
      envelope({
        publicationId: "pub-1",
        revision: "1",
        status: "PUBLISHED",
        publishedAt: null,
        updatedAt: null,
      }) as never,
    );
    const render = await mountPage();

    expect(textOf(render())).toContain("2026年10月12日—10月18日");
    expect(textOf(render())).not.toContain("2026-W42");

    await (button(render(), "发布本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();

    const confirm = button(render(), "确认发布");
    expect(confirm).toBeDefined();
    await (confirm?.props?.onClick as () => Promise<void>)();
    await flush();

    expect(preview).toHaveBeenCalledTimes(1);
    expect(preview.mock.calls[0][0]).toMatchObject({ kind: "STATS", sourceRef: "2026-W42" });
    expect(create).toHaveBeenCalledTimes(1);
    expect(create.mock.calls[0][0]).toMatchObject({
      kind: "STATS",
      sourceRef: "2026-W42",
      expectedSourceHash: "hash-verified-123",
      expectedRevision: null,
    });
    expect(hasDialog(render())).toBe(false);
  });

  it("预览被拒（PUBLICATION_BLOCKED）时显示服务端文案、不进入确认步、不提交", async () => {
    const blocked = new YuejianApiError({
      code: "PUBLICATION_BLOCKED",
      status: 409,
      retryable: false,
      requestId: "r-blocked",
      message: "隐私核查已过期或完整书架核查未完成（例如插件刚重启）",
    });
    vi.spyOn(api, "previewPublication").mockRejectedValue(blocked);
    const create = vi.spyOn(api, "createPublication");
    const render = await mountPage();

    await (button(render(), "发布本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();

    const text = textOf(render());
    expect(hasDialog(render())).toBe(false);
    expect(text).toContain("预览失败");
    expect(text).toContain("隐私核查已过期或完整书架核查未完成");
    expect(text).toContain("PUBLICATION_BLOCKED");
    expect(create).not.toHaveBeenCalled();
  });
});
