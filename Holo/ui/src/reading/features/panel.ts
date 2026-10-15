// 页面路由（Branch B08 / T09）：把「当前身份 + 当前标签」映射到六个页面里的一个。
//
// 职责边界：
// - 只**接收** t2 探测出的会话结论（`ReadingSession`），**不**自己发起身份探测；
// - 访客集合只有 `shelf`/`excerpts`/`stats`，主人集合多出 `notes`/`annotations`/`discover`；
//   任何「身份不该有的标签」都回落到 `shelf`（与 `tabs.ts` 的白名单一致，这里是二次防御）；
// - `key` 带上身份：探测结果落定时强制重建页面，避免沿用访客期的数据。
//
// 访客会话下 `owner` 为 `null`，而所有 O 组调用都要求 `OwnerContext` —— 因此
// 「访客不调用主人接口」在本层是**类型约束**，不是约定。

import { computed, defineComponent, h, type Component, type PropType, type VNodeChild } from "vue";

import "./features.css";

import type { OwnerContext } from "../../shared/api";
import type { ReadingSession } from "../../shared/session";
import { AnnotationsPage } from "./annotations-page";
import { DiscoverPage } from "./discover-page";
import { ExcerptsPage } from "./excerpts-page";
import { NotesPage } from "./notes-page";
import { ShelfPage } from "./shelf-page";
import { StatsPage } from "./stats-page";

const OWNER_PAGES: Record<string, Component> = {
  shelf: ShelfPage,
  notes: NotesPage,
  annotations: AnnotationsPage,
  stats: StatsPage,
  discover: DiscoverPage,
};

const VISITOR_PAGES: Record<string, Component> = {
  shelf: ShelfPage,
  excerpts: ExcerptsPage,
  stats: StatsPage,
};

export const ReadingPanel = defineComponent({
  name: "YuejianReadingPanel",
  props: {
    active: { type: String, required: true },
    /** t2 的探测结果；`null` 表示尚未探测完成（等同访客）。 */
    session: {
      type: Object as PropType<ReadingSession | null>,
      default: null,
    },
  },
  setup(props) {
    const owner = computed<OwnerContext | null>(() => {
      const session = props.session;
      if (!session || session.identity !== "owner" || !session.session) {
        return null;
      }
      return { csrfToken: session.session.csrfToken };
    });

    return () => {
      const isOwner = owner.value !== null;
      const pages = isOwner ? OWNER_PAGES : VISITOR_PAGES;
      const page = pages[props.active] ?? pages.shelf;
      const nodes: VNodeChild[] = [];

      if (props.session?.reason === "unavailable") {
        nodes.push(
          h(
            "div",
            { class: "yuejian-feature__notice", role: "status" },
            "暂时无法确认身份，已按访客视图展示公开内容（会话探测失败不会提升权限）。",
          ),
        );
      }

      nodes.push(
        h(page, {
          key: `${isOwner ? "owner" : "visitor"}:${props.active}`,
          owner: owner.value,
        }),
      );

      return h("div", { class: "yuejian-feature__panel" }, nodes);
    };
  },
});
