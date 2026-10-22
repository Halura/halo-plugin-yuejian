// 书籍独立详情页（F04，替代原有侧边抽屉）。
//
// 契约（FUNCTIONAL_REPAIR_PLAN.md §6）：
// - 主人详情：/reading?tab=shelf&entry=<entryId>
// - 访客详情：/reading?tab=shelf&publication=<publicationId>
// - 两者同时存在或格式非法 → 明确错误 + 提供返回书架，不任选其一、不发业务请求
// - 主人详情显示封面、书名、作者、出版社、简介、进度与同步状态 + 复用 NoteEditor；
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
import { NoteEditor } from "./note-editor";

export interface ReadingRoute {
  tab: string;
  entry: string | null;
  publication: string | null;
  /** 是否存在参数冲突或格式非法错误 */
  error: string | null;
}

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
      title: "未命名书籍",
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
    title: str(spec["title"], "未命名书籍"),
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

function kv(label: string, value: string | null | undefined): VNodeChild {
  return h("p", { class: "yuejian-feature__kv" }, [
    h("span", { class: "yuejian-feature__k" }, label),
    h("span", {}, value === null || value === undefined || value === "" ? "—" : value),
  ]);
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

    const sideExtra = shallowRef<string>("");
    const sideExtraBusy = ref(false);
    const sideExtraError = ref("");
    const isDirty = ref(false);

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

    const loadOwnerDetail = async (entryId: string) => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      sideExtra.value = "";
      sideExtraError.value = "";
      await entryLoader.load(`entry:${entryId}`, async (token) => {
        const { data } = await getEntry(entryId, owner, token);
        return data;
      });
    };

    const loadPublicDetail = async (publicationId: string) => {
      sideExtra.value = "";
      sideExtraError.value = "";
      await publicLoader.load(`public-book:${publicationId}`, async (token) => {
        const { data } = await getPublicBook(publicationId, token);
        return data;
      });
    };

    const loadChapters = async (entryId: string) => {
      const owner = props.owner;
      if (!owner || sideExtraBusy.value) {
        return;
      }
      sideExtraBusy.value = true;
      sideExtraError.value = "";
      const key = `chapters:${entryId}`;
      const token = sequencer.begin(key);
      try {
        const { data } = await listChapters(entryId, owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        const titles = data.chapters
          .slice(0, 5)
          .map((c) => c.title ?? "(未命名章节)")
          .join("、");
        sideExtra.value = `共 ${data.chapters.length} 章：${titles}${data.chapters.length > 5 ? "…" : ""}`;
      } catch (err) {
        if (isRequestAbortedError(err) || !sequencer.isCurrent(key, token)) {
          return;
        }
        sideExtraError.value = isYuejianApiError(err)
          ? `${err.message}（${err.code}）`
          : "载入章节失败，请重试。";
      } finally {
        sideExtraBusy.value = false;
      }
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
          ? `${err.message}（${err.code}）`
          : "载入公开摘录失败，请重试。";
      } finally {
        sideExtraBusy.value = false;
      }
    };

    // 监听路由与身份变化装载对应数据
    watch(
      [() => props.route, () => props.owner],
      ([currentRoute, currentOwner]) => {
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
        sequencer.cancelAll();
      });
    }

    const renderHeader = () =>
      h("div", { class: "yuejian-feature__detail-header" }, [
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button is-primary yuejian-feature__back-button",
            "aria-label": "返回书架",
            onClick: handleBackToShelf,
          },
          "← 返回书架",
        ),
      ]);

    return () => {
      const currentRoute = props.route;

      // 1. 参数错误或冲突：明确提示，不发任何接口请求（F04 验收 5）
      if (currentRoute.error) {
        return h("div", { class: "yuejian-feature yuejian-feature__detail" }, [
          renderHeader(),
          h(
            "div",
            { class: "yuejian-feature__notice is-error", role: "alert" },
            [
              h("p", { class: "yuejian-feature__notice-title" }, "参数错误"),
              h("p", {}, currentRoute.error),
            ],
          ),
        ]);
      }

      // 2. 访客试图访问主人私密条目（entry）：直接拒绝，不调 O 组接口（F04 验收 4 & 5）
      if (currentRoute.entry && !props.owner) {
        return h("div", { class: "yuejian-feature yuejian-feature__detail" }, [
          renderHeader(),
          h(
            "div",
            { class: "yuejian-feature__notice is-error", role: "alert" },
            [
              h("p", { class: "yuejian-feature__notice-title" }, "无权访问"),
              h("p", {}, "未登录或当前为访客会话，私人书籍详情仅主人可见。"),
            ],
          ),
        ]);
      }

      // 3. 主人书籍详情（entry + owner）
      if (currentRoute.entry && props.owner) {
        const entryId = currentRoute.entry;
        const owner = props.owner;

        return h("div", { class: "yuejian-feature yuejian-feature__detail" }, [
          renderHeader(),
          renderLoadState(entryLoader.state.value, {
            empty: "条目不存在",
            onRetry: () => void loadOwnerDetail(entryId),
            render: (data) => {
              const info = extractEntryFields(data.entry);
              const flags = Object.entries(data.capabilities)
                .filter(([, enabled]) => enabled === true)
                .map(([name]) => name)
                .join("、");
              const compState = Object.entries(data.components)
                .map(([name, state]) => `${name}:${state.state}`)
                .join(" · ");

              return h("div", { class: "yuejian-feature__detail-content" }, [
                h("div", { class: "yuejian-feature__detail-card" }, [
                  info.coverUrl
                    ? h("div", { class: "yuejian-feature__detail-cover" }, [
                        h("img", {
                          src: info.coverUrl,
                          alt: `《${info.title}》封面`,
                          loading: "lazy",
                          decoding: "async",
                        }),
                      ])
                    : h(
                        "div",
                        { class: "yuejian-feature__detail-cover is-fallback" },
                        "📖",
                      ),
                  h("div", { class: "yuejian-feature__detail-info" }, [
                    h("h1", { class: "yuejian-feature__detail-title" }, info.title),
                    kv("作者", info.author),
                    kv("出版社", info.publisher),
                    kv("分类", info.category),
                    kv("类型", info.sourceType),
                    kv(
                      "阅读进度",
                      info.progressPercent !== null ? `${info.progressPercent}%` : "未读/无进度",
                    ),
                    kv("阅读状态", info.readingState),
                    kv("简介", info.intro),
                    kv("能力", flags || "—"),
                    kv("组件状态", compState || "—"),
                    data.capabilities.chapters
                      ? h("div", { class: "yuejian-feature__actions" }, [
                          h(
                            "button",
                            {
                              type: "button",
                              class: "yuejian-feature__button",
                              disabled: sideExtraBusy.value,
                              onClick: () => void loadChapters(entryId),
                            },
                            "载入章节目录",
                          ),
                        ])
                      : null,
                    sideExtraError.value
                      ? h(
                          "div",
                          { class: "yuejian-feature__notice is-error", role: "alert" },
                          sideExtraError.value,
                        )
                      : null,
                    sideExtra.value
                      ? h("p", { class: "yuejian-feature__hint" }, sideExtra.value)
                      : null,
                  ]),
                ]),
                // 复用 NoteEditor，key 与 entryId 强绑定，切书取消旧请求
                h(NoteEditor, {
                  key: entryId,
                  entryId: entryId,
                  owner: owner,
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

        return h("div", { class: "yuejian-feature yuejian-feature__detail" }, [
          renderHeader(),
          renderLoadState(publicLoader.state.value, {
            empty: "书目不存在或已撤回",
            onRetry: () => void loadPublicDetail(publicationId),
            render: (data) =>
              h("div", { class: "yuejian-feature__detail-content" }, [
                h("div", { class: "yuejian-feature__detail-card" }, [
                  data.coverUrl
                    ? h("div", { class: "yuejian-feature__detail-cover" }, [
                        h("img", {
                          src: data.coverUrl,
                          alt: `《${data.title}》封面`,
                          loading: "lazy",
                          decoding: "async",
                        }),
                      ])
                    : h(
                        "div",
                        { class: "yuejian-feature__detail-cover is-fallback" },
                        "📖",
                      ),
                  h("div", { class: "yuejian-feature__detail-info" }, [
                    h("h1", { class: "yuejian-feature__detail-title" }, data.title),
                    kv("作者", data.author),
                    kv("分类", data.category),
                    kv("出版方", data.publisher),
                    kv(
                      "阅读进度",
                      typeof data.progressPercent === "number"
                        ? `${data.progressPercent}%`
                        : "—",
                    ),
                    kv("发布时间", data.publishedAt),
                    kv("简介", data.intro),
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
                          { class: "yuejian-feature__notice is-error", role: "alert" },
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
      return h("div", { class: "yuejian-feature yuejian-feature__detail" }, [
        renderHeader(),
        h("p", { class: "yuejian-feature__hint" }, "未指定要查看的书籍。"),
      ]);
    };
  },
});
