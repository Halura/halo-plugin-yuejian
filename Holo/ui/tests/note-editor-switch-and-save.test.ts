/**
 * B08 修复（t9）回归测试：T5-F1 切换条目不得串数据、T5-F2 保存期间的输入不得被静默覆盖。
 *
 * 【测试范围】
 * A. T5-F1（跨书静默覆盖，blocker）
 *    A1 切换 entryId → 重新装载新条目内容（不残留上一本正文）。
 *    A2 切换后旧条目的**慢装载响应**不得写进新表单。
 *    A3 切换 entryId 清空上一本的冲突态与「未保存修改」标记。
 *    A4 切换后点保存 → 必须发送**新条目的 entryId 与新内容**（不得把上一本正文写进新书）。
 * B. T5-F2（保存期间新输入被静默回退，high）
 *    B1 保存期间继续输入 → 响应回来不覆盖新输入，且如实提示「新改动尚未保存」。
 *    B2 保存期间未再改动 → 正常写回服务端内容并提示「已保存。」（保证正常路径没被改坏）。
 *    B3「保留我的输入并覆盖服务端」在保存期间的新输入同样不被覆盖。
 *
 * 【与 RequestSequencer 的分工】sequencer 拦的是「过期响应」（切书/重搜后旧请求的响应），
 * 拦不住「同一个保存请求期间用户又改动了输入」——B1/B3 正是后者的回归。
 *
 * 【诚实边界】本文件用「直接调用 setup() + 受控 Promise + 驱动渲染函数」验证组件状态机；
 * 它**不**替代真实浏览器/真实 HTTP 的复验（那部分证据见 handoff §15 与 scripts/b08-t05-e2e.sh）。
 */

import { beforeEach, describe, expect, it, vi } from "vitest";
import { nextTick, reactive, type VNode } from "vue";

import { NoteEditor } from "../src/reading/features/note-editor";
import { YuejianApiError } from "../src/shared/http";
import type { NoteDetail } from "../src/shared/contract";
import * as api from "../src/shared/api";

/* ------------------------------------------------------------------ 测试工具 */

const OWNER = { csrfToken: "csrf-token-t9" };

