/**
 * F05-7 只读回归测试：T5-F1 切换条目不得串数据，前台只读展示与导出。
 *
 * 【测试范围】
 * A. 切换条目数据隔离与防串扰
 *    A1 切换 entryId → 重新装载新条目内容（显示新正文，不残留上一本）。
 *    A2 切换后旧条目的慢装载响应不得写进新视图。
 *    A3 切换 entryId 时「去 Console 编辑」链接的 href 同步指向新条目。
 *    A4 切换 entryId 时导出操作针对当前新 entryId 发起。
 * B. 只读状态保证
 *    B1 只读保证：不渲染保存按钮，不发起任何 PUT 请求。
 *    B2 只读保证：暴露的 isDirty 恒为 false，无未保存修改标记。
 *    B3 快速连续切换多个条目：只有最终条目的内容与 Console 链接生效。
 */

import { beforeEach, describe, expect, it, vi } from "vitest";
import { nextTick, reactive, type VNode } from "vue";

import { NoteEditor } from "../src/reading/features/note-editor";
import type { NoteDetail } from "../src/shared/contract";
import * as api from "../src/shared/api";

const OWNER = { csrfToken: "csrf-token-t9" };

function envelope(detail: Partial<NoteDetail> & { entryId: string; bodyHtml?: string; markdown?: string }) {
  return {
    data: {
      exists: true,
      title: "",
      revision: "1",
      updatedAt: "2026-10-15T00:00:00Z",
      bodyHtml: detail.bodyHtml ?? detail.markdown ?? "",
      markdown: detail.markdown ?? "",
      ...detail,
    } as NoteDetail,
    meta: { requestId: "req-t9", fetchedAt: "2026-10-15T00:00:00Z", stale: false },
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function makeProps(entryId: string, bookTitle: string) {
  return reactive({ entryId, owner: OWNER, bookTitle });
}

function setupEditor(props: ReturnType<typeof makeProps>) {
  const ctx = { emit: vi.fn(), attrs: {}, slots: {}, expose: vi.fn() };
  const setupFn = NoteEditor.setup as unknown as (p: unknown, c: unknown) => () => VNode;
  return { render: setupFn(props, ctx), ctx };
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

function textOf(node: unknown): string {
  const parts: string[] = [];
  walk(node, (n) => {
    if (typeof n.children === "string") {
      parts.push(n.children);
    }
  });
  return parts.join(" ");
}

function htmlOf(root: unknown): string {
  let found = "";
  walk(root, (n) => {
    const props = n.props as Record<string, unknown> | undefined;
    if (props && typeof props.innerHTML === "string") {
      found += props.innerHTML;
    }
  });
  return found;
}

function findConsoleLink(root: unknown): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    if (found || n.type !== "a") {
      return;
    }
    const children = n.children;
    const text = Array.isArray(children) ? children.join("") : children;
    if (text === "去 Console 编辑") {
      found = n;
    }
  });
  return found;
}

function findButton(root: unknown, label: string): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    if (found || n.type !== "button") {
      return;
    }
    const children = n.children;
    const text = Array.isArray(children) ? children.join("") : children;
    if (text === label) {
      found = n;
    }
  });
  return found;
}

async function flush(): Promise<void> {
  await nextTick();
  await nextTick();
  await Promise.resolve();
}

