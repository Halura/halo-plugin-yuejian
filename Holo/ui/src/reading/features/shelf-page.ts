// 页面 1/6：书架（Branch B08 / T09 / F04 / UI-R2）。
//
// 身份无关的外壳，数据源按身份分叉（访客绝不调任何主人写/读接口）：
// - 主人：listShelf + 同步作业（submitSyncRun）+ 发布管理（publication.ts）+ 笔记本统计（listNotebooks）
// - 访客：只调 listPublicBooks（P 组公开只读）
//
// F04：点击卡片用新浏览器标签页打开详情（/reading?tab=shelf&entry=... 或 publication=...），
// 列表页保持原状不卸载、不跳转。

import {
  computed,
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

import "./shelf.css";

import { BookCard } from "../components/book-card";
import {
  listNotebooks,
  listPublicBooks,
  listShelf,
  type OwnerContext,
} from "../../shared/api";
import type {
  PublicBook,
  PublicationOwnerItem,
  PublicationPreview,
  ShelfItem,
} from "../../shared/contract";
import {
  displayBookTitle,
  entryTypeLabel,
  formatLocalDateTime,
  formatUserErrorMessage,
  readingStateLabel,
} from "../../shared/format";
import {
  RequestSequencer,
  isRequestAbortedError,
  isYuejianApiError,
} from "../../shared/http";
import { buildBookDetailUrl } from "./book-detail-page";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import {
  commitPublish,
  loadPublicationIndex,
  previewSource,
  publicationErrorHint,
  publicationKey,
  withdrawPublished,
} from "./publication";
import { renderPublishConfirmPanel } from "./publication-confirm-panel";
import { createSyncRunner, syncStateLabel } from "./sync-run";

export const SHELF_GRID_MIN_CARD_WIDTH = 160;
export const SHELF_GRID_GAP = 12;
export const DEFAULT_SHELF_COLUMNS = 2; // 默认三行两列
export const MAX_SHELF_PAGE_SIZE = 100;

const PUBLISHED_FILTER_BATCH_SIZE = 100;
const PUBLISHED_FILTER_MAX_PAGES = 20;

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

type ShelfFilter = "ALL" | "FINISHED" | "READING" | "PUBLISHED";

/** 卡片行的统一形状（两种契约来源归一到这里，只在展示层做映射，不发明字段语义）。 */
interface ShelfRow {
  key: string;
  sourceType: ShelfItem["type"] | "BOOK";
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

function formatSyncFooter(lastSuccessfulShelfAt: string | null | undefined): string {
  const formatted = formatLocalDateTime(lastSuccessfulShelfAt);
  return formatted !== "—"
    ? `最近一次完整同步：${formatted}`
    : "尚未完成过完整书架同步";
}

function ownerRow(item: ShelfItem): ShelfRow {
  return {
    key: item.entryId,
    sourceType: item.type,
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
    sourceType: "BOOK",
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
    /** 会话探测尚未落定（P2-6）：只测量容器宽度，暂缓发起首屏书架/公开书目请求。 */
    sessionPending: {
      type: Boolean,
      default: false,
    },
  },
  setup(props) {
    const sequencer = new RequestSequencer();
    const page = ref(1);
    const filter = ref<ShelfFilter>("ALL");
    const columns = ref(DEFAULT_SHELF_COLUMNS);
    const pageSize = ref(computePageSize(DEFAULT_SHELF_COLUMNS));
    const paginationNotice = ref<string>("");
    const rootRef = shallowRef<HTMLElement | null>(null);
    const gridRef = shallowRef<HTMLElement | null>(null);
    let hasMeasuredInitial = false;

    const ownerBooksTotal = ref<number | null>(null);
    const visitorBooksTotal = ref<number | null>(null);
    const highlightsTotal = ref<number | null>(null);
    const thoughtsTotal = ref<number | null>(null);
    const publications = shallowRef<Map<string, PublicationOwnerItem>>(new Map());
    const publicationsLoaded = ref(false);

    const previewBusy = ref(false);
    const actionBusy = ref(false);
    const actionMessage = ref("");
    const actionError = ref("");
    const pendingPublish = ref<{
      entryId: string;
      title: string;
      includeProgress: boolean;
      preview: PublicationPreview;
    } | null>(null);

    const rows = createLoader<RowPage>(sequencer, (data) => data.items.length === 0);
    const sync = shallowRef<ReturnType<typeof createSyncRunner> | null>(
      props.owner ? createSyncRunner(props.owner, sequencer) : null,
    );

    const publishedBooksCount = computed(() => {
      let count = 0;
      publications.value.forEach((item) => {
        if (item.kind === "BOOK" && item.status === "PUBLISHED") {
          count += 1;
        }
      });
      return count;
    });

    const refreshPublications = async (owner: OwnerContext): Promise<Map<string, PublicationOwnerItem>> => {
      const key = "shelf-publications";
      const token = sequencer.begin(key);
      try {
        const index = await loadPublicationIndex(owner, "BOOK", token);
        if (!sequencer.isCurrent(key, token)) {
          return publications.value;
        }
        sequencer.finish(key, token);
        publications.value = index;
        publicationsLoaded.value = true;
        return index;
      } catch {
        if (sequencer.isCurrent(key, token)) {
          sequencer.finish(key, token);
        }
        return publications.value;
      }
    };

    const refreshNotebookMetrics = async (owner: OwnerContext): Promise<void> => {
      const key = "shelf-notebooks";
      const token = sequencer.begin(key);
      try {
        let highlights = 0;
        let thoughts = 0;
        let fetchedItems = 0;
        let currentPage = 1;
        for (let guard = 0; guard < 10; guard += 1) {
          const { data } = await listNotebooks(
            { page: currentPage, size: 100 },
            owner,
            token,
          );
          if (!sequencer.isCurrent(key, token)) {
            return;
          }
          for (const item of data.items) {
            highlights += typeof item.highlightCount === "number" ? item.highlightCount : 0;
            thoughts += typeof item.thoughtCount === "number" ? item.thoughtCount : 0;
          }
          fetchedItems += data.items.length;
          if (data.items.length === 0 || fetchedItems >= data.total) {
            break;
          }
          currentPage += 1;
        }
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        highlightsTotal.value = highlights;
        thoughtsTotal.value = thoughts;
      } catch {
        if (sequencer.isCurrent(key, token)) {
          sequencer.finish(key, token);
        }
      }
    };

    const loadOwnerSideMetrics = (owner: OwnerContext) => {
      void refreshPublications(owner);
      void refreshNotebookMetrics(owner);
    };

    const load = async () => {
      if (props.sessionPending) {
        return;
      }
      const owner = props.owner;
      const currentSize = pageSize.value;
      const currentPage = page.value;
      const activeFilter = filter.value;

      if (owner) {
        await rows.load("shelf", async (token) => {
          if (activeFilter === "PUBLISHED") {
            let pubIndex = publications.value;
            if (!publicationsLoaded.value) {
              try {
                pubIndex = await loadPublicationIndex(owner, "BOOK", token);
                if (!token.signal.aborted && props.owner === owner) {
                  publications.value = pubIndex;
                  publicationsLoaded.value = true;
                }
              } catch {
                pubIndex = publications.value;
              }
            }
            const allPublished: ShelfItem[] = [];
            let batchPage = 1;
            let loadedCount = 0;
            let lastSuccessfulShelfAt: string | null | undefined = null;
            let completeCountsTotal: number | null = null;
            for (let guard = 0; guard < PUBLISHED_FILTER_MAX_PAGES; guard += 1) {
              const { data } = await listShelf(
                { page: batchPage, size: PUBLISHED_FILTER_BATCH_SIZE, sort: "title" },
                owner,
                token,
              );
              lastSuccessfulShelfAt = data.lastSuccessfulShelfAt;
              if (typeof data.lastCompleteShelfCounts?.total === "number") {
                completeCountsTotal = data.lastCompleteShelfCounts.total;
              } else if (completeCountsTotal === null) {
                completeCountsTotal = data.total;
              }
              for (const item of data.items) {
                const pub = pubIndex.get(publicationKey("BOOK", item.entryId));
                if (pub?.status === "PUBLISHED") {
                  allPublished.push(item);
                }
              }
              loadedCount += data.items.length;
              if (data.items.length === 0 || loadedCount >= data.total) {
                break;
              }
              batchPage += 1;
            }
            if (completeCountsTotal !== null) {
              ownerBooksTotal.value = completeCountsTotal;
            }
            const start = Math.max(0, (currentPage - 1) * currentSize);
            const slice = allPublished.slice(start, start + currentSize);
            return {
              items: slice.map(ownerRow),
              page: currentPage,
              size: currentSize,
              total: allPublished.length,
              footer: formatSyncFooter(lastSuccessfulShelfAt),
            };
          }

          const statusQuery =
            activeFilter === "FINISHED" || activeFilter === "READING"
              ? { status: activeFilter }
              : {};
          const { data } = await listShelf(
            { page: currentPage, size: currentSize, ...statusQuery, sort: "title" },
            owner,
            token,
          );
          if (typeof data.lastCompleteShelfCounts?.total === "number") {
            ownerBooksTotal.value = data.lastCompleteShelfCounts.total;
          } else if (activeFilter === "ALL") {
            ownerBooksTotal.value = data.total;
          }
          return {
            items: data.items.map(ownerRow),
            page: data.page,
            size: data.size,
            total: data.total,
            footer: formatSyncFooter(data.lastSuccessfulShelfAt),
          };
        });
        return;
      }

      await rows.load("public-books", async (token) => {
        const statusQuery =
          activeFilter === "FINISHED" || activeFilter === "READING"
            ? { status: activeFilter }
            : {};
        const { data } = await listPublicBooks(
          { page: currentPage, size: currentSize, ...statusQuery },
          token,
        );
        if (activeFilter === "ALL") {
          visitorBooksTotal.value = data.total;
        }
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
        paginationNotice.value = "";
        if (!props.sessionPending) {
          if (props.owner) {
            loadOwnerSideMetrics(props.owner);
          }
          void load();
        }
        return;
      }

      if (newCols !== columns.value || newPageSize !== pageSize.value) {
        const oldCols = columns.value;
        columns.value = newCols;
        pageSize.value = newPageSize;
        page.value = 1;
        paginationNotice.value = `网格宽度已变更（由 ${oldCols} 列调整为 ${newCols} 列），每页显示 ${newPageSize} 本，已返回第 1 页。`;
        if (!props.sessionPending) {
          void load();
        }
      }
    };

    const refresh = () => {
      if (!hasMeasuredInitial) {
        measureAndApply();
        return;
      }
      if (props.sessionPending) {
        return;
      }
      if (props.owner) {
        loadOwnerSideMetrics(props.owner);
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
        sync.value?.stop();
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
      const runner = sync.value;
      if (!runner || !props.owner || props.sessionPending) {
        return;
      }
      const ok = await runner.start("LIBRARY");
      if (hasMeasuredInitial) {
        loadOwnerSideMetrics(props.owner);
        await load();
      } else {
        measureAndApply();
      }
      void ok;
    };

    const selectFilter = (nextFilter: ShelfFilter) => {
      if (filter.value === nextFilter) {
        return;
      }
      filter.value = nextFilter;
      page.value = 1;
      paginationNotice.value = "";
      if (hasMeasuredInitial && !props.sessionPending) {
        void load();
      }
    };

    const beginPublish = async (row: ShelfRow) => {
      const owner = props.owner;
      if (!owner || previewBusy.value || actionBusy.value) {
        return;
      }
      previewBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      pendingPublish.value = null;
      const key = "shelf-preview-book";
      const token = sequencer.begin(key);
      const includeProgress = true;
      try {
        const preview = await previewSource(
          "BOOK",
          row.key,
          { includeProgress },
          owner,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        pendingPublish.value = {
          entryId: row.key,
          title: row.title,
          includeProgress,
          preview,
        };
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        actionError.value = isYuejianApiError(error)
          ? `预览失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
          : "发布预览失败，请稍后重试。";
      } finally {
        previewBusy.value = false;
      }
    };

    const toggleIncludeProgress = async (includeProgress: boolean) => {
      const owner = props.owner;
      const pending = pendingPublish.value;
      if (!owner || !pending || previewBusy.value || actionBusy.value) {
        return;
      }
      previewBusy.value = true;
      actionError.value = "";
      const key = "shelf-preview-book";
      const token = sequencer.begin(key);
      try {
        const preview = await previewSource(
          "BOOK",
          pending.entryId,
          { includeProgress },
          owner,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        pendingPublish.value = {
          ...pending,
          includeProgress,
          preview,
        };
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        actionError.value = isYuejianApiError(error)
          ? `更新预览失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
          : "更新预览失败，请稍后重试。";
      } finally {
        previewBusy.value = false;
      }
    };

    const confirmPublish = async () => {
      const owner = props.owner;
      const pending = pendingPublish.value;
      if (!owner || !pending || actionBusy.value || previewBusy.value) {
        return;
      }
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = "shelf-publish-book";
      const token = sequencer.begin(key);
      try {
        const existing = publications.value.get(publicationKey("BOOK", pending.entryId));
        const outcome = await commitPublish(
          "BOOK",
          pending.entryId,
          { includeProgress: pending.includeProgress },
          pending.preview,
          owner,
          existing,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        pendingPublish.value = null;
        actionMessage.value = `已公开《${pending.title}》（第 ${outcome.receipt.revision} 版）。${outcome.warning}`;
        await refreshPublications(owner);
        if (filter.value === "PUBLISHED" && hasMeasuredInitial && !props.sessionPending) {
          await load();
        }
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        const code = isYuejianApiError(error) ? error.code : null;
        if (code === "SOURCE_CHANGED" || code === "VERSION_CONFLICT") {
          pendingPublish.value = null;
          const detail = isYuejianApiError(error)
            ? formatUserErrorMessage(error.message, error.code, "").replace(/[，。]+$/, "")
            : "";
          actionError.value = detail
            ? `发布未完成：${detail}，请重新预览后再确认。`
            : "发布未完成，请重新预览后再确认。";
        } else {
          actionError.value = isYuejianApiError(error)
            ? `发布失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
            : "发布失败，请稍后重试。";
        }
        await refreshPublications(owner);
      } finally {
        actionBusy.value = false;
      }
    };

    const cancelPublish = () => {
      sequencer.cancel("shelf-preview-book");
      pendingPublish.value = null;
    };

    const withdrawBook = async (row: ShelfRow, pubItem: PublicationOwnerItem) => {
      const owner = props.owner;
      if (!owner || actionBusy.value || previewBusy.value) {
        return;
      }
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = "shelf-withdraw-book";
      const token = sequencer.begin(key);
      try {
        await withdrawPublished(pubItem.publicationId, pubItem.revision, owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        actionMessage.value = `已撤回《${row.title}》的公开内容，访客端将不再展示。`;
        await refreshPublications(owner);
        if (filter.value === "PUBLISHED" && hasMeasuredInitial && !props.sessionPending) {
          await load();
        }
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        actionError.value = isYuejianApiError(error)
          ? `撤回失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
          : "撤回失败，请稍后重试。";
        await refreshPublications(owner);
      } finally {
        actionBusy.value = false;
      }
    };

    watch(
      [() => props.owner, () => props.sessionPending],
      ([nextOwner, nextPending], [prevOwner, prevPending]) => {
        if (nextOwner !== prevOwner) {
          sync.value?.stop();
          sync.value = nextOwner ? createSyncRunner(nextOwner, sequencer) : null;
          page.value = 1;
          paginationNotice.value = "";
          pendingPublish.value = null;
          actionMessage.value = "";
          actionError.value = "";
          publications.value = new Map();
          publicationsLoaded.value = false;
          ownerBooksTotal.value = null;
          visitorBooksTotal.value = null;
          highlightsTotal.value = null;
          thoughtsTotal.value = null;
          if (!nextOwner && filter.value === "PUBLISHED") {
            filter.value = "ALL";
          }
          sequencer.cancel("shelf");
          sequencer.cancel("public-books");
          sequencer.cancel("shelf-publications");
          sequencer.cancel("shelf-notebooks");
          sequencer.cancel("shelf-preview-book");
          sequencer.cancel("shelf-publish-book");
          sequencer.cancel("shelf-withdraw-book");
        } else if (nextPending && !prevPending) {
          sequencer.cancel("shelf");
          sequencer.cancel("public-books");
          sequencer.cancel("shelf-publications");
          sequencer.cancel("shelf-notebooks");
        }

        if (nextPending) {
          return;
        }
        if (!hasMeasuredInitial) {
          measureAndApply();
          return;
        }
        if (nextOwner) {
          loadOwnerSideMetrics(nextOwner);
        }
        void load();
      },
    );

    const renderMetricStrip = () => {
      const isOwner = Boolean(props.owner);
      const cards: Array<{
        key: string;
        badge: string;
        tone: string;
        value: string;
        label: string;
      }> = isOwner
        ? [
            {
              key: "books",
              badge: "书籍",
              tone: "is-books",
              value: ownerBooksTotal.value !== null ? String(ownerBooksTotal.value) : "—",
              label: "已同步书目",
            },
            {
              key: "highlights",
              badge: "划线",
              tone: "is-highlights",
              value: highlightsTotal.value !== null ? String(highlightsTotal.value) : "—",
              label: "书架划线记录",
            },
            {
              key: "thoughts",
              badge: "想法",
              tone: "is-thoughts",
              value: thoughtsTotal.value !== null ? String(thoughtsTotal.value) : "—",
              label: "阅读想法记录",
            },
            {
              key: "public",
              badge: "公开",
              tone: "is-public",
              value: publicationsLoaded.value ? String(publishedBooksCount.value) : "—",
              label: "已公开书目",
            },
          ]
        : [
            {
              key: "books",
              badge: "书籍",
              tone: "is-books",
              value: visitorBooksTotal.value !== null ? String(visitorBooksTotal.value) : "—",
              label: "公开书架藏书",
            },
            {
              key: "highlights",
              badge: "划线",
              tone: "is-highlights",
              value: "—",
              label: "划线按书目浏览",
            },
            {
              key: "thoughts",
              badge: "想法",
              tone: "is-thoughts",
              value: "—",
              label: "想法按书目浏览",
            },
            {
              key: "public",
              badge: "公开",
              tone: "is-public",
              value: visitorBooksTotal.value !== null ? String(visitorBooksTotal.value) : "—",
              label: "已公开书目",
            },
          ];

      return h(
        "section",
        { class: "yuejian-shelf__metrics", "aria-label": "书架统计概览" },
        cards.map((card) =>
          h("div", { key: card.key, class: "yuejian-shelf__metric-card" }, [
            h("div", { class: `yuejian-shelf__metric-icon ${card.tone}` }, card.badge),
            h("div", { class: "yuejian-shelf__metric-body" }, [
              h("span", { class: "yuejian-shelf__metric-value" }, card.value),
              h("span", { class: "yuejian-shelf__metric-label" }, card.label),
            ]),
          ]),
        ),
      );
    };

    const renderToolbar = () => {
      const filterOptions: Array<{ key: ShelfFilter; label: string }> = props.owner
        ? [
            { key: "ALL", label: "全部" },
            { key: "FINISHED", label: "已读完" },
            { key: "READING", label: "阅读中" },
            { key: "PUBLISHED", label: "已公开" },
          ]
        : [
            { key: "ALL", label: "全部" },
            { key: "FINISHED", label: "已读完" },
            { key: "READING", label: "阅读中" },
          ];

      const actionItems: VNodeChild[] = [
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

      const runner = sync.value;
      if (runner && props.owner) {
        actionItems.push(
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button is-primary",
              disabled: runner.busy.value,
              onClick: () => void runSync(),
            },
            runner.busy.value ? "同步中…" : "同步书架",
          ),
        );
        const snapshot = runner.snapshot.value;
        if (snapshot) {
          actionItems.push(
            h(
              "span",
              { class: "yuejian-feature__hint" },
              `书架同步：${syncStateLabel(snapshot.state)}${
                snapshot.timedOut ? "（仍在运行，可稍后刷新）" : ""
              }`,
            ),
          );
        }
        if (runner.errorMessage.value) {
          actionItems.push(
            h(
              "span",
              { class: "yuejian-feature__hint is-error" },
              formatUserErrorMessage(
                runner.errorMessage.value,
                undefined,
                "同步提交失败，请稍后重试。",
              ),
            ),
          );
        }
      }

      if (paginationNotice.value) {
        actionItems.push(
          h(
            "span",
            { class: "yuejian-feature__hint is-info" },
            paginationNotice.value,
          ),
        );
      }

      return h("div", { class: "yuejian-shelf__toolbar" }, [
        h("div", { class: "yuejian-shelf__toolbar-group" }, [
          h(
            "div",
            {
              class: "yuejian-shelf__filter-pills",
              role: "group",
              "aria-label": "阅读状态筛选",
            },
            filterOptions.map((opt) =>
              h(
                "button",
                {
                  key: opt.key,
                  type: "button",
                  class: [
                    "yuejian-shelf__filter-pill",
                    { "is-active": filter.value === opt.key },
                  ],
                  "aria-pressed": filter.value === opt.key ? "true" : "false",
                  onClick: () => selectFilter(opt.key),
                },
                opt.label,
              ),
            ),
          ),
        ]),
        h("div", { class: "yuejian-shelf__toolbar-group" }, actionItems),
      ]);
    };

    const renderSectionBar = () => {
      const currentState = rows.state.value;
      const hintText =
        currentState.status === "ready"
          ? currentState.data.footer
          : props.owner
            ? "正在更新书架状态"
            : "只显示主人已公开的书目";

      return h("div", { class: "yuejian-shelf__section-bar" }, [
        h(
          "h2",
          { class: "yuejian-shelf__section-heading" },
          props.owner ? "书架全览" : "公开书架",
        ),
        h("span", { class: "yuejian-feature__hint" }, hintText),
      ]);
    };

    const renderBookCardItem = (row: ShelfRow, index: number) => {
      const isOwner = Boolean(props.owner);
      const pubItem = isOwner
        ? publications.value.get(publicationKey("BOOK", row.key))
        : undefined;
      const isPublished = pubItem?.status === "PUBLISHED";

      return h(
        "div",
        {
          key: row.key,
          class: "yuejian-shelf__card",
          style: { "--card-index": String(index) },
        },
        [
          isOwner
            ? h(
                "span",
                {
                  class: [
                    "yuejian-shelf__privacy-badge",
                    isPublished ? "is-published" : "is-private",
                  ],
                },
                isPublished ? "已公开" : "私密",
              )
            : null,
          h(BookCard, {
            title: row.title,
            author: row.author,
            coverUrl: row.coverUrl,
            progressPercent: row.progressPercent,
            stateLabel: row.stateLabel,
            active: false,
            onOpen: () => openBook(row),
          }),
          isOwner
            ? h("div", { class: "yuejian-shelf__owner-bar" }, [
                h(
                  "span",
                  { class: "yuejian-shelf__owner-status" },
                  isPublished ? "访客可见" : "仅自己可见",
                ),
                isPublished && pubItem
                  ? h(
                      "button",
                      {
                        type: "button",
                        class: "yuejian-shelf__owner-link is-withdraw",
                        disabled: actionBusy.value || previewBusy.value,
                        onClick: () => void withdrawBook(row, pubItem),
                      },
                      "撤回公开",
                    )
                  : row.sourceType === "BOOK"
                    ? h(
                        "button",
                        {
                          type: "button",
                          class: "yuejian-shelf__owner-link",
                          disabled: actionBusy.value || previewBusy.value,
                          onClick: () => void beginPublish(row),
                        },
                        "发布公开…",
                      )
                    : null,
              ])
            : null,
        ],
      );
    };

    return () => {
      const pending = pendingPublish.value;

      return h("div", { class: "yuejian-feature", ref: rootRef }, [
        renderMetricStrip(),
        renderToolbar(),
        actionMessage.value
          ? h("div", { class: "yuejian-notice is-ok", role: "status" }, actionMessage.value)
          : null,
        actionError.value
          ? h("div", { class: "yuejian-notice is-error", role: "alert" }, actionError.value)
          : null,
        renderSectionBar(),
        renderLoadState(rows.state.value, {
          empty: props.owner ? "书架还没有书" : "还没有公开的书目",
          emptyDescription: props.owner
            ? "点击「同步书架」从微信读书拉取最新书目。"
            : "主人尚未公开任何书目。",
          rows: 4,
          onRetry: refresh,
          render: (data) =>
            h("div", {}, [
              h(
                "div",
                {
                  class: "yuejian-shelf__grid",
                  ref: gridRef,
                  style: { "--yuejian-active-cols": String(columns.value) },
                },
                data.items.map((row, idx) => renderBookCardItem(row, idx)),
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
        props.owner && pending
          ? h("div", { class: "yuejian-shelf__modal-backdrop" }, [
              renderPublishConfirmPanel({
                label: `发布《${pending.title}》`,
                preview: pending.preview,
                busy: actionBusy.value || previewBusy.value,
                extra: h("label", { class: "yuejian-shelf__checkbox" }, [
                  h("input", {
                    type: "checkbox",
                    checked: pending.includeProgress,
                    disabled: actionBusy.value || previewBusy.value,
                    onChange: (event: Event) => {
                      const checked = Boolean((event.target as HTMLInputElement).checked);
                      void toggleIncludeProgress(checked);
                    },
                  }),
                  h("span", {}, "同时向访客公开本书的阅读进度与阅读状态"),
                ]),
                onConfirm: () => void confirmPublish(),
                onCancel: cancelPublish,
              }),
            ])
          : null,
      ]);
    };
  },
});