function envelope(detail: Partial<NoteDetail> & { entryId: string; markdown: string }) {
  return {
    data: {
      exists: true,
      title: "",
      revision: "1",
      updatedAt: "2026-10-15T00:00:00Z",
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
  // 真实使用中 props 是 Vue 的（浅）响应式对象；直接调 setup() 时也要用 reactive，
  // 否则 `watch(() => props.entryId)` 没有依赖可追踪、不会触发（真实环境一定触发）。
  return reactive({ entryId, owner: OWNER, bookTitle });
}

function setupEditor(props: ReturnType<typeof makeProps>) {
  const ctx = { emit: vi.fn(), attrs: {}, slots: {}, expose: () => {} };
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

function findByType(root: unknown, type: string): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    if (!found && n.type === type) {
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

function findNotice(root: unknown, className: string): Record<string, unknown> | undefined {
  let found: Record<string, unknown> | undefined;
  walk(root, (n) => {
    const cls = n.props && (n.props as Record<string, unknown>).class;
    if (!found && typeof cls === "string" && cls.includes(className)) {
      found = n;
    }
  });
  return found;
}

function textareaValue(root: unknown): string | undefined {
  const node = findByType(root, "textarea");
  const props = node?.props as Record<string, unknown> | undefined;
  return props ? (props.value as string | undefined) : undefined;
}

function typeInto(root: unknown, type: "input" | "textarea", value: string): void {
  const node = findByType(root, type);
  const props = node?.props as Record<string, unknown> | undefined;
  const onInput = props?.onInput as ((event: Event) => void) | undefined;
  expect(onInput).toBeTypeOf("function");
  onInput!({ target: { value } } as unknown as Event);
}

async function flush(): Promise<void> {
  await nextTick();
  await nextTick();
  await Promise.resolve();
}

/* ------------------------------------------------------------------ A. T5-F1 */

describe("T5-F1：切换 entryId 不得串数据", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("A1 切换 entryId → 装载新条目内容并替换表单（不残留上一本正文）", async () => {
    const getSpy = vi
      .spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", markdown: "A 的正文", revision: "1" }),
      )
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", markdown: "B 的正文", revision: "2" }),
      );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("A 的正文");
    });

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("B 的正文");
    });
    expect(getSpy).toHaveBeenLastCalledWith("B", OWNER, expect.anything());
    expect(textOf(render())).not.toContain("A 的正文");
  });

  it("A2 切换后旧条目的慢装载响应不得写进新表单", async () => {
    const slowA = deferred<ReturnType<typeof envelope>>();
    vi.spyOn(api, "getPrivateNote")
      .mockReturnValueOnce(slowA.promise as never) // A 的装载先挂起
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", markdown: "B 的正文", revision: "2" }),
      );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("B 的正文");
    });

    // A 的慢响应此刻才回来（真实浏览器里这一条可能是被 abort 的，这里显式模拟“还是回来了”）
    slowA.resolve(
      envelope({ entryId: "A", exists: true, title: "书A", markdown: "A 的正文", revision: "1" }),
    );
    await flush();
    await flush();

    expect(textareaValue(render())).toBe("B 的正文");
    expect(textOf(render())).not.toContain("A 的正文");
  });

  it("A3 切换 entryId 会清空上一本的冲突态与未保存标记", async () => {
    vi.spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", markdown: "A 的正文", revision: "1" }),
      )
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", markdown: "B 的正文", revision: "2" }),
      );
    vi.spyOn(api, "savePrivateNote").mockRejectedValueOnce(
      new YuejianApiError({
        code: "VERSION_CONFLICT",
        status: 409,
        retryable: false,
        requestId: "req-409",
        message: "版本不符",
      }),
    );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("A 的正文");
    });

    typeInto(render(), "textarea", "A 的未保存草稿");
    await flush();
    await findButton(render(), "保存")!.props!.onClick!();
    await flush();

    expect(textOf(render())).toContain("保存冲突：服务端版本已变化");

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();

    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("B 的正文");
    });
    const after = render();
    expect(textOf(after)).not.toContain("保存冲突");
    expect(textOf(after)).not.toContain("A 的未保存草稿");
    expect(textOf(after)).not.toContain("有未保存修改");
  });

  it("A4 切换后保存：发送新 entryId 与新内容（不得把上一本正文写进新书）", async () => {
    vi.spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", markdown: "A 的正文", revision: "1" }),
      )
      .mockResolvedValueOnce(
        envelope({ entryId: "B", exists: true, title: "书B", markdown: "B 的正文", revision: "2" }),
      );
    const saveSpy = vi.spyOn(api, "savePrivateNote").mockResolvedValueOnce(
      envelope({ entryId: "B", exists: true, title: "书B", markdown: "B 的正文", revision: "3" }),
    );

    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);

    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("A 的正文");
    });

    props.entryId = "B";
    props.bookTitle = "书B";
    await flush();
    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("B 的正文");
    });

    await findButton(render(), "保存")!.props!.onClick!();
    await flush();

    expect(saveSpy).toHaveBeenCalledTimes(1);
    expect(saveSpy).toHaveBeenCalledWith(
      "B",
      { title: "书B", markdown: "B 的正文", expectedRevision: "2" },
      OWNER,
      expect.anything(),
    );
  });
});

/* ------------------------------------------------------------------ B. T5-F2 */

