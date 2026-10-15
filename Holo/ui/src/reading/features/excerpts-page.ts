// 页面 4/6：摘录与想法（访客，Branch B08 / T09）。
//
// 访客页红线：本页**只**调用公开接口（P 组），不调用任何 O/C 组数据接口。
// 调用点：`GET P/annotations`（docs/openapi.yaml:1324-1351；B03 切片 C2 明确
// 「kind 省略即不过滤」，因此「全部」选项就是不传 kind）。
//
// `kind` 契约事实：主干写 `default: HIGHLIGHT`，实现是「省略即不过滤」——本页按实现语义
// 使用（不传即全部），并在 handoff 记录该分歧（B03 的 C2 待 B10 裁决）。

import { defineComponent, h, ref, shallowRef, type VNodeChild } from "vue";

import { listPublicAnnotations } from "../../shared/api";
import type { PublicAnnotation } from "../../shared/contract";
import { RequestSequencer } from "../../shared/http";
import { createLoader, pageSummary, renderLoadState } from "./loadable";

const PAGE_SIZE = 20;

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

    const renderItem = (item: PublicAnnotation) =>
      h("li", { key: item.publicationId, class: "yuejian-feature__annotation" }, [
        h("p", { class: "yuejian-feature__annotation-text" }, item.text),
        item.abstract
          ? h("p", { class: "yuejian-feature__annotation-abstract" }, item.abstract)
          : null,
        h(
          "p",
          { class: "yuejian-feature__list-meta" },
          [
            item.kind === "HIGHLIGHT" ? "划线" : "想法",
            item.bookTitle ?? "",
            item.chapterTitle ?? "",
            item.publishedAt,
          ]
            .filter(Boolean)
            .join(" · "),
        ),
      ]);

    return () => {
      const selector: VNodeChild = h("div", { class: "yuejian-feature__toolbar" }, [
        h("label", { class: "yuejian-feature__field is-inline" }, [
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
              h("option", { value: "ALL" }, "全部（不按类型过滤）"),
              h("option", { value: "HIGHLIGHT" }, "划线"),
              h("option", { value: "THOUGHT" }, "想法"),
            ],
          ),
        ]),
        h(
          "button",
          { type: "button", class: "yuejian-feature__button", onClick: () => void load() },
          "刷新",
        ),
      ]);

      return h("div", { class: "yuejian-feature" }, [
        selector,
        renderLoadState(listing.state.value, {
          empty: "还没有公开的摘录与想法",
          emptyDescription: "主人尚未公开任何摘录，或全部已撤回。",
          rows: 4,
          onRetry: () => void load(),
          render: (data) =>
            h("div", {}, [
              h("ul", { class: "yuejian-feature__annotations" }, data.items.map(renderItem)),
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
      ]);
    };
  },
});
