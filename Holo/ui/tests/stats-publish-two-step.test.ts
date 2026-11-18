/**
 * T6.5（Q17 决策 3A）：统计发布改为「预览 → 用户确认 → 提交」两步。
 *
 * 【测试范围】
 * 1. 点「发布本期统计」只发 `POST O/publication-previews`，未确认前不发 `POST O/publications`；
 * 2. 点「取消」不发任何提交请求；
 * 3. 点「确认发布」时 `expectedSourceHash` 必须等于预览返回的 `sourceHash`；
 * 4. 预览被拒（PUBLICATION_BLOCKED 等）时显示服务端文案、不出现确认步、不提交；
 * 5. UX-05：页面展示自然语言周期而非「周期 <periodKey>」，但发布 preview/commit 的 sourceRef 仍等于原 periodKey；
 * 6. UI-R2（t7）：工具栏公开状态徽标（私密 / 已公开）与撤回动作正确联动。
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
    expect(pageText).toContain("私密");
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
    expect(text).toContain("具体原因见上方服务端消息");
    expect(text).not.toContain("PUBLICATION_BLOCKED");
    expect(create).not.toHaveBeenCalled();
  });

  it("R2-04：预览/发布/撤回错误不直出（ERROR_CODE）并屏蔽 SKILL_UPGRADE_REQUIRED 内部提示", async () => {
    const previewSpy = vi.spyOn(api, "previewPublication").mockRejectedValueOnce(
      new YuejianApiError({
        code: "SKILL_UPGRADE_REQUIRED",
        status: 503,
        retryable: true,
        requestId: "r-skill",
        message: "微信读书 Skill 有新版本，详见 SKILL.md（upgrade_url: https://example.com）",
      }),
    );
    const render = await mountPage();

    await (button(render(), "发布本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();

    const previewErrText = textOf(render());
    expect(previewErrText).toContain("预览失败：微信读书服务暂时不可用，请稍后重试。");
    expect(previewErrText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(previewErrText).not.toContain("SKILL.md");
    expect(previewErrText).not.toContain("upgrade_url");

    // SOURCE_CHANGED 时不直出（SOURCE_CHANGED），保留重新预览提示
    previewSpy.mockResolvedValueOnce(envelope(previewFixture()) as never);
    vi.spyOn(api, "createPublication").mockRejectedValueOnce(
      new YuejianApiError({
        code: "SOURCE_CHANGED",
        status: 409,
        retryable: false,
        requestId: "r-changed",
        message: "统计摘要已更新（SOURCE_CHANGED）",
      }),
    );

    await (button(render(), "发布本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();
    await (button(render(), "确认发布")?.props?.onClick as () => Promise<void>)();
    await flush();

    const conflictText = textOf(render());
    expect(conflictText).toContain("发布未完成：统计摘要已更新。来源已在预览后变化，请重新预览后再确认。");
    expect(conflictText).not.toContain("SOURCE_CHANGED");

    // 普通发布失败不直出（ERROR_CODE）且保留 publicationErrorHint
    previewSpy.mockResolvedValueOnce(envelope(previewFixture()) as never);
    vi.spyOn(api, "createPublication").mockRejectedValueOnce(
      new YuejianApiError({
        code: "PUBLICATION_BLOCKED",
        status: 409,
        retryable: false,
        requestId: "r-pub-blocked",
        message: "本期数据不满足公开条件（PUBLICATION_BLOCKED）",
      }),
    );

    await (button(render(), "发布本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();
    await (button(render(), "确认发布")?.props?.onClick as () => Promise<void>)();
    await flush();

    const pubErrText = textOf(render());
    expect(pubErrText).toContain("发布失败：本期数据不满足公开条件");
    expect(pubErrText).toContain("具体原因见上方服务端消息");
    expect(pubErrText).not.toContain("PUBLICATION_BLOCKED");
  });

  it("R2-04：撤回失败不直出（ERROR_CODE）并屏蔽 SKILL_UPGRADE_REQUIRED", async () => {
    vi.spyOn(api, "getStats").mockResolvedValue(envelope(flatStats()) as never);
    vi.spyOn(api, "listPublicSummaries").mockResolvedValue(envelope(pageOf([], 0)) as never);
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(
      envelope(
        pageOf([
          {
            publicationId: "pub-stats-err",
            revision: "2",
            kind: "STATS",
            status: "PUBLISHED",
            sourceRef: "2026-W42",
            publishedAt: "2026-10-19T08:00:00Z",
          },
        ]),
      ) as never,
    );
    const withdrawSpy = vi
      .spyOn(api, "withdrawPublication")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "UPSTREAM_FAILED",
          status: 502,
          retryable: true,
          requestId: "r-wd-1",
          message: "撤回请求超时（UPSTREAM_FAILED）",
        }),
      )
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "SKILL_UPGRADE_REQUIRED",
          status: 503,
          retryable: true,
          requestId: "r-wd-2",
          message: "微信读书 Skill 有新版本，详见 SKILL.md（upgrade_url: https://example.com）",
        }),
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

    await (button(render(), "撤回本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();
    const firstErrText = textOf(render());
    expect(firstErrText).toContain("撤回失败：撤回请求超时");
    expect(firstErrText).not.toContain("UPSTREAM_FAILED");

    await (button(render(), "撤回本期统计")?.props?.onClick as () => Promise<void>)();
    await flush();
    const secondErrText = textOf(render());
    expect(secondErrText).toContain("撤回失败：微信读书服务暂时不可用，请稍后重试。");
    expect(secondErrText).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(secondErrText).not.toContain("SKILL.md");
    expect(secondErrText).not.toContain("upgrade_url");
    expect(withdrawSpy).toHaveBeenCalledTimes(2);
  });

  it("已公开状态显示「已公开」与「更新发布本期统计」「撤回本期统计」，点撤回调用 withdrawPublication", async () => {
    vi.spyOn(api, "getStats").mockResolvedValue(envelope(flatStats()) as never);
    const listOwnerPubs = vi
      .spyOn(api, "listOwnerPublications")
      .mockResolvedValueOnce(
        envelope(
          pageOf([
            {
              publicationId: "pub-stats-1",
              revision: "3",
              kind: "STATS",
              status: "PUBLISHED",
              sourceRef: "2026-W42",
              publishedAt: "2026-10-19T08:00:00Z",
            },
          ]),
        ) as never,
      )
      .mockResolvedValueOnce(
        envelope(
          pageOf([
            {
              publicationId: "pub-stats-1",
              revision: "4",
              kind: "STATS",
              status: "WITHDRAWN",
              sourceRef: "2026-W42",
              publishedAt: "2026-10-19T08:00:00Z",
            },
          ]),
        ) as never,
      );
    const withdrawSpy = vi.spyOn(api, "withdrawPublication").mockResolvedValue(undefined as never);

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

    const initialText = textOf(render());
    expect(initialText).toContain("已公开");
    expect(button(render(), "更新发布本期统计")).toBeDefined();

    const withdrawBtn = button(render(), "撤回本期统计");
    expect(withdrawBtn).toBeDefined();
    await (withdrawBtn?.props?.onClick as () => Promise<void>)();
    await flush();

    expect(withdrawSpy).toHaveBeenCalledWith("pub-stats-1", "3", OWNER, expect.anything());
    expect(listOwnerPubs).toHaveBeenCalledTimes(2);
    const afterText = textOf(render());
    expect(afterText).toContain("已撤回本期统计：访客不再可见。");
    expect(afterText).toContain("私密");
  });
});
