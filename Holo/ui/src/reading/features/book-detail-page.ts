// 书籍独立详情页（F04，替代原有侧边抽屉）。
//
// 契约（FUNCTIONAL_REPAIR_PLAN.md §6）：
// - 主人详情：/reading?tab=shelf&entry=<entryId>
// - 访客详情：/reading?tab=shelf&publication=<publicationId>
// - 两者同时存在或格式非法 → 明确错误 + 提供返回书架，不任选其一、不发业务请求
// - 主人详情显示封面、书名、作者、出版社、简介、进度与同步状态 + 章节目录 + 复用 NoteEditor；
//   EntryDetailData.entry 采用局部解码（取 entry.spec），不把整份对象输出为 HTML
// - 访客详情只走 P 组，绝不挂载 NoteEditor、不发起 O/C 组请求；撤回或不存在时不可读
// - dirty 守卫覆盖离开详情（关闭标签/刷新/点击返回书架），取消后内容保持
// - 身份探测完成前展示中性加载态；主人退出后立即卸载私密视图与内存草稿

import {
  defineComponent,
  getCurrentInstance,
  h,
  onUnmounted,
  ref,
  shallowRef,
  watch,
  type PropType,
  type VNodeChild,
} from "vue";

import {
  getEntry,
  getPublicBook,
  listChapters,
  listPublicBookAnnotations,
  type OwnerContext,
} from "../../shared/api";
import type {
  Chapter,
  EntryDetailData,
  PublicAnnotation,
  PublicBook,
} from "../../shared/contract";
import {
  RequestSequencer,
  isRequestAbortedError,
  isYuejianApiError,
} from "../../shared/http";
import { createLoader, renderLoadState } from "./loadable";
import {
  displayBookTitle,
  entryTypeLabel,
  formatLocalDateTime,
  formatUserErrorMessage,
  readingStateLabel,
} from "../../shared/format";
import { NoteEditor } from "./note-editor";

import "./book-detail.css";

export interface ReadingRoute {
  tab: string;
  entry: string | null;
  publication: string | null;
  /** 是否存在参数冲突或格式非法错误 */
  error: string | null;
}

type ChaptersState =
  | { status: "idle" }
  | { status: "loading" }
  | { status: "empty" }
  | { status: "error"; message: string }
  | { status: "ready"; chapters: Chapter[] };

/**
 * 校验标识符格式（纯函数）：
 * - 非空，长度 1..128；
 * - 仅允许英文字母、数字、下划线、短横线、冒号和点号，杜绝空格、控制字符或 HTML 注入。
 */
export function isValidIdentifier(id: string | null | undefined): boolean {
  if (!id || typeof id !== "string") {
    return false;
  }
  const trimmed = id.trim();
  if (trimmed.length === 0 || trimmed.length > 128) {
    return false;
  }
  return /^[a-zA-Z0-9_\-.:]+$/.test(trimmed);
}

/**
 * 纯解析函数：从查询参数字符串或 URLSearchParams 提取路由契约对象。
 */
export function parseReadingRoute(search: string | URLSearchParams): ReadingRoute {
  const params =
    typeof search === "string"
      ? new URLSearchParams(search.startsWith("?") ? search.slice(1) : search)
      : search;
  const tab = params.get("tab") || "shelf";
  const hasEntry = params.has("entry");
  const hasPublication = params.has("publication");
  const rawEntry = params.get("entry");
  const rawPublication = params.get("publication");

  // 1. 两者同时存在：明确错误，不任选其一
  if (hasEntry && hasPublication) {
    return {
      tab,
      entry: rawEntry,
      publication: rawPublication,
      error: "参数冲突：不能同时指定 entry 与 publication 参数。",
    };
  }

  // 2. entry 参数校验
  if (hasEntry) {
    if (!isValidIdentifier(rawEntry)) {
      return {
        tab,
        entry: rawEntry,
        publication: null,
        error: "参数格式非法：entry 标识格式不正确。",
      };
    }
    return {
      tab,
      entry: rawEntry!.trim(),
      publication: null,
      error: null,
    };
  }

  // 3. publication 参数校验
  if (hasPublication) {
    if (!isValidIdentifier(rawPublication)) {
      return {
        tab,
        entry: null,
        publication: rawPublication,
        error: "参数格式非法：publication 标识格式不正确。",
      };
    }
    return {
      tab,
      entry: null,
      publication: rawPublication!.trim(),
      error: null,
    };
  }

  // 普通标签页
  return {
    tab,
    entry: null,
    publication: null,
    error: null,
  };
}

