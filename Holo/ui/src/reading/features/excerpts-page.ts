// 页面 4/6：摘录与想法（访客，Branch B08 / T09；UI-R2 / t6 重做视觉）。
//
// 访客页红线：本页**只**调用公开接口（P 组），不调用任何 O/C 组数据接口。
// 调用点：`GET P/annotations`（docs/openapi.yaml:1324-1351；B03 切片 C2 明确
// 「kind 省略即不过滤」，因此「全部」选项就是不传 kind）。
//
// `kind` 契约事实：主干写 `default: HIGHLIGHT`，实现是「省略即不过滤」——本页按实现语义
// 使用（不传即全部），并在 handoff 记录该分歧（B03 的 C2 待 B10 裁决）。
//
// UI-R2（t6）：与主人页共用 features/annotations.css 的 .yuejian-annotations__* 视觉，
// 「划线 / 想法」保持标签 + 外框 + 底色三重区分；纯查看，没有任何编辑/发布入口。

import { defineComponent, h, ref, shallowRef, type VNodeChild } from "vue";

import { listPublicAnnotations } from "../../shared/api";
import type { PublicAnnotation } from "../../shared/contract";
import { RequestSequencer } from "../../shared/http";
import { formatChineseDateTime } from "../../shared/format";
import { createLoader, pageSummary, renderLoadState } from "./loadable";

import "./annotations.css";

const PAGE_SIZE = 20;

const KIND_LABELS: Record<"HIGHLIGHT" | "THOUGHT", string> = {
  HIGHLIGHT: "划线",
  THOUGHT: "想法",
};

export const ExcerptsPage = defineComponent({
  name: "YuejianExcerptsPage",
  setup() {
    const sequencer = new RequestSequencer();
    const page = ref(1);
    const kind = shallowRef<"ALL" | "HIGHLIGHT" | "THOUGHT">("ALL");
    const listing = createLoader<{
      items: PublicAnnotation[];
      page: number;
      size: number;
      total: number;
    }>(sequencer, (data) => data.items.length === 0);

    const load = async () => {
      // 只使用 P 组：访客拿不到 OwnerContext，因此这里在类型上就不可能有 O 组调用。
      await listing.load(`public-annotations:${kind.value}:${page.value}`, async (token) => {
        const { data } = await listPublicAnnotations(
          {
            page: page.value,
            size: PAGE_SIZE,
            kind: kind.value === "ALL" ? undefined : kind.value,
          },
          token,
        );
        return { items: data.items, page: data.page, size: data.size, total: data.total };
      });
    };

    void load();

    const renderItem = (item: PublicAnnotation, index: number): VNodeChild => {
      const isThought = item.kind === "THOUGHT";
      const kindClass = isThought ? "is-thought" : "is-highlight";
      return h(
        "li",
        {
          key: item.publicationId,
          class: `yuejian-annotations__card yuejian-feature__annotation ${kindClass}`,
          style: `--item-idx:${index}`,
        },
        [
          h("div", { class: "yuejian-annotations__head" }, [
            h("span", { class: `yuejian-annotations__kind ${kindClass}` }, KIND_LABELS[item.kind]),
            h(
              "span",
              { class: "yuejian-annotations__meta" },
              [
                item.bookTitle ? `《${item.bookTitle}》` : "",
                item.chapterTitle ?? "",
                formatChineseDateTime(item.publishedAt),
              ]
                .filter(Boolean)
                .join(" · "),
            ),
          ]),
          h("p", { class: "yuejian-annotations__text" }, item.text),
          item.abstract ? h("p", { class: "yuejian-annotations__abstract" }, item.abstract) : null,
        ],
      );
    };

    return () => {
      const selector = h("label", { class: "yuejian-feature__field is-inline" }, [
        h("span", {}, "类型"),
        h(
          "select",
          {
            value: kind.value,
            onChange: (event: Event) => {
              kind.value = (event.target as HTMLSelectElement).value as
                | "ALL"
                | "HIGHLIGHT"
                | "THOUGHT";
              page.value = 1;
              void load();
            },
          },
          [
            h("option", { value: "ALL" }, "全部"),
            h("option", { value: "HIGHLIGHT" }, KIND_LABELS.HIGHLIGHT),
            h("option", { value: "THOUGHT" }, KIND_LABELS.THOUGHT),
          ],
        ),
      ]);

      return h("div", { class: "yuejian-annotations" }, [
        h(
          "section",
          { class: "yuejian-annotations__panel", "aria-label": "摘录与想法" },
          [
            h("div", { class: "yuejian-annotations__panel-head" }, [
              h("h2", { class: "yuejian-annotations__panel-title" }, "主人公开的摘录与想法"),
              h("div", { class: "yuejian-annotations__panel-actions" }, [
                selector,
                h(
                  "button",
                  {
                    type: "button",
                    class: "yuejian-feature__button",
                    onClick: () => void load(),
                  },
                  "刷新",
                ),
              ]),
            ]),
            renderLoadState(listing.state.value, {
              empty: "还没有公开的摘录与想法",
              emptyDescription: "主人尚未公开任何摘录，或全部已撤回。",
              rows: 4,
              onRetry: () => void load(),
              render: (data) =>
                h("div", { class: "yuejian-annotations__books" }, [
                  h("ul", { class: "yuejian-annotations__items" }, data.items.map(renderItem)),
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
                ]),
            }),
          ],
        ),
      ]);
    };
  },
});
