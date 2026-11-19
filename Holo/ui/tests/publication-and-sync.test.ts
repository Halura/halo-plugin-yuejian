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
 *   c) 同步状态机对 SUCCEEDED/PARTIAL/FAILED 等终态的判定逻辑与快照格式化正确；
 *   d) UX-04 后「划线与想法」页仅作纯查看，不挂载 NoteEditor、不提供发布/撤回交互、不调用发布/私人笔记接口，
 *      并为划线/想法分别附加 is-highlight/is-thought 类与「划线」/「想法」文字标签。
 * - 本测试不能证明：
 *   a) 真实的微信读书凭据同步流程；
 *   b) 真实 Halo 站点数据库中 Publication 记录的并发条件更新与撤回物理状态。
 */

import { afterEach, describe, expect, it, vi } from "vitest";
import { createRenderer, h, nextTick, type Component } from "vue";
import type { PublicationOwnerItem, PublicationPreview } from "../src/shared/contract";
import { formatIfMatch } from "../src/shared/api";
import * as api from "../src/shared/api";
import { UPSTREAM_UNAVAILABLE_MESSAGE } from "../src/shared/format";
import { isYuejianApiError, RequestSequencer, YuejianApiError } from "../src/shared/http";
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
  createSyncRunner,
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

  it("R2-04：createSyncRunner 提交异常剥离（ERROR_CODE）并映射 SKILL_UPGRADE_REQUIRED", async () => {
    const spy = vi
      .spyOn(api, "submitSyncRun")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "UPSTREAM_FAILED",
          status: 502,
          retryable: true,
          requestId: "r-sync-1",
          message: "上游同步超时（UPSTREAM_FAILED）",
        }),
      )
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "SKILL_UPGRADE_REQUIRED",
          status: 503,
          retryable: true,
          requestId: "r-sync-2",
          message: "微信读书 Skill 有新版本，详见 SKILL.md（upgrade_url: https://example.com）",
        }),
      );

    const runner = createSyncRunner(OWNER, new RequestSequencer());

    const ok1 = await runner.start("LIBRARY");
    expect(ok1).toBe(false);
    expect(runner.errorMessage.value).toBe("上游同步超时");
    expect(runner.errorMessage.value).not.toContain("UPSTREAM_FAILED");

    const ok2 = await runner.start("LIBRARY");
    expect(ok2).toBe(false);
    expect(runner.errorMessage.value).toBe(UPSTREAM_UNAVAILABLE_MESSAGE);
    expect(runner.errorMessage.value).not.toContain("SKILL_UPGRADE_REQUIRED");
    expect(runner.errorMessage.value).not.toContain("SKILL.md");
    expect(runner.errorMessage.value).not.toContain("upgrade_url");
    expect(spy).toHaveBeenCalledTimes(2);
    spy.mockRestore();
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

