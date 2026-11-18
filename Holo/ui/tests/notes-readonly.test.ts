/**
 * UI-R2（t5）私人笔记页验证：左列表 + 右只读正文 + 双 Console 链接 + 访客隔离 + 红线检查。
 *
 * 【测试范围】
 * 1. 样式与设计稿边界：
 *    - notes.css 作用域严格限定在 .yuejian-root 且仅使用 .yuejian-notes__* / .yuejian-notes，
 *      不重定义 --yuejian-* 令牌，不含 #2563eb，不含站点导航栏选择器；
 *    - 03-private-notes.html 颜色令牌同步为 Jyf 变量优先 + #50e3c2 / #2c5e4f。
 * 2. 访客不可达（严禁泄露与请求）：
 *    - owner=null 被误渲染时只显示「私人笔记仅主人可见」，不发起任何 O 组 / 写接口请求。
 * 3. 只读查看与双 Console 链接（DEC-030 / DEC-031）：
 *    - 初始未选书展示引导态与顶部「去 Console 编辑」链接；
 *    - 选中条目后挂载 NoteEditor 展示服务端 bodyHtml，顶部与正文各有一个「去 Console 编辑」链接；
 *    - 全程无 textarea、无保存/删除/导出按钮与导出调用。
 * 4. 切书换数据与未建笔记空态：
 *    - 从书 A 切换到书 B 时，正文与两个 Console 链接同步更新，不残留上一本；
 *    - exists=false 时展示未建笔记空态。
 * 5. 四态、搜索、分页与红线（无角色胶囊/工程自白/内部 ID/ISO 直出）。
 */

import { readFileSync } from "node:fs";
import { resolve } from "node:path";

import { beforeEach, describe, expect, it, vi } from "vitest";
import { createRenderer, nextTick } from "vue";

import { NotesPage } from "../src/reading/features/notes-page";
import * as api from "../src/shared/api";
import type { NoteDetail, NoteSummary, PageData } from "../src/shared/contract";
import { YuejianApiError } from "../src/shared/http";

const OWNER = { csrfToken: "csrf-token-notes-t5" };

interface TestNode {
  kind: "element" | "text" | "comment";
  tag?: string;
  text?: string;
  props: Record<string, unknown>;
  children: TestNode[];
  parentNode: TestNode | null;
}

function hasClass(node: TestNode, className: string): boolean {
  const raw = node.props.class;
  const collect = (val: unknown): string[] => {
    if (typeof val === "string") return val.split(/\s+/).filter(Boolean);
    if (Array.isArray(val)) return val.flatMap(collect);
    if (val && typeof val === "object") {
      return Object.entries(val as Record<string, unknown>)
        .filter(([, active]) => Boolean(active))
        .map(([k]) => k);
    }
    return [];
  };
  return collect(raw).includes(className);
}

function findAll(root: TestNode, predicate: (node: TestNode) => boolean): TestNode[] {
  const results: TestNode[] = [];
  const walk = (node: TestNode) => {
    if (predicate(node)) {
      results.push(node);
    }
    for (const child of node.children) {
      walk(child);
    }
  };
  walk(root);
  return results;
}

function textOf(node: TestNode): string {
  if (node.kind === "text") {
    return node.text ?? "";
  }
  const own = typeof node.props.innerHTML === "string" ? ` ${node.props.innerHTML} ` : "";
  return own + node.children.map(textOf).join(" ");
}

function mountNotesPage(owner: { csrfToken: string } | null) {
  const makeNode = (kind: TestNode["kind"], tag?: string, text?: string): TestNode => ({
    kind,
    tag,
    text,
    props: {},
    children: [],
    parentNode: null,
  });

  const remove = (child: TestNode) => {
    const parent = child.parentNode;
    if (!parent) return;
    const index = parent.children.indexOf(child);
    if (index >= 0) {
      parent.children.splice(index, 1);
    }
    child.parentNode = null;
  };

  const renderer = createRenderer<TestNode, TestNode>({
    patchProp(el, key, _prev, next) {
      if (next == null) {
        delete el.props[key];
      } else {
        el.props[key] = next;
      }
    },
    insert(child, parent, anchor) {
      remove(child);
      child.parentNode = parent;
      const index = anchor ? parent.children.indexOf(anchor) : -1;
      if (index >= 0) {
        parent.children.splice(index, 0, child);
      } else {
        parent.children.push(child);
      }
    },
    remove,
    createElement: (tag) => makeNode("element", tag),
    createText: (text) => makeNode("text", undefined, text),
    createComment: () => makeNode("comment"),
    setText(node, text) {
      node.text = text;
    },
    setElementText(node, text) {
      node.children = text ? [makeNode("text", undefined, text)] : [];
    },
    parentNode: (node) => node.parentNode,
    nextSibling(node) {
      const parent = node.parentNode;
      if (!parent) return null;
      const index = parent.children.indexOf(node);
      return index >= 0 && index + 1 < parent.children.length ? parent.children[index + 1] : null;
    },
  });

  const container = makeNode("element", "div");
  const app = renderer.createApp(NotesPage, { owner });
  app.mount(container);

  return {
    container,
    unmount: () => app.unmount(),
  };
}