describe("T5-F1：切换 entryId 不得串数据 (前台只读模式)", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("A1 切换 entryId → 装载新条目内容（显示新正文，不残留上一本）", async () => {
    const getSpy = vi
      .spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>A 的正文</p>", revision: "1" }),
      )
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", bodyHtml: "<p>B 的正文</p>", revision: "2" }),
      );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("A 的正文");
    });

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("B 的正文");
    });
    expect(getSpy).toHaveBeenLastCalledWith("B", OWNER, expect.anything());
    expect(htmlOf(render())).not.toContain("A 的正文");
  });

  it("A2 切换后旧条目的慢装载响应不得写进新视图", async () => {
    const slowA = deferred<ReturnType<typeof envelope>>();
    vi.spyOn(api, "getPrivateNote")
      .mockReturnValueOnce(slowA.promise as never)
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", bodyHtml: "<p>B 的正文</p>", revision: "2" }),
      );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("B 的正文");
    });

    // A 的慢响应此刻才回来
    slowA.resolve(
      envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>A 的正文</p>", revision: "1" }),
    );
    await flush();
    await flush();

    expect(htmlOf(render())).toContain("B 的正文");
    expect(htmlOf(render())).not.toContain("A 的正文");
  });

  it("A3 切换 entryId 时「去 Console 编辑」链接的 href 同步指向新条目", async () => {
    vi.spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>A 的正文</p>", revision: "1" }),
      )
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", bodyHtml: "<p>B 的正文</p>", revision: "2" }),
      );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("A 的正文");
    });

    let consoleLink = findConsoleLink(render());
    expect(consoleLink).toBeDefined();
    expect((consoleLink?.props as Record<string, unknown>)?.href).toBe("/console/yuejian/notes?entryId=A");

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("B 的正文");
    });

    consoleLink = findConsoleLink(render());
    expect(consoleLink).toBeDefined();
    expect((consoleLink?.props as Record<string, unknown>)?.href).toBe("/console/yuejian/notes?entryId=B");
  });

  it("A4 切换 entryId 时导出操作针对当前新 entryId 发起", async () => {
    vi.spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>A 的正文</p>", revision: "1" }),
      )
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", bodyHtml: "<p>B 的正文</p>", revision: "2" }),
      );

    const exportSpy = vi.spyOn(api, "exportPrivateNoteMarkdown").mockResolvedValue({
      status: 200,
      text: "<html><body>B 的导出</body></html>",
      contentDisposition: 'attachment; filename="note-B.html"',
      contentType: "text/html;charset=utf-8",
    });

    globalThis.URL.createObjectURL = vi.fn().mockReturnValue("blob:test-b");
    globalThis.URL.revokeObjectURL = vi.fn();

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("A 的正文");
    });

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();
    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("B 的正文");
    });

    const exportBtn = findButton(render(), "导出 HTML");
    expect(exportBtn).toBeDefined();
    await (exportBtn?.props as Record<string, unknown>)?.onClick?.();

    expect(exportSpy).toHaveBeenCalledTimes(1);
    expect(exportSpy).toHaveBeenCalledWith("B", OWNER, expect.anything());
  });
});

describe("T5-F2：只读状态与无写请求保证", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("B1 只读保证：不渲染保存按钮，不发起任何 PUT 请求", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(
      envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>原稿内容</p>", revision: "1" }),
    );
    const saveSpy = vi.spyOn(api, "savePrivateNote");

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("原稿内容");
    });

    // 验证无「保存」按钮
    const saveBtn = findButton(render(), "保存");
    expect(saveBtn).toBeUndefined();

    // 验证 savePrivateNote 零调用
    expect(saveSpy).not.toHaveBeenCalled();
  });

  it("B2 只读保证：暴露的 isDirty 恒为 false，无未保存修改标记", async () => {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(
      envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>原稿</p>", revision: "1" }),
    );

    const props = makeProps("A", "书A");
    const { render, ctx } = setupEditor(props);

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("原稿");
    });

    // 验证暴露的 isDirty 为 false
    expect(ctx.expose).toHaveBeenCalled();
    const exposedArgs = ctx.expose.mock.calls[0][0] as { isDirty: () => boolean };
    expect(exposedArgs.isDirty()).toBe(false);

    // 界面不包含「有未保存修改」
    expect(textOf(render())).not.toContain("有未保存修改");
  });

  it("B3 快速连续切换多个条目：只有最终条目的内容与 Console 链接生效", async () => {
    const deferA = deferred<ReturnType<typeof envelope>>();
    const deferB = deferred<ReturnType<typeof envelope>>();
    const deferC = deferred<ReturnType<typeof envelope>>();

    vi.spyOn(api, "getPrivateNote")
      .mockReturnValueOnce(deferA.promise as never)
      .mockReturnValueOnce(deferB.promise as never)
      .mockReturnValueOnce(deferC.promise as never);

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    props.entryId = "C";
    props.bookTitle = "书C";
    await flush();

    // 乱序完成响应：先 B，再 A，最后 C
    deferB.resolve(envelope({ entryId: "B", exists: true, title: "书B", bodyHtml: "<p>B 正文</p>" }));
    await flush();
    deferA.resolve(envelope({ entryId: "A", exists: true, title: "书A", bodyHtml: "<p>A 正文</p>" }));
    await flush();
    deferC.resolve(envelope({ entryId: "C", exists: true, title: "书C", bodyHtml: "<p>C 最终正文</p>" }));
    await flush();

    await vi.waitFor(() => {
      expect(htmlOf(render())).toContain("C 最终正文");
    });

    expect(htmlOf(render())).not.toContain("A 正文");
    expect(htmlOf(render())).not.toContain("B 正文");

    const link = findConsoleLink(render());
    expect((link?.props as Record<string, unknown>)?.href).toBe("/console/yuejian/notes?entryId=C");
  });
});