/**
 * 构建详情页 URL（供 ShelfPage 新标签打开使用）。
 */
export function buildBookDetailUrl(target: { entry?: string; publication?: string }): string {
  const params = new URLSearchParams();
  params.set("tab", "shelf");
  if (target.entry) {
    params.set("entry", target.entry);
  } else if (target.publication) {
    params.set("publication", target.publication);
  }
  return `/reading?${params.toString()}`;
}

/**
 * 对 EntryDetailData.entry 进行局部解码（取 entry.spec 或平铺属性），抽取必要展示字段，
 * 不把整份内部资源对象输出为 HTML（F04 §6.2.4）。
 */
export function extractEntryFields(entry: Record<string, unknown> | null | undefined): {
  sourceType: string;
  title: string;
  author: string;
  coverUrl: string;
  category: string;
  publisher: string;
  intro: string;
  progressPercent: number | null;
  readingState: string;
  isbn: string;
} {
  if (!entry || typeof entry !== "object") {
    return {
      sourceType: "—",
      title: BOOK_TITLE_FALLBACK,
      author: "—",
      coverUrl: "",
      category: "—",
      publisher: "—",
      intro: "—",
      progressPercent: null,
      readingState: "—",
      isbn: "—",
    };
  }
  const spec = (
    entry["spec"] && typeof entry["spec"] === "object" ? entry["spec"] : entry
  ) as Record<string, unknown>;

  const str = (val: unknown, fallback = "—") =>
    typeof val === "string" && val.trim().length > 0 ? val.trim() : fallback;

  return {
    sourceType: str(spec["sourceType"]),
    title: str(spec["title"], BOOK_TITLE_FALLBACK),
    author: str(spec["author"]),
    coverUrl: typeof spec["coverUrl"] === "string" ? spec["coverUrl"].trim() : "",
    category: str(spec["category"]),
    publisher: str(spec["publisher"]),
    intro: str(spec["intro"]),
    progressPercent:
      typeof spec["progressPercent"] === "number" && !Number.isNaN(spec["progressPercent"])
        ? spec["progressPercent"]
        : null,
    readingState: str(spec["readingState"]),
    isbn: str(spec["isbn"]),
  };
}

/** 书名缺失时的占位文案（与 `shared/format` 保持同一来源）。 */
const BOOK_TITLE_FALLBACK = displayBookTitle("");

function kv(label: string, value: string | null | undefined): VNodeChild {
  return h("p", { class: "yuejian-detail__kv" }, [
    h("span", { class: "yuejian-detail__k" }, label),
    h(
      "span",
      { class: "yuejian-detail__v" },
      value === null || value === undefined || value === "" ? "—" : value,
    ),
  ]);
}

/** 书卡信息芯片：视觉只放值，读屏补一个「标签」前缀（文本顺序：标签 + 值）。 */
interface DetailChip {
  label: string;
  value: string;
  tone: "is-info" | "is-ok" | "is-muted";
}