async function flush(rounds = 6): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await Promise.resolve();
    await nextTick();
  }
}

function listEnvelope(items: NoteSummary[], page = 1, total = items.length) {
  return {
    data: {
      items,
      page,
      size: 20,
      total,
    } as PageData<NoteSummary>,
    meta: { requestId: "req-notes-list", fetchedAt: "2026-11-17T10:00:00Z", stale: false },
  };
}

function detailEnvelope(over: Partial<NoteDetail> & { entryId: string }) {
  return {
    data: {
      exists: true,
      title: "笔记标题",
      bodyHtml: "<p>笔记正文</p>",
      markdown: "",
      revision: "1",
      updatedAt: "2026-11-12T13:15:00Z",
      ...over,
    } as NoteDetail,
    meta: { requestId: "req-note-detail", fetchedAt: "2026-11-17T10:00:00Z", stale: false },
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe("UI-R2（t5）样式与设计稿边界", () => {
  const notesCss = readFileSync(
    resolve(import.meta.dirname, "../src/reading/features/notes.css"),
    "utf8",
  );
  const notesTs = readFileSync(
    resolve(import.meta.dirname, "../src/reading/features/notes-page.ts"),
    "utf8",
  );
  const designHtml = readFileSync(
    resolve(import.meta.dirname, "../../docs/design/ui-refresh/03-private-notes.html"),
    "utf8",
  );

  it("notes.css 作用域严格限定在 .yuejian-root 且仅使用 .yuejian-notes__* 前缀", () => {
    const withoutComments = notesCss.replace(/\/\*[\s\S]*?\*\//g, "");
    const selectorLines = withoutComments
      .split("\n")
      .map((line) => line.trim())
      .filter((line) => line.startsWith(".yuejian-"));
    expect(selectorLines.length).toBeGreaterThan(0);
    for (const line of selectorLines) {
      expect(line.startsWith(".yuejian-root")).toBe(true);
    }

    const prefixedClasses = [...withoutComments.matchAll(/\.yuejian-([a-z0-9_-]+)/gi)].map(
      (match) => match[1],
    );
    for (const cls of prefixedClasses) {
      const ok = cls === "root" || cls === "notes" || cls.startsWith("notes__");
      expect(ok).toBe(true);
    }

    expect(notesCss.toLowerCase()).not.toContain("#2563eb");
    expect(notesCss).not.toContain("halo-site-navbar");
    expect(notesCss).not.toMatch(/--yuejian-[a-z0-9-]+\s*:/i);
    expect(notesTs).toContain('import "./notes.css"');
  });

  it("03-private-notes.html 设计稿颜色令牌已同步为 #50e3c2 / #2c5e4f 且无旧蓝 #2563eb", () => {
    const lowered = designHtml.toLowerCase();
    expect(lowered).not.toContain("#2563eb");
    expect(lowered).not.toContain("#3b82f6");
    expect(lowered).not.toContain("#60a5fa");
    expect(lowered).toContain("#50e3c2");
    expect(lowered).toContain("#2c5e4f");
    expect(designHtml).toContain("--yuejian-accent-strong");
    expect(designHtml).toContain("--yuejian-accent-ink");
  });

  it("notes-page.ts 不含角色胶囊、工程自白与写/导出 API 引用", () => {
    expect(notesTs).not.toContain("yuejian-role-pill");
    expect(notesTs).not.toContain("savePrivateNote");
    expect(notesTs).not.toContain("deletePrivateNote");
    expect(notesTs).not.toContain("exportPrivateNote");
    for (const jargon of ["P 组", "O 组", "M 组", "C 组", "O/C"]) {
      expect(notesTs).not.toContain(jargon);
    }
  });
});

describe("UI-R2（t5）私人笔记页行为与身份隔离", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("访客不可达：owner=null 时仅提示仅主人可见，绝不发起任何接口请求", async () => {
    const listSpy = vi.spyOn(api, "listPrivateNotes");
    const getSpy = vi.spyOn(api, "getPrivateNote");
    const saveSpy = vi.spyOn(api, "savePrivateNote");
    const exportSpy = vi.spyOn(api, "exportPrivateNoteHtml");

    const { container, unmount } = mountNotesPage(null);
    await flush();

    const text = textOf(container);
    expect(text).toContain("私人笔记仅主人可见");
    expect(text).toContain("当前会话被判定为访客");
    expect(findAll(container, (n) => n.tag === "input" || n.tag === "textarea")).toHaveLength(0);
    expect(findAll(container, (n) => n.tag === "a")).toHaveLength(0);
    expect(listSpy).not.toHaveBeenCalled();
    expect(getSpy).not.toHaveBeenCalled();
    expect(saveSpy).not.toHaveBeenCalled();
    expect(exportSpy).not.toHaveBeenCalled();

    unmount();
  });

  it("只读展示、双「去 Console 编辑」链接、无保存/无导出/无编辑控件（DEC-030 / DEC-031）", async () => {
    vi.spyOn(api, "listPrivateNotes").mockResolvedValueOnce(
      listEnvelope([
        {
          entryId: "e-alpha-1",
          revision: "4",
          title: "工具理性与判断力",
          bookTitle: "2030倒计时",
          author: "史塔克",
          updatedAt: "2026-11-12T13:15:00Z",
        },
      ]),
    );
    vi.spyOn(api, "getPrivateNote").mockResolvedValueOnce(
      detailEnvelope({
        entryId: "e-alpha-1",
        title: "工具理性与判断力",
        bodyHtml: "<p>读完之后的判断力沉淀。</p>",
        revision: "4",
        updatedAt: "2026-11-12T13:15:00Z",
      }),
    );
    const saveSpy = vi.spyOn(api, "savePrivateNote");
    const deleteSpy = vi.spyOn(api, "deletePrivateNote");
    const exportHtmlSpy = vi.spyOn(api, "exportPrivateNoteHtml");
    const exportMdSpy = vi.spyOn(api, "exportPrivateNoteMarkdown");

    const { container, unmount } = mountNotesPage(OWNER);
    await flush();

    // 初始未选书：右侧未选书引导态，顶部有 Console 链接（R2-04：无工程自白）
    const emptyGuideText = textOf(container);
    expect(emptyGuideText).toContain("选择左侧一条笔记查看");
    expect(emptyGuideText).toContain("点击左侧任意书目查看已记录的私人笔记正文；编辑请前往 Console。");
    expect(emptyGuideText).not.toContain("前台仅提供只读");
    const initialLinks = findAll(
      container,
      (n) => n.tag === "a" && textOf(n).trim() === "去 Console 编辑",
    );
    expect(initialLinks).toHaveLength(1);
    expect(initialLinks[0].props.href).toBe("/console/yuejian/notes");

    // 点击左侧书籍条目
    const listButtons = findAll(
      container,
      (n) => n.tag === "button" && hasClass(n, "yuejian-notes__list-item"),
    );
    expect(listButtons).toHaveLength(1);
    (listButtons[0].props.onClick as () => void)();
    await flush();

    // 右侧渲染只读 NoteEditor（bodyHtml + 顶部与正文各一个 Console 链接）
    const text = textOf(container);
    expect(text).toContain("私人笔记 · 《2030倒计时》");
    expect(text).toContain("读完之后的判断力沉淀。");
    expect(text).not.toContain("2026-11-12T13:15:00Z");

    const consoleLinks = findAll(
      container,
      (n) => n.tag === "a" && textOf(n).trim() === "去 Console 编辑",
    );
    expect(consoleLinks).toHaveLength(2);
    for (const link of consoleLinks) {
      expect(link.props.href).toBe("/console/yuejian/notes?entryId=e-alpha-1");
      expect(link.props.target).toBe("_blank");
      expect(String(link.props.rel ?? "")).toContain("noopener");
    }

    // 严格只读：无 textarea、无非搜索 input、无保存/导出/删除
    expect(findAll(container, (n) => n.tag === "textarea")).toHaveLength(0);
    const inputs = findAll(container, (n) => n.tag === "input");
    expect(inputs).toHaveLength(1);
    expect(inputs[0].props.type).toBe("search");

    const buttonLabels = findAll(container, (n) => n.tag === "button").map((b) => textOf(b).trim());
    for (const forbidden of ["保存", "导出", "导出 HTML", "导出 Markdown", "删除"]) {
      expect(buttonLabels).not.toContain(forbidden);
      expect(text).not.toContain(forbidden);
    }
    expect(saveSpy).not.toHaveBeenCalled();
    expect(deleteSpy).not.toHaveBeenCalled();
    expect(exportHtmlSpy).not.toHaveBeenCalled();
    expect(exportMdSpy).not.toHaveBeenCalled();

    unmount();
  });

  it("切书换数据与未建笔记空态：切换书目同步替换正文与 Console 链接，不残留上一本", async () => {
    vi.spyOn(api, "listPrivateNotes").mockResolvedValueOnce(
      listEnvelope([
        {
          entryId: "e-book-a",
          revision: "2",
          title: "书 A 笔记标题",
          bookTitle: "书 A",
          author: "作者甲",
          updatedAt: "2026-11-01T10:00:00Z",
        },
        {
          entryId: "e-book-b",
          revision: "0",
          title: "",
          bookTitle: "书 B",
          author: "作者乙",
          updatedAt: null,
        },
      ]),
    );
    const getSpy = vi
      .spyOn(api, "getPrivateNote")
      .mockResolvedValueOnce(
        detailEnvelope({
          entryId: "e-book-a",
          title: "书 A 笔记标题",
          bodyHtml: "<p>书 A 的专属正文内容</p>",
          revision: "2",
        }),
      )
      .mockResolvedValueOnce(
        detailEnvelope({
          entryId: "e-book-b",
          exists: false,
          title: "",
          bodyHtml: "",
          revision: null,
          updatedAt: null,
        }),
      );

    const { container, unmount } = mountNotesPage(OWNER);
    await flush();

    const listButtons = findAll(
      container,
      (n) => n.tag === "button" && hasClass(n, "yuejian-notes__list-item"),
    );
    expect(listButtons).toHaveLength(2);

    // 选中书 A
    (listButtons[0].props.onClick as () => void)();
    await flush();
    expect(textOf(container)).toContain("书 A 的专属正文内容");
    expect(getSpy).toHaveBeenCalledWith("e-book-a", OWNER, expect.anything());

    // 切换到尚未建笔记的书 B
    const refreshedButtons = findAll(
      container,
      (n) => n.tag === "button" && hasClass(n, "yuejian-notes__list-item"),
    );
    (refreshedButtons[1].props.onClick as () => void)();
    await flush();

    const afterText = textOf(container);
    expect(getSpy).toHaveBeenCalledWith("e-book-b", OWNER, expect.anything());
    expect(afterText).not.toContain("书 A 的专属正文内容");
    expect(afterText).toContain("当前书籍尚未创建私人笔记");
    expect(afterText).toContain("尚未创建笔记");

    const consoleLinks = findAll(
      container,
      (n) => n.tag === "a" && textOf(n).trim() === "去 Console 编辑",
    );
    expect(consoleLinks).toHaveLength(2);
    for (const link of consoleLinks) {
      expect(link.props.href).toBe("/console/yuejian/notes?entryId=e-book-b");
    }

    unmount();
  });

  it("四态覆盖：加载骨架、无笔记空态、错误重试恢复", async () => {
    const pending = deferred<ReturnType<typeof listEnvelope>>();
    const listSpy = vi
      .spyOn(api, "listPrivateNotes")
      .mockReturnValueOnce(pending.promise as never)
      .mockRejectedValueOnce(
        new YuejianApiError({
          code: "UPSTREAM_TIMEOUT",
          status: 504,
          retryable: true,
          requestId: "req-err",
          message: "读取私人笔记超时，请重试。",
        }),
      )
      .mockResolvedValueOnce(listEnvelope([]));

    const { container, unmount } = mountNotesPage(OWNER);
    await flush(2);

    // 1. 加载骨架态
    expect(findAll(container, (n) => hasClass(n, "yuejian-state--loading"))).toHaveLength(1);
    expect(findAll(container, (n) => hasClass(n, "yuejian-state__skeleton-row")).length).toBeGreaterThan(0);
    expect(findAll(container, (n) => hasClass(n, "yuejian-notes__skeleton-card"))).toHaveLength(1);

    // 触发第一次请求完成但用刷新进入失败态
    pending.resolve(
      listEnvelope([
        {
          entryId: "e-temp",
          revision: "1",
          title: "临时笔记",
          bookTitle: "临时书",
          updatedAt: "2026-11-10T08:00:00Z",
        },
      ]),
    );
    await flush();

    const refreshBtn = findAll(
      container,
      (n) => n.tag === "button" && textOf(n).trim() === "刷新",
    )[0];
    (refreshBtn.props.onClick as () => void)();
    await flush();

    // 2. 错误态 + 重试按钮
    expect(textOf(container)).toContain("读取私人笔记超时，请重试。");
    const retryBtn = findAll(
      container,
      (n) => n.tag === "button" && hasClass(n, "yuejian-state__action"),
    )[0];
    expect(textOf(retryBtn).trim()).toBe("重试");
    (retryBtn.props.onClick as () => void)();
    await flush();

    // 3. 空态（0 条笔记，不展示未选书矛盾文案）
    expect(listSpy).toHaveBeenCalledTimes(3);
    expect(textOf(container)).toContain("还没有私人笔记");
    expect(textOf(container)).not.toContain("选择左侧一条笔记查看");

    unmount();
  });

  it("搜索、清空搜索、分页与缺省标题不直出内部 ID", async () => {
    const page1Item: NoteSummary = {
      entryId: "e-hidden-internal-id-99",
      bookId: "b-hidden-id-88",
      revision: "1",
      title: "",
      bookTitle: "",
      updatedAt: null,
    };
    const page2Item: NoteSummary = {
      entryId: "e-page-2",
      revision: "3",
      title: "第二页笔记",
      bookTitle: "乡土中国",
      updatedAt: "2026-10-15T08:12:00Z",
    };

    const listSpy = vi
      .spyOn(api, "listPrivateNotes")
      .mockResolvedValueOnce(listEnvelope([page1Item], 1, 25))
      .mockResolvedValueOnce(listEnvelope([page2Item], 2, 25))
      .mockResolvedValueOnce(listEnvelope([], 1, 0))
      .mockResolvedValueOnce(listEnvelope([page1Item], 1, 25));

    const { container, unmount } = mountNotesPage(OWNER);
    await flush();

    // 标题/书名都为空时不直出 entryId / bookId
    const initialText = textOf(container);
    expect(initialText).toContain("未命名笔记");
    expect(initialText).not.toContain("e-hidden-internal-id-99");
    expect(initialText).not.toContain("b-hidden-id-88");

    // 翻页：点击下一页
    const nextBtn = findAll(
      container,
      (n) => n.tag === "button" && textOf(n).trim() === "下一页",
    )[0];
    expect(nextBtn.props.disabled).toBe(false);
    (nextBtn.props.onClick as () => void)();
    await flush();
    expect(listSpy).toHaveBeenLastCalledWith({ page: 2, size: 20, q: undefined }, OWNER, expect.anything());
    expect(textOf(container)).toContain("第二页笔记");

    // 搜索无匹配 → 清空搜索
    const searchInput = findAll(container, (n) => n.tag === "input")[0];
    (searchInput.props.onInput as (e: { target: { value: string } }) => void)({
      target: { value: "不存在的书" },
    });
    const queryBtn = findAll(
      container,
      (n) => n.tag === "button" && textOf(n).trim() === "查询",
    )[0];
    (queryBtn.props.onClick as () => void)();
    await flush();

    expect(listSpy).toHaveBeenLastCalledWith(
      { page: 1, size: 20, q: "不存在的书" },
      OWNER,
      expect.anything(),
    );
    expect(textOf(container)).toContain("没有匹配的笔记");

    const clearBtn = findAll(
      container,
      (n) => n.tag === "button" && hasClass(n, "yuejian-state__action"),
    )[0];
    expect(textOf(clearBtn).trim()).toBe("清空搜索");
    (clearBtn.props.onClick as () => void)();
    await flush();

    expect(listSpy).toHaveBeenLastCalledWith(
      { page: 1, size: 20, q: undefined },
      OWNER,
      expect.anything(),
    );
    expect(textOf(container)).toContain("未命名笔记");
    expect(listSpy).toHaveBeenCalledTimes(4);

    unmount();
  });
});
