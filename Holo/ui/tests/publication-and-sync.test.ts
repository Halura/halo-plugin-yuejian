/**
 * B08 验证一：发布交互、If-Match 版本号与同步作业状态测试
 *
 * 【测试范围】
 * 1. planPublish 发布动作决策：首次发布 (create) vs 已有记录条件更新 (update with expectedRevision)。
 * 2. buildPublicationIndex 发布索引：按 kind:sourceRef 建立复合索引，同键以较大 revision 优先。
 * 3. publicationErrorHint 与 publicationStatusLabel 契约错误与状态的中文文案映射。
 * 4. formatIfMatch 版本号规范化：十进制加双引号，非十进制提前抛出 VALIDATION_FAILED。
 * 5. describeSync 与 isTerminalSyncState 同步作业进度解析与终态判定。
 *
 * 【反作弊与诚实边界说明】
 * - 本测试证明了：
 *   a) 前端在发起发布/更新请求前，能够准确基于本地已知出版物索引决策出请求动词与 If-Match revision，
 *      防止对已有出版物再次触发 409 的首次发布调用；
 *   b) formatIfMatch 在前端即可拦截非法 revision 格式，避免向服务端发送非法 HTTP If-Match 头；
 *   c) 同步状态机对 SUCCEEDED/PARTIAL/FAILED 等终态的判定逻辑与快照格式化正确。
 * - 本测试不能证明：
 *   a) 真实的微信读书凭据同步流程；
 *   b) 真实 Halo 站点数据库中 Publication 记录的并发条件更新与撤回物理状态。
 */

import { afterEach, describe, expect, it, vi } from "vitest";
import type { PublicationOwnerItem, PublicationPreview } from "../src/shared/contract";
import { formatIfMatch } from "../src/shared/api";
import * as api from "../src/shared/api";
import { isYuejianApiError, YuejianApiError } from "../src/shared/http";
import {
  BOOK_PROGRESS_PUBLIC_FIELDS,
  buildPublicationIndex,
  commitPublish,
  describePublicSnapshot,
  loadPublicationIndex,
  planPublish,
  previewSource,
  publicationErrorHint,
  publicationKey,
  publicationStatusLabel,
} from "../src/reading/features/publication";
import {
  describeSync,
  isTerminalSyncState,
  syncStateLabel,
} from "../src/reading/features/sync-run";

const mockOwnerItem = (over: Partial<PublicationOwnerItem> = {}): PublicationOwnerItem => ({
  publicationId: "pub-001",
  revision: "3",
  kind: "ANNOTATION",
  status: "PUBLISHED",
  sourceRef: "ann-123",
  ...over,
});

describe("planPublish 发布计划动作决策", () => {
  it("无既有记录 → 决策为 create（首次发布）", () => {
    expect(planPublish(undefined)).toEqual({ action: "create" });
  });

  it("已有 PUBLISHED 记录 → 决策为 update 并携带期望版本号", () => {
    const item = mockOwnerItem({ revision: "5", publicationId: "pub-10" });
    expect(planPublish(item)).toEqual({
      action: "update",
      publicationId: "pub-10",
      expectedRevision: "5",
    });
  });

  it("已有 WITHDRAWN（已撤回）记录 → 仍决策为 update，防止重复创建 409", () => {
    const item = mockOwnerItem({ status: "WITHDRAWN", revision: "8", publicationId: "pub-withdrawn" });
    expect(planPublish(item)).toEqual({
      action: "update",
      publicationId: "pub-withdrawn",
      expectedRevision: "8",
    });
  });

  it("已有 SUSPENDED（已挂起）记录 → 决策为 update", () => {
    const item = mockOwnerItem({ status: "SUSPENDED", revision: "2" });
    expect(planPublish(item).action).toBe("update");
  });
});

