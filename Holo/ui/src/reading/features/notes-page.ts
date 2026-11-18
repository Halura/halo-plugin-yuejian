// 页面 3/6：私人笔记（主人，UI-R2 / t5，视觉依据 docs/design/ui-refresh/03-private-notes.html）。
//
// 调用点（全部主人数据接口，经 `OwnerContext` 保护）：
// - `GET /private-notes` 摘要列表（不含正文）；
// - 详情由复用组件 `NoteEditor` 调用 `GET /private-notes/{entryId}` 只读展示服务端 `bodyHtml`；
// - 编辑全迁 Console（DEC-030 / DEC-031 / UX-02）：前台无保存、无导出、无编辑控件，
//   顶部工具栏与只读正文操作区各提供一个「去 Console 编辑」链接（与 t2 一致）。
//
// 访客不可达本页（主人标签只在探测到主人后渲染）；若被误渲染，只显示提示且不发任何请求。

import "./notes.css";

import { defineComponent, h, ref, shallowRef, watch, type PropType, type VNodeChild } from "vue";

import { StatePanel } from "../components/state-panel";
import { listPrivateNotes, type OwnerContext } from "../../shared/api";
import type { NoteSummary } from "../../shared/contract";
import { RequestSequencer } from "../../shared/http";
import { formatLocalDateTime } from "../../shared/format";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import { NoteEditor, renderOwnerOnly } from "./note-editor";

const PAGE_SIZE = 20;

function consoleNotesHref(entryId?: string | null): string {
  return entryId
    ? `/console/yuejian/notes?entryId=${encodeURIComponent(entryId)}`
    : "/console/yuejian/notes";
}

function displayNoteListTitle(note: NoteSummary): string {
  const title = note.title?.trim();
  if (title) {
    return title;
  }
  const bookTitle = note.bookTitle?.trim();
  if (bookTitle) {
    return `《${bookTitle}》`;
  }
  return "未命名笔记";
}

function displayRevisionBadge(note: NoteSummary): string {
  const revision = note.revision?.trim();
  if (!revision || revision === "0") {
    return "未创建";
  }
  return `版本 ${revision}`;
}

function displayNoteMeta(note: NoteSummary): string {
  return [
    note.bookTitle?.trim() ? `《${note.bookTitle.trim()}》` : "",
    note.author?.trim() ?? "",
    formatLocalDateTime(note.updatedAt),
  ]
    .filter(Boolean)
    .join(" · ");
}