describe("UX-04：划线与想法页改为纯查看（无发布交互、无 NoteEditor、区分划线与想法）", () => {
  /* Node 无 DOM：使用 createRenderer 真实挂载组件（注册并在 afterEach 触发 onUnmounted），避免直接裸调 setup() 脱离组件实例。 */

  interface HostNode {
    type: string | Component;
    props: Record<string, unknown>;
    children: HostNode[];
    parent: HostNode | null;
    text?: string;
  }

  function createHostNode(type: string | Component, text?: string): HostNode {
    return { type, props: {}, children: [], parent: null, text };
  }

  function createHostRenderer() {
    return createRenderer<HostNode, HostNode>({
      patchProp(el, key, _prev, next) {
        if (next == null) {
          delete el.props[key];
        } else {
          el.props[key] = next;
        }
      },
      insert(child, parent, anchor) {
        const prevParent = child.parent;
        if (prevParent) {
          const prevIndex = prevParent.children.indexOf(child);
          if (prevIndex >= 0) {
            prevParent.children.splice(prevIndex, 1);
          }
        }
        child.parent = parent;
        const index = anchor ? parent.children.indexOf(anchor) : -1;
        if (index >= 0) {
          parent.children.splice(index, 0, child);
        } else {
          parent.children.push(child);
        }
      },
      remove(child) {
        const parent = child.parent;
        if (!parent) {
          return;
        }
        const index = parent.children.indexOf(child);
        if (index >= 0) {
          parent.children.splice(index, 1);
        }
        child.parent = null;
      },
      createElement(type) {
        return createHostNode(type as string | Component);
      },
      createText(text) {
        return createHostNode("#text", String(text));
      },
      createComment(text) {
        return createHostNode("#comment", String(text));
      },
      setText(node, text) {
        node.text = String(text);
      },
      setElementText(node, text) {
        node.children.forEach((child) => {
          child.parent = null;
        });
        node.children = [];
        node.text = String(text);
      },
      parentNode(node) {
        return node.parent;
      },
      nextSibling(node) {
        const parent = node.parent;
        if (!parent) {
          return null;
        }
        const index = parent.children.indexOf(node);
        return index >= 0 ? (parent.children[index + 1] ?? null) : null;
      },
    });
  }

  let mountedApp: ReturnType<ReturnType<typeof createHostRenderer>["createApp"]> | null = null;

  function mountAnnotationsPage(pageComponent: Component): HostNode {
    mountedApp?.unmount();
    const renderer = createHostRenderer();
    const root = createHostNode("root");
    const Root = {
      name: "TestAnnotationsRoot",
      setup() {
        return () => h(pageComponent, { owner: OWNER });
      },
    };
    mountedApp = renderer.createApp(Root);
    mountedApp.mount(root);
    return root;
  }

  function textOf(node: HostNode): string {
    const parts: string[] = [];
    const walk = (current: HostNode): void => {
      if (current.type === "#comment") {
        return;
      }
      if (current.type === "#text") {
        if (current.text) {
          parts.push(current.text);
        }
        return;
      }
      if (current.children.length === 0 && typeof current.text === "string" && current.text) {
        parts.push(current.text);
        return;
      }
      current.children.forEach(walk);
    };
    walk(node);
    return parts.join(" ");
  }

  function findAll(root: HostNode, predicate: (node: HostNode) => boolean): HostNode[] {
    const found: HostNode[] = [];
    const walk = (current: HostNode): void => {
      if (predicate(current)) {
        found.push(current);
      }
      current.children.forEach(walk);
    };
    walk(root);
    return found;
  }

  function classListOf(node: HostNode): string[] {
    const raw = node.props.class;
    const collect = (val: unknown): string[] => {
      if (typeof val === "string") {
        return val.split(/\s+/).filter(Boolean);
      }
      if (Array.isArray(val)) {
        return val.flatMap(collect);
      }
      if (val && typeof val === "object") {
        return Object.entries(val as Record<string, unknown>)
          .filter(([, active]) => Boolean(active))
          .map(([key]) => key);
      }
      return [];
    };
    return collect(raw);
  }

  function mockPageApis() {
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
            thoughtCount: 1,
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
    const listAnnotations = vi.spyOn(api, "listEntryAnnotations").mockImplementation(async (_entryId, params) => {
      const requestedKind = params?.kind ?? "HIGHLIGHT";
      if (requestedKind === "THOUGHT") {
        return {
          data: {
            kind: "THOUGHT",
            state: "FRESH",
            completeness: "COMPLETE",
            remoteTotal: 1,
            items: [
              {
                annotationId: "t-1234567890ab",
                kind: "THOUGHT",
                chapterUid: "c2",
                chapterTitle: "第二章",
                range: "3-4",
                text: "我的想法内容",
                abstractText: "引用的划线原文",
                createdAt: "2026-10-02T00:00:00Z",
              },
            ],
            page: 1,
            size: 50,
            total: 1,
          },
          meta: { requestId: "r", fetchedAt: "", stale: false },
        };
      }
      return {
        data: {
          kind: "HIGHLIGHT",
          state: "FRESH",
          completeness: "COMPLETE",
          remoteTotal: 1,
          items: [
            {
              annotationId: "a-1234567890ab",
              kind: "HIGHLIGHT",
              chapterUid: "c1",
              chapterTitle: "第一章",
              range: "1-2",
              text: "逐字划线内容",
              abstractText: null,
              createdAt: "2026-10-01T00:00:00Z",
            },
          ],
          page: 1,
          size: 50,
          total: 1,
        },
        meta: { requestId: "r", fetchedAt: "", stale: false },
      };
    });
    const preview = vi.spyOn(api, "previewPublication");
    const create = vi.spyOn(api, "createPublication");
    const update = vi.spyOn(api, "updatePublication");
    const withdraw = vi.spyOn(api, "withdrawPublication");
    const listOwnerPubs = vi.spyOn(api, "listOwnerPublications");
    const listPublicAnns = vi.spyOn(api, "listPublicAnnotations");
    const getNote = vi.spyOn(api, "getPrivateNote");

    return {
      listAnnotations,
      preview,
      create,
      update,
      withdraw,
      listOwnerPubs,
      listPublicAnns,
      getNote,
    };
  }

  async function flush(rounds = 10): Promise<void> {
    for (let i = 0; i < rounds; i += 1) {
      await nextTick();
      await Promise.resolve();
      await new Promise((resolve) => setTimeout(resolve, 0));
    }
  }

  afterEach(() => {
    mountedApp?.unmount();
    mountedApp = null;
    vi.restoreAllMocks();
  });

  it("纯查看模式：不挂载 NoteEditor，无发布/撤回/访客可见按钮与文案，且不调用发布与私人笔记接口", async () => {
    const spies = mockPageApis();
    const { AnnotationsPage } = await import("../src/reading/features/annotations-page");
    const { NoteEditor } = await import("../src/reading/features/note-editor");
    const noteEditorSetup = NoteEditor.setup ? vi.spyOn(NoteEditor, "setup") : null;
    const root = mountAnnotationsPage(AnnotationsPage as Component);
    await flush();

    // 选书加载详情与划线
    const bookButtons = findAll(
      root,
      (node) => classListOf(node).includes("yuejian-feature__list-item"),
    );
    expect(bookButtons.length).toBeGreaterThan(0);
    (bookButtons[0].props.onClick as () => void)();
    await flush();

    const fullText = textOf(root);

    // 1) 不挂载 NoteEditor，也不读取私人笔记
    expect(noteEditorSetup).not.toBeNull();
    expect(noteEditorSetup).not.toHaveBeenCalled();
    expect(spies.getNote).not.toHaveBeenCalled();

    // 2) 不调用任何发布预览/创建/更新/撤回/发布状态查询接口
    expect(spies.preview).not.toHaveBeenCalled();
    expect(spies.create).not.toHaveBeenCalled();
    expect(spies.update).not.toHaveBeenCalled();
    expect(spies.withdraw).not.toHaveBeenCalled();
    expect(spies.listOwnerPubs).not.toHaveBeenCalled();
    expect(spies.listPublicAnns).not.toHaveBeenCalled();

    // 3) 页面无任何发布/撤回/确认/访客可见性/刷新发布状态按钮与文案
    const allButtonTexts = findAll(root, (node) => node.type === "button").map((btn) =>
      textOf(btn).replace(/\s+/g, " ").trim(),
    );
    for (const forbidden of [
      "发布本书",
      "先发布本书",
      "更新发布本书",
      "发布摘录",
      "更新发布",
      "重新发布摘录",
      "撤回",
      "撤回本书",
      "确认发布",
      "刷新发布状态",
      "重新预览",
    ]) {
      expect(allButtonTexts).not.toContain(forbidden);
      expect(fullText).not.toContain(forbidden);
    }
    expect(fullText).not.toContain("访客可见");
    expect(fullText).not.toContain("访客不可见");
    expect(fullText).not.toContain("去 Console 编辑");
    expect(fullText).not.toContain("私人笔记");

    // 4) 保留查询与同步操作（能力清单与原始 ID 属技术噪音，UX-04 评审后移除）
    expect(allButtonTexts).toContain("查询");
    expect(allButtonTexts).toContain("抓取本书笔记");
    expect(allButtonTexts).toContain("核查书架");
    expect(fullText).not.toContain("能力：");
    expect(fullText).not.toContain("a-1234567890");
    expect(fullText).toContain("逐字划线内容");
  });

  it("每条 annotation 的 li 同时含 yuejian-feature__annotation 与 is-highlight / is-thought 类并显示文字标签", async () => {
    const spies = mockPageApis();
    const { AnnotationsPage } = await import("../src/reading/features/annotations-page");
    const root = mountAnnotationsPage(AnnotationsPage as Component);
    await flush();

    const bookButtons = findAll(
      root,
      (node) => classListOf(node).includes("yuejian-feature__list-item"),
    );
    (bookButtons[0].props.onClick as () => void)();
    await flush();

    // HIGHLIGHT 渲染校验
    const highlightLis = findAll(root, (node) => node.type === "li");
    expect(highlightLis).toHaveLength(1);
    expect(classListOf(highlightLis[0])).toContain("yuejian-feature__annotation");
    expect(classListOf(highlightLis[0])).toContain("is-highlight");
    expect(classListOf(highlightLis[0])).not.toContain("is-thought");
    const highlightText = textOf(highlightLis[0]);
    expect(highlightText).toContain("划线");
    expect(highlightText).toContain("逐字划线内容");
    expect(highlightText).toContain("第一章");

    // 切换 kind 为 THOUGHT 后校验
    const kindSelect = findAll(root, (node) => node.type === "select")[0];
    expect(kindSelect).toBeDefined();
    (kindSelect.props.onChange as (event: unknown) => void)({ target: { value: "THOUGHT" } });
    await flush();

    expect(spies.listAnnotations).toHaveBeenLastCalledWith(
      "e-1",
      { kind: "THOUGHT", page: 1, size: 50 },
      OWNER,
      expect.anything(),
    );
    const thoughtLis = findAll(root, (node) => node.type === "li");
    expect(thoughtLis).toHaveLength(1);
    expect(classListOf(thoughtLis[0])).toContain("yuejian-feature__annotation");
    expect(classListOf(thoughtLis[0])).toContain("is-thought");
    expect(classListOf(thoughtLis[0])).not.toContain("is-highlight");
    const thoughtText = textOf(thoughtLis[0]);
    expect(thoughtText).toContain("想法");
    expect(thoughtText).toContain("我的想法内容");
    expect(thoughtText).toContain("引用的划线原文");
    expect(thoughtText).toContain("第二章");
  });
});