describe("buildPublicationIndex 索引构建与去重", () => {
  it("同 kind:sourceRef 存在多版本记录时，以较大版本号覆盖", () => {
    const index = buildPublicationIndex([
      mockOwnerItem({ sourceRef: "ref-1", revision: "2", publicationId: "p-v2" }),
      mockOwnerItem({ sourceRef: "ref-1", revision: "10", publicationId: "p-v10" }),
      mockOwnerItem({ sourceRef: "ref-1", revision: "7", publicationId: "p-v7" }),
      mockOwnerItem({ kind: "BOOK", sourceRef: "book-1", revision: "1", publicationId: "p-book" }),
    ]);

    const key = publicationKey("ANNOTATION", "ref-1");
    expect(index.get(key)?.publicationId).toBe("p-v10");
    expect(index.get(key)?.revision).toBe("10");

    const bookKey = publicationKey("BOOK", "book-1");
    expect(index.get(bookKey)?.publicationId).toBe("p-book");

    expect(index.get(publicationKey("STATS", "ref-1"))).toBeUndefined();
  });
});

describe("publicationStatusLabel 与 publicationErrorHint 中文映射", () => {
  it("状态码文案", () => {
    expect(publicationStatusLabel("PUBLISHED")).toBe("已发布");
    expect(publicationStatusLabel("WITHDRAWN")).toBe("已撤回");
    expect(publicationStatusLabel("SUSPENDED")).toBe("已挂起");
  });

  it("F01：PUBLICATION_BLOCKED 不再统一归因为“先发布父书”，改为指向服务端原因与操作区", () => {
    const hint = publicationErrorHint("PUBLICATION_BLOCKED");
    expect(hint).toContain("服务端消息");
    expect(hint).toContain("操作区");
    expect(hint).not.toContain("必须先发布它所属的书籍");
  });

  it("未收录的错误码返回空字符串", () => {
    expect(publicationErrorHint("OTHER_ERROR")).toBe("");
  });
});

describe("formatIfMatch ETag 格式校验", () => {
  it("裸十进制数字自动添加双引号", () => {
    expect(formatIfMatch("42")).toBe('"42"');
  });

  it("已带双引号的十进制数字保持不变", () => {
    expect(formatIfMatch('"42"')).toBe('"42"');
  });

  it("非十进制数字提前抛出 VALIDATION_FAILED（前端防御，不发无效请求）", () => {
    expect(() => formatIfMatch("v42")).toThrowError();
    try {
      formatIfMatch("v42");
    } catch (e) {
      expect(isYuejianApiError(e)).toBe(true);
      expect((e as YuejianApiError).code).toBe("VALIDATION_FAILED");
    }

    expect(() => formatIfMatch("")).toThrowError();
    expect(() => formatIfMatch("12.34")).toThrowError();
    expect(() => formatIfMatch('"abc"')).toThrowError();
  });
});

describe("describeSync 与 isTerminalSyncState 同步状态解析", () => {
  it("终态判断：SUCCEEDED / PARTIAL / FAILED 为终态，RUNNING / QUEUED 为进行中", () => {
    expect(isTerminalSyncState("SUCCEEDED")).toBe(true);
    expect(isTerminalSyncState("PARTIAL")).toBe(true);
    expect(isTerminalSyncState("FAILED")).toBe(true);
    expect(isTerminalSyncState("RUNNING")).toBe(false);
    expect(isTerminalSyncState("QUEUED")).toBe(false);
  });

  it("同步状态中文文案", () => {
    expect(syncStateLabel("SUCCEEDED")).toBe("成功");
    expect(syncStateLabel("PARTIAL")).toBe("部分成功");
    expect(syncStateLabel("FAILED")).toBe("失败");
    expect(syncStateLabel("RUNNING")).toBe("运行中");
    expect(syncStateLabel("QUEUED")).toBe("排队中");
    expect(syncStateLabel("INTERRUPTED")).toBe("已中断");
  });

  it("describeSync 结构化格式化", () => {
    const desc = describeSync({
      state: "PARTIAL",
      components: [
        { name: "BOOK_SHELF", state: "SUCCEEDED", itemCount: 12 },
        { name: "NOTE", state: "FAILED" },
      ],
    });
    expect(desc).toBe("部分成功 · BOOK_SHELF: 成功（12 项） · NOTE: 失败");
  });
});

