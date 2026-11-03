// 页面 2/6：私人笔记（主人，Branch B08 / T09）。
//
// 调用点（全部 O 组，写端点经 `OwnerContext` 带 `X-Yuejian-CSRF`）：
// - `GET O/private-notes`（docs/openapi.yaml:707-740）摘要列表（**不含正文**）；
// - `GET O/private-notes/{entryId}`（:742-778）详情（未创建返回 `exists=false` 空骨架）；
// - 保存/导出在 `NoteEditor` 内（:780-855 / :912-953），409 交用户决定。
//
// 访客不可达本页（主人标签只在探测到主人后渲染）；若被误渲染，只显示提示且不发任何请求。

import { defineComponent, h, ref, shallowRef, type PropType, type VNodeChild } from "vue";

import { StatePanel } from "../components/state-panel";
import { listPrivateNotes, type OwnerContext } from "../../shared/api";
import type { NoteSummary } from "../../shared/contract";
import { RequestSequencer } from "../../shared/http";
import { formatLocalDateTime } from "../../shared/format";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import { NoteEditor, renderOwnerOnly } from "./note-editor";

const PAGE_SIZE = 20;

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

    const applySearch = () => {
      appliedQuery.value = query.value.trim();
      page.value = 1;
      selected.value = null;
      void load();
    };

    void load();

    return () => {
      const owner = props.owner;
      if (!owner) {
        return renderOwnerOnly();
      }

      const rows = list.state.value;
      const listNode = renderLoadState(rows, {
        empty: appliedQuery.value ? "没有匹配的笔记" : "还没有私人笔记",
        emptyDescription: appliedQuery.value
          ? "试试其它关键词。"
          : "在书架里打开一本书即可写第一篇笔记。",
        rows: 4,
        onRetry: () => void load(),
        render: (data) => {
          const items: VNodeChild[] = data.items.map((note) =>
            h(
              "button",
              {
                key: note.entryId,
                type: "button",
                class: [
                  "yuejian-feature__list-item",
                  { "is-active": selected.value?.entryId === note.entryId },
                ],
                onClick: () => {
                  selected.value = note;
                },
              },
              [
                h(
                  "span",
                  { class: "yuejian-feature__list-title" },
                  note.title?.trim() || note.bookTitle?.trim() || note.entryId,
                ),
                h(
                  "span",
                  { class: "yuejian-feature__list-meta" },
                  [
                    note.bookTitle && note.bookTitle !== note.title ? note.bookTitle : "",
                    note.author ?? "",
                    `版本 ${note.revision}`,
                    // BL-04a / D2=A：更新时间按浏览器本地时区显示并标注时区（复用 shared/format，
                    // 不再直出后端 ISO 串；缺失/非法时间得到中性占位「—」）。
                    formatLocalDateTime(note.updatedAt),
                  ]
                    .filter(Boolean)
                    .join(" · "),
                ),
              ],
            ),
          );
          return h("div", { class: "yuejian-feature__list" }, [
            ...items,
            h("div", { class: "yuejian-feature__pager" }, [
              h("span", {}, pageSummary(data.page, data.size, data.total)),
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
          ]);
        },
      });

      return h("div", { class: "yuejian-feature" }, [
        h("div", { class: "yuejian-feature__toolbar" }, [
          h("label", { class: "yuejian-feature__field is-inline" }, [
            h("span", {}, "搜索"),
            h("input", {
              type: "search",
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
        ]),
        h("div", { class: "yuejian-feature__split" }, [
          h("div", { class: "yuejian-feature__split-main" }, [listNode]),
          h("div", { class: "yuejian-feature__split-side" }, [
            selected.value
              ? h(NoteEditor, {
                  // T5-F1 第一道防线：切换笔记时用 key 重建编辑器（第二道在 NoteEditor 的 watch）。
                  key: selected.value.entryId,
                  entryId: selected.value.entryId,
                  owner,
                  bookTitle: selected.value.bookTitle ?? "",
                  onSaved: () => void load(),
                })
              : h(StatePanel, {
                  variant: "info",
                  title: "选择左侧一条笔记查看",
                  description: "前台提供只读查看与导出；编辑已移至 Console（支持富文本排版）。",
                }),
          ]),
        ]),
      ]);
    };
  },
});