export const BookDetailPage = defineComponent({
  name: "YuejianBookDetailPage",
  props: {
    route: {
      type: Object as PropType<ReadingRoute>,
      required: true,
    },
    owner: {
      type: Object as PropType<OwnerContext | null>,
      default: null,
    },
  },
  emits: {
    backToShelf: () => true,
  },
  setup(props, { emit }) {
    const sequencer = new RequestSequencer();
    const entryLoader = createLoader<EntryDetailData>(sequencer, () => false);
    const publicLoader = createLoader<PublicBook>(sequencer, () => false);

    /** 封面加载失败标记（BL-05）：失败后回退到稳定占位，不留下破图与空框。 */
    const coverFailed = ref(false);
    const chaptersState = shallowRef<ChaptersState>({ status: "idle" });
    const sideExtra = shallowRef<string>("");
    const sideExtraBusy = ref(false);
    const sideExtraError = ref("");
    const isDirty = ref(false);
    let activeRouteVersion = 0;
    let isUnmounted = false;

    const resetChapters = () => {
      chaptersState.value = { status: "idle" };
    };

    const handleBackToShelf = () => {
      if (isDirty.value && typeof window !== "undefined") {
        const ok = window.confirm("你有未保存的笔记修改，确定要返回书架吗？未保存的内容将会丢失。");
        if (!ok) {
          return; // 用户取消离开：内容与 URL 保持原样
        }
      }
      isDirty.value = false;
      emit("backToShelf");
    };

    const loadChapters = async (entryId: string) => {
      const owner = props.owner;
      if (!owner || isUnmounted || chaptersState.value.status === "loading") {
        return;
      }
      const detailState = entryLoader.state.value;
      if (
        props.route.entry !== entryId ||
        detailState.status !== "ready" ||
        !detailState.data.capabilities.chapters
      ) {
        return;
      }
      const key = `chapters:${entryId}`;
      const token = sequencer.begin(key);
      chaptersState.value = { status: "loading" };
      try {
        const { data } = await listChapters(entryId, owner, token);
        if (isUnmounted || !sequencer.isCurrent(key, token) || props.route.entry !== entryId) {
          return;
        }
        sequencer.finish(key, token);
        const chapters = Array.isArray(data.chapters) ? data.chapters : [];
        chaptersState.value =
          chapters.length === 0 ? { status: "empty" } : { status: "ready", chapters };
      } catch (err) {
        if (
          isUnmounted ||
          isRequestAbortedError(err) ||
          !sequencer.isCurrent(key, token) ||
          props.route.entry !== entryId
        ) {
          return;
        }
        sequencer.finish(key, token);
        chaptersState.value = {
          status: "error",
          message: isYuejianApiError(err)
            ? formatUserErrorMessage(err.message, err.code, "加载章节失败，请重试。")
            : "加载章节失败，请重试。",
        };
      }
    };

    const loadOwnerDetail = async (entryId: string) => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      const version = ++activeRouteVersion;
      resetChapters();
      sideExtra.value = "";
      sideExtraError.value = "";
      await entryLoader.load(`entry:${entryId}`, async (token) => {
        const { data } = await getEntry(entryId, owner, token);
        return data;
      });
      if (
        isUnmounted ||
        version !== activeRouteVersion ||
        props.route.entry !== entryId ||
        props.owner !== owner
      ) {
        return;
      }
      const detailState = entryLoader.state.value;
      if (detailState.status === "ready" && detailState.data.capabilities.chapters) {
        void loadChapters(entryId);
      }
    };

    const loadPublicDetail = async (publicationId: string) => {
      sideExtra.value = "";
      sideExtraError.value = "";
      await publicLoader.load(`public-book:${publicationId}`, async (token) => {
        const { data } = await getPublicBook(publicationId, token);
        return data;
      });
    };

    const loadPublicAnnotations = async (publicationId: string) => {
      if (sideExtraBusy.value) {
        return;
      }
      sideExtraBusy.value = true;
      sideExtraError.value = "";
      const key = `public-annotations:${publicationId}`;
      const token = sequencer.begin(key);
      try {
        const { data } = await listPublicBookAnnotations(publicationId, { size: 100 }, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        const items: PublicAnnotation[] = data.items;
        sideExtra.value =
          items.length === 0
            ? "该书暂无公开摘录"
            : `公开摘录 ${items.length} 条：${items
                .slice(0, 3)
                .map((item) => item.text.slice(0, 20))
                .join(" / ")}`;
      } catch (err) {
        if (isRequestAbortedError(err) || !sequencer.isCurrent(key, token)) {
          return;
        }
        sideExtraError.value = isYuejianApiError(err)
          ? formatUserErrorMessage(err.message, err.code, "载入公开摘录失败，请重试。")
          : "载入公开摘录失败，请重试。";
      } finally {
        sideExtraBusy.value = false;
      }
    };

    // 监听路由与身份变化装载对应数据
    watch(
      [() => props.route, () => props.owner],
      ([currentRoute, currentOwner]) => {
        // 换条目/换公开书目或身份变化时重置封面与章节状态，并取消在途旧请求
        activeRouteVersion += 1;
        sequencer.cancelAll();
        coverFailed.value = false;
        resetChapters();
        sideExtra.value = "";
        sideExtraBusy.value = false;
        sideExtraError.value = "";
        if (currentRoute.error) {
          return;
        }
        if (currentRoute.entry) {
          if (currentOwner) {
            void loadOwnerDetail(currentRoute.entry);
          }
          return;
        }
        if (currentRoute.publication) {
          void loadPublicDetail(currentRoute.publication);
        }
      },
      { immediate: true },
    );

    if (getCurrentInstance()) {
      onUnmounted(() => {
        isUnmounted = true;
        activeRouteVersion += 1;
        sequencer.cancelAll();
        resetChapters();
      });
    }

    /**
     * 同步状态的中文短标签（把 FRESH/STALE 等内部状态码翻成读者能看懂的话，不直出状态码）。
     */
    const syncStateLabel = (components: EntryDetailData["components"]): string => {
      const state = components?.["detail"]?.state;
      switch (state) {
        case "FRESH":
          return "已同步";
        case "STALE":
          return "待刷新";
        case "UNFETCHED":
          return "尚未同步";
        case "ERROR":
          return "同步失败";
        default:
          return "";
      }
    };

    /**
     * 详情页封面：有合法 URL 且未失败时渲染图片，否则回退到稳定占位。
     * 主人与访客详情共用同一实现（BL-05 要求两侧渲染一致）。
     */
    const renderCover = (coverUrl: string | null | undefined, title: string): VNodeChild =>
      coverUrl && !coverFailed.value
        ? h("div", { class: "yuejian-detail__cover" }, [
            h("img", {
              src: coverUrl,
              alt: `《${displayBookTitle(title)}》封面`,
              loading: "lazy",
              decoding: "async",
              onError: () => {
                coverFailed.value = true;
              },
            }),
          ])
        : h("div", { class: "yuejian-detail__cover is-fallback" }, "📖");

    const renderHeader = () =>
      h("div", { class: "yuejian-detail__header" }, [
        h("div", { class: "yuejian-detail__header-left" }, [
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button is-primary yuejian-detail__back",
              "aria-label": "返回书架",
              onClick: handleBackToShelf,
            },
            "← 返回书架",
          ),
        ]),
      ]);

    const renderChips = (chips: DetailChip[]): VNodeChild =>
      chips.length === 0
        ? null
        : h(
            "div",
            { class: "yuejian-detail__chips" },
            chips.map((chip) =>
              h("span", { key: chip.label, class: `yuejian-detail__chip ${chip.tone}` }, [
                h("span", { class: "yuejian-sr-only" }, chip.label),
                h("span", { class: "yuejian-detail__chip-value" }, chip.value),
              ]),
            ),
          );

    /** 阅读进度条：进度缺失时整行不渲染，避免出现 "null%"。 */
    const renderProgress = (percent: number | null): VNodeChild => {
      if (percent === null || Number.isNaN(percent)) {
        return null;
      }
      const clamped = Math.max(0, Math.min(100, Math.round(percent)));
      return h("div", { class: "yuejian-detail__progress" }, [
        h("span", { class: "yuejian-detail__k" }, "阅读进度"),
        h(
          "span",
          {
            class: "yuejian-detail__progress-track",
            role: "img",
            "aria-label": `阅读进度 ${clamped}%`,
          },
          [h("span", { class: "yuejian-detail__progress-bar", style: { width: `${clamped}%` } })],
        ),
        h("strong", { class: "yuejian-detail__progress-value" }, `${clamped}%`),
      ]);
    };

    /** 详情加载骨架：形状与真实信息卡一致，避免加载时页面跳动。 */
    const renderDetailSkeleton = () =>
      h(
        "div",
        {
          class: "yuejian-detail__skeleton",
          role: "status",
          "aria-busy": "true",
          "aria-label": "正在加载书籍详情",
        },
        [
          h("div", { class: "yuejian-skeleton yuejian-detail__skeleton-cover" }),
          h("div", { class: "yuejian-detail__skeleton-body" }, [
            h("span", { class: "yuejian-skeleton yuejian-detail__skeleton-line is-title" }),
            h("span", { class: "yuejian-skeleton yuejian-detail__skeleton-line is-meta" }),
            h("span", { class: "yuejian-skeleton yuejian-detail__skeleton-line is-block" }),
            h("span", { class: "yuejian-skeleton yuejian-detail__skeleton-line is-text" }),
          ]),
        ],
      );

    const renderChaptersSection = (entryId: string, enabled: boolean | undefined): VNodeChild => {
      if (!enabled) {
        return null;
      }
      const state = chaptersState.value;
      let body: VNodeChild;
      switch (state.status) {
        case "loading":
          body = h(
            "p",
            {
              class: "yuejian-detail__chapters-status",
              role: "status",
              "aria-live": "polite",
            },
            "正在加载章节目录…",
          );
          break;
        case "empty":
          body = h(
            "p",
            { class: "yuejian-detail__chapters-empty", role: "status" },
            "该书暂无可展示章节",
          );
          break;
        case "error":
          body = h(
            "div",
            {
              class: "yuejian-notice is-error yuejian-detail__chapters-error",
              role: "alert",
            },
            [
              h("p", {}, state.message),
              h("div", { class: "yuejian-feature__actions" }, [
                h(
                  "button",
                  {
                    type: "button",
                    class: "yuejian-feature__button yuejian-detail__chapters-retry",
                    onClick: () => void loadChapters(entryId),
                  },
                  "重试",
                ),
              ]),
            ],
          );
          break;
        case "ready":
          // UX-01：进入即自动载入，全量渲染 <ol>，不截断、不分页、不做多列。
          body = h("div", { class: "yuejian-detail__chapters-wrap" }, [
            h(
              "ol",
              {
                class: "yuejian-detail__chapters-list",
                "aria-label": `章节目录，共 ${state.chapters.length} 节`,
              },
              state.chapters.map((chapter, index) => {
                const rawTitle = typeof chapter.title === "string" ? chapter.title.trim() : "";
                const chapterTitle = rawTitle.length > 0 ? rawTitle : "未命名章节";
                const level =
                  typeof chapter.level === "number" && chapter.level > 1
                    ? Math.min(chapter.level, 4)
                    : 1;
                return h(
                  "li",
                  {
                    key: chapter.chapterUid ?? chapter.chapterIdx ?? index,
                    class: [
                      "yuejian-detail__chapter-item",
                      level > 1 ? `is-level-${level}` : "",
                    ]
                      .filter(Boolean)
                      .join(" "),
                    // 序号徽标由 CSS 的 ::before content: attr(...) 渲染，DOM 不额外塞文本。
                    "data-chapter-index": String(index + 1).padStart(2, "0"),
                  },
                  chapterTitle,
                );
              }),
            ),
          ]);
          break;
        default:
          body = null;
      }

      if (!body) {
        return null;
      }

      const sectionTitle =
        state.status === "ready" ? `章节目录（共 ${state.chapters.length} 节）` : "章节目录";
      return h("section", { class: "yuejian-detail__chapters", "aria-label": "章节目录" }, [
        h("div", { class: "yuejian-detail__section-head" }, [
          h("h2", { class: "yuejian-detail__section-title" }, sectionTitle),
        ]),
        body,
      ]);
    };

    return () => {
      const currentRoute = props.route;

      // 1. 参数错误或冲突：明确提示，不发任何接口请求（F04 验收 5）
      if (currentRoute.error) {
        return h("div", { class: "yuejian-detail" }, [
          renderHeader(),
          h("div", { class: "yuejian-notice is-error", role: "alert" }, [
            h("p", { class: "yuejian-detail__notice-title" }, "参数错误"),
            h("p", {}, currentRoute.error),
          ]),
        ]);
      }

      // 2. 访客试图访问主人私密条目（entry）：直接拒绝，不调 O 组接口（F04 验收 4 & 5）
      if (currentRoute.entry && !props.owner) {
        return h("div", { class: "yuejian-detail" }, [
          renderHeader(),
          h("div", { class: "yuejian-notice is-error", role: "alert" }, [
            h("p", { class: "yuejian-detail__notice-title" }, "无权访问"),
            h("p", {}, "未登录或当前为访客会话，私人书籍详情仅主人可见。"),
          ]),
        ]);
      }

      // 3. 主人书籍详情（entry + owner）
      if (currentRoute.entry && props.owner) {
        const entryId = currentRoute.entry;
        const owner = props.owner;
        const detailState = entryLoader.state.value;

        return h("div", { class: "yuejian-detail" }, [
          renderHeader(),
          detailState.status === "loading"
            ? renderDetailSkeleton()
            : renderLoadState(detailState, {
                empty: "条目不存在",
                onRetry: () => void loadOwnerDetail(entryId),
                render: (data) => {
                  const info = extractEntryFields(data.entry);
                  const chips: DetailChip[] = [];
                  const typeLabel = entryTypeLabel(info.sourceType);
                  if (typeLabel) {
                    chips.push({ label: "类型", value: typeLabel, tone: "is-info" });
                  }
                  const readingLabel = readingStateLabel(info.readingState);
                  if (readingLabel) {
                    chips.push({ label: "阅读状态", value: readingLabel, tone: "is-ok" });
                  }
                  const syncLabel = syncStateLabel(data.components);
                  if (syncLabel) {
                    chips.push({ label: "同步状态", value: syncLabel, tone: "is-muted" });
                  }

                  return h("div", { class: "yuejian-detail__content" }, [
                    h("div", { class: "yuejian-detail__card" }, [
                      renderCover(info.coverUrl, info.title),
                      h("div", { class: "yuejian-detail__info" }, [
                        h("div", { class: "yuejian-detail__title-row" }, [
                          h(
                            "h1",
                            { class: "yuejian-detail__title" },
                            displayBookTitle(info.title),
                          ),
                          renderChips(chips),
                        ]),
                        h("div", { class: "yuejian-detail__kv-grid" }, [
                          kv("作者", info.author),
                          kv("出版社", info.publisher),
                          kv("分类", info.category),
                        ]),
                        renderProgress(info.progressPercent),
                        h("p", { class: "yuejian-detail__intro" }, info.intro),
                      ]),
                    ]),
                    renderChaptersSection(entryId, data.capabilities.chapters),
                    // 复用 NoteEditor（纯只读），key 与 entryId 强绑定，切书取消旧请求
                    h(NoteEditor, {
                      key: entryId,
                      entryId,
                      owner,
                      bookTitle: info.title,
                      onDirtyChange: (dirty: boolean) => {
                        isDirty.value = dirty;
                      },
                    }),
                  ]);
                },
              }),
        ]);
      }

      // 4. 访客公开书籍详情（publication）——只调 P 组，绝不挂载 NoteEditor
      if (currentRoute.publication) {
        const publicationId = currentRoute.publication;
        const publicState = publicLoader.state.value;

        return h("div", { class: "yuejian-detail" }, [
          renderHeader(),
          publicState.status === "loading"
            ? renderDetailSkeleton()
            : renderLoadState(publicState, {
                empty: "书目不存在或已撤回",
                onRetry: () => void loadPublicDetail(publicationId),
                render: (data) =>
                  h("div", { class: "yuejian-detail__content" }, [
                    h("div", { class: "yuejian-detail__card" }, [
                      renderCover(data.coverUrl, data.title),
                      h("div", { class: "yuejian-detail__info" }, [
                        h("div", { class: "yuejian-detail__title-row" }, [
                          h("h1", { class: "yuejian-detail__title" }, displayBookTitle(data.title)),
                          renderChips([
                            { label: "公开状态", value: "主人已公开书目", tone: "is-ok" },
                          ]),
                        ]),
                        h("div", { class: "yuejian-detail__kv-grid" }, [
                          kv("作者", data.author),
                          kv("出版方", data.publisher),
                          kv("分类", data.category),
                          kv("发布时间", formatLocalDateTime(data.publishedAt)),
                        ]),
                        renderProgress(
                          typeof data.progressPercent === "number" ? data.progressPercent : null,
                        ),
                        h("p", { class: "yuejian-detail__intro" }, data.intro ?? ""),
                        h("div", { class: "yuejian-feature__actions" }, [
                          h(
                            "button",
                            {
                              type: "button",
                              class: "yuejian-feature__button",
                              disabled: sideExtraBusy.value,
                              onClick: () => void loadPublicAnnotations(publicationId),
                            },
                            "载入公开摘录",
                          ),
                        ]),
                        sideExtraError.value
                          ? h(
                              "div",
                              { class: "yuejian-notice is-error", role: "alert" },
                              sideExtraError.value,
                            )
                          : null,
                        sideExtra.value
                          ? h("p", { class: "yuejian-feature__hint" }, sideExtra.value)
                          : null,
                      ]),
                    ]),
                  ]),
              }),
        ]);
      }

      // 默认空回落
      return h("div", { class: "yuejian-detail" }, [
        renderHeader(),
        h("p", { class: "yuejian-feature__hint" }, "未指定要查看的书籍。"),
      ]);
    };
  },
});