/* ------------------------------------------------------------------ F01 发布流程 */

const OWNER = { csrfToken: "csrf-token-f01" };

function pageEnvelope<T>(items: T[], page: number, total: number) {
  return { data: { items, page, size: 100, total }, meta: { requestId: "r", fetchedAt: "", stale: false } };
}

function previewFixture(over: Partial<PublicationPreview> = {}): PublicationPreview {
  return {
    kind: "BOOK",
    sourceRef: "e-1",
    sourceHash: "a".repeat(64),
    parentBookPublicationId: null,
    sourceFetchedAt: null,
    snapshot: { title: "书" },
    warning: "公开副本可能已被访客下载",
    ...over,
  };
}

describe("F01：发布索引分页读全", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("超过一页（150 条）时逐页读到 total，不把第 101 条误判成首次发布", async () => {
    const firstPage = Array.from({ length: 100 }, (_, i) =>
      mockOwnerItem({ publicationId: `pub-${i}`, sourceRef: `src-${i}`, revision: "1" }),
    );
    const secondPage = Array.from({ length: 50 }, (_, i) =>
      mockOwnerItem({ publicationId: `pub-b-${i}`, sourceRef: `src-b-${i}`, revision: "1" }),
    );
    const spy = vi
      .spyOn(api, "listOwnerPublications")
      .mockResolvedValueOnce(pageEnvelope(firstPage, 1, 150))
      .mockResolvedValueOnce(pageEnvelope(secondPage, 2, 150));

    const index = await loadPublicationIndex(OWNER, undefined);

    expect(index.size).toBe(150);
    expect(spy).toHaveBeenCalledTimes(2);
    expect(spy.mock.calls[0][0]).toMatchObject({ page: 1, size: 100 });
    expect(spy.mock.calls[1][0]).toMatchObject({ page: 2, size: 100 });
    // 第 2 页的记录也能被识别为“已存在”→ 走条件更新而不是首次创建。
    expect(planPublish(index.get("ANNOTATION:src-b-7"))).toEqual({
      action: "update",
      publicationId: "pub-b-7",
      expectedRevision: "1",
    });
  });
});

describe("F01：发布确认逐字段列出将公开的内容（含进度）", () => {
  it("BOOK 快照含进度时逐项列出中文名；进度字段集合固定为两个键", () => {
    expect([...BOOK_PROGRESS_PUBLIC_FIELDS]).toEqual(["progressPercent", "readingState"]);
    const fields = describePublicSnapshot({
      title: "书",
      readingState: "READING",
      progressPercent: 42,
    });
    expect(fields.map((field) => field.key)).toEqual(["title", "readingState", "progressPercent"]);
    expect(fields.map((field) => field.label)).toEqual(["书名", "阅读状态", "阅读进度（%）"]);
  });

  it("取消勾选进度后快照不含这两个字段（匿名响应也就没有它们）", () => {
    const fields = describePublicSnapshot({ title: "书" });
    expect(fields.map((field) => field.key)).toEqual(["title"]);
  });

  it("超长值截断展示，不把整段简介塞进确认面板", () => {
    const fields = describePublicSnapshot({ intro: "x".repeat(200) });
    expect(fields[0].value.endsWith("…")).toBe(true);
    expect(fields[0].value.length).toBeLessThanOrEqual(81);
  });
});