describe("T5-F2：保存期间的新输入不得被静默覆盖", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  async function mountLoadedBook() {
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(
      envelope({ entryId: "A", exists: true, title: "书A", markdown: "原稿", revision: "1" }),
    );
    const props = makeProps("A", "书A");
    const { render } = setupEditor(props);
    await vi.waitFor(() => {
      expect(textareaValue(render())).toBe("原稿");
    });
    return { props, render };
  }

  it("B1 保存期间继续输入 → 输入不被覆盖，且如实提示新改动未保存", async () => {
    const { render } = await mountLoadedBook();
    const pending = deferred<ReturnType<typeof envelope>>();
    vi.spyOn(api, "savePrivateNote").mockReturnValueOnce(pending.promise as never);

    typeInto(render(), "textarea", "# 第一稿（提交的）");
    await flush();
    await findButton(render(), "保存")!.props!.onClick!();
    await flush();

    // 请求在途中用户继续输入
    typeInto(render(), "textarea", "# 第二稿（保存期间的新输入）");
    await flush();
    expect(textareaValue(render())).toBe("# 第二稿（保存期间的新输入）");

    // 慢响应回来（服务端保存的是第一稿）
    pending.resolve(
      envelope({
        entryId: "A",
        exists: true,
        title: "书A",
        markdown: "# 第一稿（提交的）",
        revision: "2",
      }),
    );
    await flush();
    await flush();

    const after = render();
    expect(textareaValue(after)).toBe("# 第二稿（保存期间的新输入）");
    expect(textOf(after)).toContain("你在保存期间的新改动尚未保存");
    expect(textOf(after)).toContain("服务端版本 2");
    expect(textOf(after)).toContain("有未保存修改");
  });

  it("B2 保存期间未改动 → 正常写回服务端内容并提示「已保存。」（正常路径未被改坏）", async () => {
    const { render } = await mountLoadedBook();
    vi.spyOn(api, "savePrivateNote").mockResolvedValueOnce(
      envelope({
        entryId: "A",
        exists: true,
        title: "书A",
        markdown: "# 只有一稿",
        revision: "2",
      }),
    );

    typeInto(render(), "textarea", "# 只有一稿");
    await flush();
    await findButton(render(), "保存")!.props!.onClick!();
    await flush();

    const after = render();
    expect(textareaValue(after)).toBe("# 只有一稿");
    expect(textOf(after)).toContain("已保存。");
    expect(textOf(after)).not.toContain("尚未保存");
  });

  it("B3「保留我的输入并覆盖服务端」在保存期间的新输入同样不被覆盖", async () => {
    const { render } = await mountLoadedBook();
    const overwritePending = deferred<ReturnType<typeof envelope>>();
    vi.spyOn(api, "getPrivateNote")
      // 冲突后点“覆盖”会重新读一次最新版本
      .mockResolvedValueOnce(
        envelope({ entryId: "A", exists: true, title: "书A", markdown: "别人的稿", revision: "9" }),
      );
    vi.spyOn(api, "savePrivateNote")
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "VERSION_CONFLICT",
          status: 409,
          retryable: false,
          requestId: "req-409-b3",
          message: "版本不符",
        }),
      )
      .mockReturnValueOnce(overwritePending.promise as never);

    typeInto(render(), "textarea", "# 我的草稿");
    await flush();
    await findButton(render(), "保存")!.props!.onClick!();
    await flush();
    expect(textOf(render())).toContain("保存冲突：服务端版本已变化");

    await findButton(render(), "保留我的输入并覆盖服务端")!.props!.onClick!();
    await flush();

    // 覆盖请求在途中继续输入
    typeInto(render(), "textarea", "# 覆盖期间的新输入");
    await flush();
    expect(textareaValue(render())).toBe("# 覆盖期间的新输入");

    // 慢响应回来（服务端保存的是提交时的快照「# 我的草稿」）
    overwritePending.resolve(
      envelope({ entryId: "A", exists: true, title: "书A", markdown: "# 我的草稿", revision: "10" }),
    );
    await flush();
    await flush();

    const after = render();
    expect(textareaValue(after)).toBe("# 覆盖期间的新输入");
    expect(textOf(after)).toContain("服务端版本 10");
    expect(textOf(after)).toContain("你在保存期间的新改动尚未保存");
  });
});
