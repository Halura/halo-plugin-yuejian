// 页面 1/6：书架（Branch B08 / T09 / F04）。
//
// 身份无关的外壳，数据源按身份分叉（这是「访客不调 O 组」的落点）：
// - 主人：`GET O/shelf`（docs/openapi.yaml:276-312）+ 同步作业入口（`POST O/sync-runs`）
// - 访客：**只**调 `GET P/books`（:1223-1258）
//
// F04 改动：移除侧边抽屉，点击卡片用新浏览器标签页打开详情（/reading?tab=shelf&entry=... 或 publication=...）。
// 列表页保持原状不卸载、不跳转。

import {
  defineComponent,
  getCurrentInstance,
  h,
  onMounted,
  onUnmounted,
  ref,
  shallowRef,
  watch,
  type PropType,
  type VNodeChild,
} from "vue";

import { BookCard } from "../components/book-card";
import { StatePanel } from "../components/state-panel";
import {
  listPublicBooks,
  listShelf,
  type OwnerContext,
} from "../../shared/api";
import type { PublicBook, ShelfItem } from "../../shared/contract";
import { displayBookTitle, entryTypeLabel, readingStateLabel } from "../../shared/format";
import { RequestSequencer } from "../../shared/http";
import { buildBookDetailUrl } from "./book-detail-page";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import { createSyncRunner, syncStateLabel } from "./sync-run";

export const SHELF_GRID_MIN_CARD_WIDTH = 160;
export const SHELF_GRID_GAP = 12;
export const DEFAULT_SHELF_COLUMNS = 2; // 默认三行两列
export const MAX_SHELF_PAGE_SIZE = 100;

export function computeGridColumns(
  containerWidth: number,
  minCardWidth = SHELF_GRID_MIN_CARD_WIDTH,
  gap = SHELF_GRID_GAP,
): number {
  if (containerWidth <= 0) {
    return DEFAULT_SHELF_COLUMNS;
  }
  if (containerWidth < minCardWidth) {
    return 1;
  }
  const cols = Math.floor((containerWidth + gap) / (minCardWidth + gap));
  return Math.max(1, cols);
}

export function computePageSize(columns: number, maxPageSize = MAX_SHELF_PAGE_SIZE): number {
  const safeCols = Math.max(1, columns);
  return Math.min(maxPageSize, safeCols * 3);
}

export function readGridMetricsFromElement(element: HTMLElement | null): {
  minCardWidth: number;
  gap: number;
} {
  if (!element || typeof window === "undefined" || !window.getComputedStyle) {
    return { minCardWidth: SHELF_GRID_MIN_CARD_WIDTH, gap: SHELF_GRID_GAP };
  }
  const style = window.getComputedStyle(element);
  const minCardStr = style.getPropertyValue("--yuejian-shelf-min-card-width");
  const gapStr =
    style.getPropertyValue("--yuejian-shelf-grid-gap") ||
    style.gap ||
    style.gridGap;
  const parsedMinCard = parseFloat(minCardStr);
  const parsedGap = parseFloat(gapStr);
  return {
    minCardWidth:
      Number.isFinite(parsedMinCard) && parsedMinCard > 0
        ? parsedMinCard
        : SHELF_GRID_MIN_CARD_WIDTH,
    gap: Number.isFinite(parsedGap) && parsedGap >= 0 ? parsedGap : SHELF_GRID_GAP,
  };
}

/** 卡片行的统一形状（两种契约来源归一到这里，只在展示层做映射，不发明字段语义）。 */
interface ShelfRow {
  key: string;
  title: string;
  author: string;
  coverUrl: string;
  /** `null` = 上游未提供（不伪造 0）；`undefined` = 该来源没有进度概念。 */
  progressPercent: number | null | undefined;
  stateLabel: string;
}

interface RowPage {
  items: ShelfRow[];
  page: number;
  size: number;
  total: number;
  footer: string;
}