describe("F01：预览 → 确认提交（sourceHash 与 409 保护不变）", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("取消勾选时预览请求携带 includeProgress=false（不偷偷公开进度）", async () => {
    const preview = vi
      .spyOn(api, "previewPublication")
      .mockResolvedValue({ data: previewFixture(), meta: { requestId: "r", fetchedAt: "", stale: false } });

    await previewSource("BOOK", "e-1", { includeProgress: false }, OWNER);

    expect(preview).toHaveBeenCalledWith(
      { kind: "BOOK", sourceRef: "e-1", options: { includeProgress: false } },
      OWNER,
      undefined,
    );
  });

  it("勾选时预览请求携带 includeProgress=true", async () => {
    const preview = vi
      .spyOn(api, "previewPublication")
      .mockResolvedValue({ data: previewFixture(), meta: { requestId: "r", fetchedAt: "", stale: false } });

    await previewSource("BOOK", "e-1", { includeProgress: true }, OWNER);

    expect(preview).toHaveBeenCalledWith(
      { kind: "BOOK", sourceRef: "e-1", options: { includeProgress: true } },
      OWNER,
      undefined,
    );
  });

  it("确认提交回填预览 sourceHash；已有记录走条件更新（不重复创建）", async () => {
    const update = vi.spyOn(api, "updatePublication").mockResolvedValue({
      data: {
        publicationId: "pub-1",
        revision: "7",
        status: "PUBLISHED",
        publishedAt: null,
        updatedAt: null,
      },
      meta: { requestId: "r", fetchedAt: "", stale: false },
    });
    const create = vi.spyOn(api, "createPublication");
    const existing = mockOwnerItem({
      publicationId: "pub-1",
      revision: "6",
      kind: "BOOK",
      sourceRef: "e-1",
    });
    const preview = previewFixture({ sourceHash: "b".repeat(64) });

    const outcome = await commitPublish("BOOK", "e-1", { includeProgress: false }, preview, OWNER, existing);

    expect(outcome.action).toBe("update");
    expect(create).not.toHaveBeenCalled();
    expect(update).toHaveBeenCalledWith(
      "pub-1",
      expect.objectContaining({
        kind: "BOOK",
        sourceRef: "e-1",
        expectedSourceHash: "b".repeat(64),
        expectedRevision: "6",
        options: { includeProgress: false },
      }),
      OWNER,
      undefined,
    );
  });
});