export const NotesPage = defineComponent({
  name: "YuejianNotesPage",
  props: {
    owner: {
      type: Object as PropType<OwnerContext | null>,
      default: null,
    },
  },
  setup(props) {
    const sequencer = new RequestSequencer();
    const page = ref(1);
    const query = ref("");
    const appliedQuery = ref("");
    const selected = shallowRef<NoteSummary | null>(null);

    const list = createLoader<{
      items: NoteSummary[];
      page: number;
      size: number;
      total: number;
    }>(sequencer, (data) => data.items.length === 0);

    const load = async () => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      await list.load(`notes:${appliedQuery.value}:${page.value}`, async (token) => {
        const { data } = await listPrivateNotes(
          {
            page: page.value,
            size: PAGE_SIZE,
            q: appliedQuery.value || undefined,
          },
          owner,
          token,
        );
        return { items: data.items, page: data.page, size: data.size, total: data.total };
      });
    };

    watch(
      () => props.owner,
      (nextOwner, prevOwner) => {
        if (nextOwner === prevOwner) {
          return;
        }
        sequencer.cancelAll();
        selected.value = null;
        page.value = 1;
        if (nextOwner) {
          void load();
        }
      },
    );

    const applySearch = () => {
      appliedQuery.value = query.value.trim();
      page.value = 1;
      selected.value = null;
      void load();
    };

    const clearSearch = () => {
      query.value = "";
      appliedQuery.value = "";
      page.value = 1;
      selected.value = null;
      void load();
    };

    void load();

    return () => {
      const owner = props.owner;
      if (!owner) {
        return h("div", { class: "yuejian-feature yuejian-notes" }, [renderOwnerOnly()]);
      }

      const rows = list.state.value;
      const topConsoleHref = consoleNotesHref(selected.value?.entryId);

      const toolbar = h("div", { class: "yuejian-feature__toolbar yuejian-notes__toolbar" }, [
        h("label", { class: "yuejian-feature__field is-inline yuejian-notes__search" }, [
          h("span", { class: "yuejian-notes__search-label" }, "搜索笔记"),
          h("input", {
            type: "search",
            class: "yuejian-notes__search-input",
            value: query.value,
            placeholder: "笔记标题或书名",
            onInput: (event: Event) => {
              query.value = (event.target as HTMLInputElement).value;
            },
            onKeyup: (event: KeyboardEvent) => {
              if (event.key === "Enter") {
                applySearch();
              }
            },
          }),
        ]),
        h("div", { class: "yuejian-notes__toolbar-actions" }, [
          h(
            "button",
            { type: "button", class: "yuejian-feature__button", onClick: applySearch },
            "查询",
          ),
          h(
            "button",
            { type: "button", class: "yuejian-feature__button", onClick: () => void load() },
            "刷新",
          ),
          h(
            "a",
            {
              class: "yuejian-feature__button is-primary yuejian-notes__console-link",
              href: topConsoleHref,
              target: "_blank",
              rel: "noopener",
            },
            "去 Console 编辑",
          ),
        ]),
      ]);

      // 无搜索关键词且整体为空或列表请求失败时，直接展示全宽空态 / 错误重试面板
      if (rows.status === "error" || (rows.status === "empty" && !appliedQuery.value)) {
        const panel = renderLoadState(rows, {
          empty: "还没有私人笔记",
          emptyDescription: "在书架里打开一本书或前往 Console 阅间笔记页，即可写下第一篇私人笔记。",
          rows: 4,
          onRetry: () => void load(),
          render: () => null,
        });
        return h("div", { class: "yuejian-feature yuejian-notes" }, [toolbar, panel]);
      }

      const listNode =
        rows.status === "empty" && appliedQuery.value
          ? h("div", { class: "yuejian-notes__list-card" }, [
              h(StatePanel, {
                variant: "empty",
                title: "没有匹配的笔记",
                description: "试试其它关键词，或清空搜索条件查看全部私人笔记。",
                actionLabel: "清空搜索",
                onAction: clearSearch,
              }),
              h("div", { class: "yuejian-feature__pager yuejian-notes__pager" }, [
                h("span", {}, pageSummary(1, PAGE_SIZE, 0)),
                h("div", { class: "yuejian-notes__pager-actions" }, [
                  h(
                    "button",
                    { type: "button", class: "yuejian-feature__button", disabled: true },
                    "上一页",
                  ),
                  h(
                    "button",
                    { type: "button", class: "yuejian-feature__button", disabled: true },
                    "下一页",
                  ),
                ]),
              ]),
            ])
          : h("div", { class: "yuejian-notes__list-card" }, [
              renderLoadState(rows, {
                empty: "还没有私人笔记",
                emptyDescription:
                  "在书架里打开一本书或前往 Console 阅间笔记页，即可写下第一篇私人笔记。",
                rows: 4,
                onRetry: () => void load(),
                render: (data) => {
                  const items: VNodeChild[] = data.items.map((note) => {
                    const isActive = selected.value?.entryId === note.entryId;
                    return h(
                      "button",
                      {
                        key: note.entryId,
                        type: "button",
                        "aria-pressed": isActive ? "true" : "false",
                        class: [
                          "yuejian-feature__list-item",
                          "yuejian-notes__list-item",
                          { "is-active": isActive },
                        ],
                        onClick: () => {
                          selected.value = note;
                        },
                      },
                      [
                        h("div", { class: "yuejian-notes__list-title-row" }, [
                          h(
                            "span",
                            { class: "yuejian-feature__list-title" },
                            displayNoteListTitle(note),
                          ),
                          h(
                            "span",
                            { class: "yuejian-notes__list-rev" },
                            displayRevisionBadge(note),
                          ),
                        ]),
                        h(
                          "span",
                          { class: "yuejian-feature__list-meta" },
                          displayNoteMeta(note),
                        ),
                      ],
                    );
                  });

                  return h("div", { class: "yuejian-feature__list yuejian-notes__list" }, [
                    ...items,
                    h("div", { class: "yuejian-feature__pager yuejian-notes__pager" }, [
                      h("span", {}, pageSummary(data.page, data.size, data.total)),
                      h("div", { class: "yuejian-notes__pager-actions" }, [
                        h(
                          "button",
                          {
                            type: "button",
                            class: "yuejian-feature__button",
                            disabled: data.page <= 1,
                            onClick: () => {
                              page.value = Math.max(1, data.page - 1);
                              void load();
                            },
                          },
                          "上一页",
                        ),
                        h(
                          "button",
                          {
                            type: "button",
                            class: "yuejian-feature__button",
                            disabled: data.page * data.size >= data.total,
                            onClick: () => {
                              page.value = data.page + 1;
                              void load();
                            },
                          },
                          "下一页",
                        ),
                      ]),
                    ]),
                  ]);
                },
              }),
            ]);

      const rightPane: VNodeChild = selected.value
        ? h(NoteEditor, {
            // T5-F1 第一道防线：切换笔记时用 key 重建组件（第二道在 NoteEditor 的 watch）。
            key: selected.value.entryId,
            entryId: selected.value.entryId,
            owner,
            bookTitle: selected.value.bookTitle?.trim() || "",
            onSaved: () => void load(),
          })
        : rows.status === "loading"
          ? h(
              "section",
              {
                class: "yuejian-notes__skeleton-card",
                "aria-hidden": "true",
              },
              [
                h("span", { class: "yuejian-skeleton yuejian-notes__skeleton-title" }),
                h("span", { class: "yuejian-skeleton yuejian-notes__skeleton-body" }),
              ],
            )
          : h(StatePanel, {
              variant: "info",
              title: "选择左侧一条笔记查看",
              description: "点击左侧任意书目查看已记录的私人笔记正文；编辑请前往 Console。",
            });

      return h("div", { class: "yuejian-feature yuejian-notes" }, [
        toolbar,
        h("div", { class: "yuejian-feature__split yuejian-notes__split" }, [
          h("div", { class: "yuejian-feature__split-main" }, [listNode]),
          h("div", { class: "yuejian-feature__split-side" }, [rightPane]),
        ]),
      ]);
    };
  },
});