function ownerRow(item: ShelfItem): ShelfRow {
  return {
    key: item.entryId,
    // BL-04：书名缺失给「书名暂缺」占位；不显示空白，也不回退到 entryId。
    title: displayBookTitle(item.title),
    author: item.author ?? "",
    coverUrl: item.coverUrl ?? "",
    progressPercent: item.progressPercent ?? null,
    // BL-04：类型与阅读状态都转中文；未知值不显示原始英文常量。
    stateLabel: [entryTypeLabel(item.type), readingStateLabel(item.readingState)]
      .filter(Boolean)
      .join(" · "),
  };
}

function publicRow(item: PublicBook): ShelfRow {
  return {
    key: item.publicationId,
    title: displayBookTitle(item.title),
    author: item.author ?? "",
    coverUrl: item.coverUrl ?? "",
    // 访客只在主人勾选 includeProgress 时才有进度；缺省为 undefined（不渲染进度条）。
    progressPercent:
      typeof item.progressPercent === "number" ? item.progressPercent : undefined,
    stateLabel: [item.category || "公开书目", readingStateLabel(item.readingState)]
      .filter(Boolean)
      .join(" · "),
  };
}

export const ShelfPage = defineComponent({
  name: "YuejianShelfPage",
  props: {
    owner: {
      type: Object as PropType<OwnerContext | null>,
      default: null,
    },
  },
  setup(props) {
    const sequencer = new RequestSequencer();
    const page = ref(1);
    const columns = ref(DEFAULT_SHELF_COLUMNS);
    const pageSize = ref(computePageSize(DEFAULT_SHELF_COLUMNS));
    const paginationNotice = ref<string>("");
    const rootRef = shallowRef<HTMLElement | null>(null);
    const gridRef = shallowRef<HTMLElement | null>(null);
    let hasMeasuredInitial = false;

    const rows = createLoader<RowPage>(sequencer, (data) => data.items.length === 0);
    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;

    const load = async () => {
      const owner = props.owner;
      const currentSize = pageSize.value;
      const currentPage = page.value;
      if (owner) {
        await rows.load("shelf", async (token) => {
          const { data } = await listShelf(
            { page: currentPage, size: currentSize, sort: "title" },
            owner,
            token,
          );
          return {
            items: data.items.map(ownerRow),
            page: data.page,
            size: data.size,
            total: data.total,
            footer: data.lastSuccessfulShelfAt
              ? `最近一次完整同步：${data.lastSuccessfulShelfAt}`
              : "尚未完成过完整书架同步",
          };
        });
        return;
      }
      await rows.load("public-books", async (token) => {
        const { data } = await listPublicBooks(
          { page: currentPage, size: currentSize },
          token,
        );
        return {
          items: data.items.map(publicRow),
          page: data.page,
          size: data.size,
          total: data.total,
          footer: "只显示主人已公开的书目",
        };
      });
    };

    let resizeObserver: ResizeObserver | null = null;
    let resizeTimer: ReturnType<typeof setTimeout> | null = null;

    const measureAndApply = () => {
      const el = gridRef.value ?? rootRef.value;
      if (!el) {
        return;
      }
      const width = el.clientWidth;
      if (width <= 0) {
        return;
      }

      const metrics = readGridMetricsFromElement(el);
      const newCols = computeGridColumns(width, metrics.minCardWidth, metrics.gap);
      const newPageSize = computePageSize(newCols);

      if (!hasMeasuredInitial) {
        hasMeasuredInitial = true;
        columns.value = newCols;
        pageSize.value = newPageSize;
        page.value = 1;
        paginationNotice.value =
          newCols !== DEFAULT_SHELF_COLUMNS
            ? `网格已自适应为 ${newCols} 列，每页显示 ${newPageSize} 本（3 行）。`
            : "";
        void load();
        return;
      }

      if (newCols !== columns.value || newPageSize !== pageSize.value) {
        const oldCols = columns.value;
        columns.value = newCols;
        pageSize.value = newPageSize;
        page.value = 1;
        paginationNotice.value = `网格宽度已变更（由 ${oldCols} 列调整为 ${newCols} 列），每页显示 ${newPageSize} 本，已返回第 1 页。`;
        void load();
      }
    };

    const refresh = () => {
      if (!hasMeasuredInitial) {
        measureAndApply();
        return;
      }
      void load();
    };

    if (getCurrentInstance()) {
      onMounted(() => {
        measureAndApply();
        if (typeof ResizeObserver !== "undefined") {
          resizeObserver = new ResizeObserver((entries) => {
            if (!entries.length) return;
            if (resizeTimer) clearTimeout(resizeTimer);
            resizeTimer = setTimeout(() => {
              measureAndApply();
            }, 150);
          });
          const target = rootRef.value;
          if (target) {
            resizeObserver.observe(target);
          }
        }
      });

      onUnmounted(() => {
        if (resizeTimer) clearTimeout(resizeTimer);
        resizeObserver?.disconnect();
        sync?.stop();
        sequencer.cancelAll();
      });
    }

    /**
     * 点击书卡打开详情：按 F04 要求使用新浏览器标签页打开（带 rel="noopener"），
     * 绝不通过 window.opener 暴露原页面；原书架列表页保持原状不卸载、不跳转。
     */
    const openBook = (row: ShelfRow) => {
      const target = props.owner ? { entry: row.key } : { publication: row.key };
      const url = buildBookDetailUrl(target);
      if (typeof window !== "undefined") {
        const opened = window.open(url, "_blank", "noopener,noreferrer");
        if (opened) {
          try {
            opened.opener = null;
          } catch {
            // 防御不同环境
          }
        }
      }
    };

    const runSync = async () => {
      if (!sync) {
        return;
      }
      const ok = await sync.start("LIBRARY");
      if (hasMeasuredInitial) {
        await load();
      } else {
        measureAndApply();
      }
      void ok;
    };

    watch(
      () => props.owner,
      () => {
        page.value = 1;
        paginationNotice.value = "";
        sequencer.cancel("shelf");
        sequencer.cancel("public-books");
        if (hasMeasuredInitial) {
          void load();
        }
      },
    );

    const renderToolbar = () => {
      const items: VNodeChild[] = [
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button",
            onClick: refresh,
          },
          "刷新",
        ),
      ];
      if (sync && props.owner) {
        items.push(
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button is-primary",
              disabled: sync.busy.value,
              onClick: () => void runSync(),
            },
            sync.busy.value ? "同步中…" : "同步书架",
          ),
        );
        const snapshot = sync.snapshot.value;
        if (snapshot) {
          items.push(
            h(
              "span",
              { class: "yuejian-feature__hint" },
              `作业 ${snapshot.runId.slice(0, 8)}… ${syncStateLabel(snapshot.state)}${
                snapshot.timedOut ? "（仍在运行，可稍后刷新）" : ""
              }`,
            ),
          );
        }
        if (sync.errorMessage.value) {
          items.push(
            h("span", { class: "yuejian-feature__hint is-error" }, sync.errorMessage.value),
          );
        }
      }
      if (paginationNotice.value) {
        items.push(
          h(
            "span",
            { class: "yuejian-feature__hint is-info" },
            paginationNotice.value,
          ),
        );
      }
      return h("div", { class: "yuejian-feature__toolbar" }, items);
    };

    return () =>
      h("div", { class: "yuejian-feature", ref: rootRef }, [
        renderToolbar(),
        renderLoadState(rows.state.value, {
          empty: props.owner ? "书架还没有书" : "还没有公开的书目",
          emptyDescription: props.owner
            ? "点击「同步书架」从微信读书拉取（需要已配置凭据）。"
            : "主人尚未公开任何书目。",
          rows: 4,
          onRetry: refresh,
          render: (data) =>
            h("div", {}, [
              h(
                "div",
                { class: "yuejian-feature__grid", ref: gridRef },
                data.items.map((row) =>
                  h(BookCard, {
                    key: row.key,
                    title: row.title,
                    author: row.author,
                    coverUrl: row.coverUrl,
                    progressPercent: row.progressPercent,
                    stateLabel: row.stateLabel,
                    active: false,
                    onOpen: () => openBook(row),
                  }),
                ),
              ),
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
                h("span", { class: "yuejian-feature__hint" }, data.footer),
              ]),
            ]),
        }),
        props.owner
          ? null
          : h(StatePanel, {
              variant: "info",
              title: "访客视图",
              description: "只读取公开接口（P 组）。",
            }),
      ]);
  },
});
