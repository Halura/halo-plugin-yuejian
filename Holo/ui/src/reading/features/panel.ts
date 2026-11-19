// 页面路由（Branch B08 / T09 / F04）：把「当前身份 + 当前标签 / 独立详情」映射到对应视图。
//
// 职责边界：
// - 只**接收** t2 探测出的会话结论（`ReadingSession`），**不**自己发起身份探测；
// - 访客集合只有 `shelf`/`excerpts`/`stats`，主人集合多出 `notes`/`annotations`/`discover`；
//   任何「身份不该有的标签」都回落到 `shelf`（与 `tabs.ts` 的白名单一致，这里是二次防御）；
// - F04 独立详情路由：当 tab=shelf 且包含 entry / publication / error 参数时，渲染 BookDetailPage 独立全页视图；
// - 会话探测未完成（session=null）且处于独立详情路由时，展示中性加载态，绝不提前以访客身份发起私密探测；
// - 主人退出后（session 变为 visitor 或 null）立即卸载私密视图和内存草稿；
// - `key` 带上身份：探测结果落定时强制重建页面，避免沿用访客期的数据。

import {
  computed,
  defineComponent,
  h,
  type Component,
  type PropType,
  type VNodeChild,
} from "vue";

import "./features.css";

import type { OwnerContext } from "../../shared/api";
import type { ReadingSession } from "../../shared/session";
import { AnnotationsPage } from "./annotations-page";
import {
  BookDetailPage,
  parseReadingRoute,
  type ReadingRoute,
} from "./book-detail-page";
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
    /** t2 的探测结果；`null` 表示尚未探测完成（等同未确认身份）。 */
    session: {
      type: Object as PropType<ReadingSession | null>,
      default: null,
    },
    route: {
      type: Object as PropType<ReadingRoute | null>,
      default: null,
    },
  },
  emits: {
    navigate: (route: ReadingRoute) => typeof route === "object",
  },
  setup(props, { emit }) {
    const owner = computed<OwnerContext | null>(() => {
      const session = props.session;
      if (!session || session.identity !== "owner" || !session.session) {
        return null;
      }
      return { csrfToken: session.session.csrfToken };
    });

    const currentRoute = computed<ReadingRoute>(() => {
      if (props.route) {
        return props.route;
      }
      return parseReadingRoute(typeof window !== "undefined" ? window.location.search : "");
    });

    const isDetail = computed(() => {
      const r = currentRoute.value;
      return (
        r.tab === "shelf" &&
        (r.entry !== null || r.publication !== null || r.error !== null)
      );
    });

    const handleBackToShelf = () => {
      if (typeof window !== "undefined") {
        const url = new URL(window.location.href);
        url.searchParams.set("tab", "shelf");
        url.searchParams.delete("entry");
        url.searchParams.delete("publication");
        window.history.pushState(null, "", url.pathname + url.search);
      }
      const nextRoute = parseReadingRoute(
        typeof window !== "undefined" ? window.location.search : "tab=shelf",
      );
      emit("navigate", nextRoute);
    };

    return () => {
      // 1. 独立详情路由分支（F04）
      if (isDetail.value) {
        // 会话探测未完成前展示中性加载态（F04 验收 7 & §6.1）
        if (props.session === null) {
          return h("div", { class: "yuejian-feature__panel" }, [
            h("div", { class: "yuejian-feature" }, [
              h(
                "div",
                { class: "yuejian-feature__notice is-info", role: "status" },
                "正在验证身份与载入页面…",
              ),
            ]),
          ]);
        }

        const isOwner = owner.value !== null;
        return h("div", { class: "yuejian-feature__panel" }, [
          h(BookDetailPage, {
            key: `detail:${isOwner ? "owner" : "visitor"}:${
              currentRoute.value.entry ?? currentRoute.value.publication ?? "error"
            }`,
            route: currentRoute.value,
            owner: owner.value,
            onBackToShelf: handleBackToShelf,
          }),
        ]);
      }

      // 2. 普通标签列表分支
      const isSessionPending = props.session === null;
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
          // P2-6：会话探测尚未落定时先让书架只测量容器尺寸、暂不发公开 books 请求；
          // 落定为访客时原地按测量值请求 P/books，落定为主人时随 key 切换加载 O/shelf。
          ...(page === ShelfPage ? { sessionPending: isSessionPending } : {}),
        }),
      );

      return h("div", { class: "yuejian-feature__panel" }, nodes);
    };
  },
});