describe("F01：发布页交互（默认公开进度、预览→二次确认、取消不写）", () => {
  /* Node 无 DOM：直接调用 setup() 拿 render 闭包，用 vnode 遍历模拟点击。 */

  type AnyVNode = { type: unknown; props?: Record<string, unknown>; children?: unknown };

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

  function buttons(root: unknown, label: string): AnyVNode[] {
    return findAll(
      root,
      (node) => node.type === "button" && textOf(node).replace(/\s+/g, " ").trim() === label,
    );
  }

  async function flush(rounds = 10): Promise<void> {
    for (let i = 0; i < rounds; i += 1) {
      await Promise.resolve();
      await new Promise((resolve) => setTimeout(resolve, 0));
    }
  }

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("进入页面不自动发布；发布本书默认勾选公开进度，必须二次确认才写", async () => {
    vi.spyOn(api, "listNotebooks").mockResolvedValue(
      pageEnvelope(
        [
          {
            entryId: "e-1",
            bookId: "b-1",
            title: "书一",
            author: "作者",
            coverUrl: null,
            highlightCount: 1,
            thoughtCount: 0,
            bookmarkCount: null,
            inShelf: true,
          },
        ],
        1,
        1,
      ),
    );
    vi.spyOn(api, "getEntry").mockResolvedValue({
      data: {
        entry: { spec: { title: "书一" } },
        capabilities: { detail: true },
        components: {
          detail: { state: "FRESH", fetchedAt: null, completeness: null, lastError: null },
        },
      },
      meta: { requestId: "r", fetchedAt: "", stale: false },
    });
    vi.spyOn(api, "listEntryAnnotations").mockResolvedValue({
      data: {
        kind: "HIGHLIGHT",
        state: "FRESH",
        completeness: "COMPLETE",
        remoteTotal: 1,
        items: [
          {
            annotationId: "a-1",
            kind: "HIGHLIGHT",
            chapterUid: "c1",
            chapterTitle: "第一章",
            range: "1-2",
            text: "逐字内容",
            abstractText: null,
            createdAt: "2026-10-01T00:00:00Z",
          },
        ],
        page: 1,
        size: 50,
        total: 1,
      },
      meta: { requestId: "r", fetchedAt: "", stale: false },
    });
    vi.spyOn(api, "listOwnerPublications").mockResolvedValue(pageEnvelope([], 1, 0));
    vi.spyOn(api, "listPublicAnnotations").mockResolvedValue(pageEnvelope([], 1, 0));
    const preview = vi.spyOn(api, "previewPublication").mockImplementation(async (body: unknown) => {
      const includeProgress = Boolean(
        (body as { options?: { includeProgress?: boolean } }).options?.includeProgress,
      );
      return {
        data: previewFixture({
          snapshot: includeProgress
            ? { title: "书一", readingState: "READING", progressPercent: 42 }
            : { title: "书一" },
        }),
        meta: { requestId: "r", fetchedAt: "", stale: false },
      };
    });
    const create = vi.spyOn(api, "createPublication").mockResolvedValue({
      data: {
        publicationId: "pub-1",
        revision: "1",
        status: "PUBLISHED",
        publishedAt: null,
        updatedAt: null,
      },
      meta: { requestId: "r", fetchedAt: "", stale: false },
    });

    const { AnnotationsPage } = await import("../src/reading/features/annotations-page");
    const setupFn = AnnotationsPage.setup as unknown as (
      props: unknown,
      ctx: unknown,
    ) => () => unknown;
    const render = setupFn(
      { owner: OWNER },
      { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} },
    );
    await flush();

    // 1) 进入页面：不自动预览、不自动发布。
    expect(preview).not.toHaveBeenCalled();
    expect(create).not.toHaveBeenCalled();

    // 2) 选书后点“发布本书”→ 只发预览，且默认 includeProgress=true。
    const bookButtons = findAll(
      render(),
      (node) =>
        typeof node.props?.class === "string" &&
        node.props.class.includes("yuejian-feature__list-item"),
    );
    (bookButtons[0].props?.onClick as () => void)();
    await flush();
    (buttons(render(), "发布本书")[0].props?.onClick as () => void)();
    await flush();

    expect(preview).toHaveBeenCalledTimes(1);
    expect(preview).toHaveBeenCalledWith(
      { kind: "BOOK", sourceRef: "e-1", options: { includeProgress: true } },
      OWNER,
      expect.anything(),
    );
    expect(create).not.toHaveBeenCalled();
    const confirmText = textOf(render());
    expect(confirmText).toContain("确认发布：发布本书");
    expect(confirmText).toContain("同时公开阅读进度");
    expect(confirmText).toContain("阅读进度（%）");
    const checkbox = findAll(
      render(),
      (node) => node.type === "input" && node.props?.type === "checkbox",
    )[0];
    expect(checkbox.props?.checked).toBe(true);

    // 3) 取消勾选 → 必须重新预览（sourceHash 含进度字段），仍不写。
    (checkbox.props?.onChange as (event: unknown) => void)({
      target: { checked: false },
    });
    await flush();
    expect(preview).toHaveBeenLastCalledWith(
      { kind: "BOOK", sourceRef: "e-1", options: { includeProgress: false } },
      OWNER,
      expect.anything(),
    );
    expect(create).not.toHaveBeenCalled();
    expect(textOf(render())).toContain("取消勾选后匿名响应不含 progressPercent/readingState");

    // 4) 点“取消”→ 关掉确认面板，不写。
    (buttons(render(), "取消")[0].props?.onClick as () => void)();
    await flush();
    expect(create).not.toHaveBeenCalled();
    expect(textOf(render())).not.toContain("确认发布：发布本书");

    // 5) 再点“发布本书”并“确认发布”→ 才真正写入。
    (buttons(render(), "发布本书")[0].props?.onClick as () => void)();
    await flush();
    (buttons(render(), "确认发布")[0].props?.onClick as () => void)();
    await flush();
    expect(create).toHaveBeenCalledTimes(1);
  });
});
