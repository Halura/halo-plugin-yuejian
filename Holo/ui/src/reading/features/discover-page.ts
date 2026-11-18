// 页面 6/6：发现（主人，Branch B08 / T09，UX-06 搜索下拉浮层 / UI-R2 t8）。
//
// 调用点（全部 O 组）：
// - `GET O/recommendations`（docs/openapi.yaml:543-576）个性化推荐；
// - `GET O/search?q=`（:503-541）电子书搜索（q 必填 1—100 字，scope 固定 10）。
// 两者都用**服务端不透明 token** 翻页（`nextPageToken`，10 分钟过期；`complete=true` 表示到终点），
// 不是 page/size 分页——因此本页不做页码控件，只做「加载更多」。
// 主干的 `POST O/catalog-entries`（建立本地条目）本页不使用（T09 闭环不需要），故不封装调用。
//
// UI-R2（t8）：外观按 docs/design/ui-refresh/06-discover.html 落地——搜索框 + 正下方绝对定位
// 下拉浮层（展开过渡 / 关键词高亮 / 四态 / 加载更多 / 单书同步），下方「为你推荐」卡片网格。
// 页面专属样式在 ./discover.css（.yuejian-discover__* 前缀），颜色只消费 reading.css 的全局
// --yuejian-* 令牌；`yuejian-feature__search` / `yuejian-feature__search-dropdown` /
// `yuejian-feature__discover-item` 等旧类名保留为 UX-06 / F07 测试锚点（不再挂样式）。
// 读者面向红线：无角色胶囊、不直出内部 ID（entryId/runId）、无工程自白、不直出 ISO。
// 契约边界：DiscoveryItem 只提供 title/author/coverUrl/ratingPercent/inShelf/entryId；
// 设计稿里的「简介 / 推荐理由」字段不在上游契约内，不伪造文案，推荐信号由「推荐值」徽章承载。

import {
  defineComponent,
  getCurrentInstance,
  h,
  onUnmounted,
  ref,
  shallowRef,
  watch,
  type PropType,
  type VNode,
  type VNodeChild,
} from "vue";

import "./discover.css";

import { listRecommendations, searchBooks, type OwnerContext } from "../../shared/api";
import type { DiscoveryItem, DiscoveryPageData } from "../../shared/contract";
import { formatUserErrorMessage } from "../../shared/format";
import { RequestSequencer } from "../../shared/http";
import { createLoader, renderLoadState } from "./loadable";
import { createSyncRunner, syncStateLabel } from "./sync-run";
import { renderOwnerOnly } from "./note-editor";

const SEARCH_DEBOUNCE_MS = 300;
const SEARCH_KEY = "search";
/** 契约 q 上限（docs/openapi.yaml:739 maxLength 100）：输入框 maxlength 限制，请求前再兜底。 */
const SEARCH_MAX_LENGTH = 100;

/**
 * 严格校验仅允许 http: / https: 绝对协议，杜绝 javascript:/data:/ftp: 或畸形字符串（F07 契约 §9.3）。
 */
export function isHttpUrl(url: string | null | undefined): boolean {
  if (!url || typeof url !== "string") {
    return false;
  }
  const trimmed = url.trim();
  if (!trimmed) {
    return false;
  }
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
  } catch {
    return false;
  }
}

/**
 * 发现页小型书籍封面组件（推荐与搜索共用）。
 * - 固定宽高比（3:4），object-fit: cover（外观见 discover.css）；
 * - 原生 loading="lazy" 与 decoding="async"；
 * - 缺图/坏图/404/非法协议稳定回退占位，布局不塌陷；
 * - 仅在 URL 变化时重置失败标记，避免在同一 URL 上无限重试。
 */
export const DiscoverCover = defineComponent({
  name: "YuejianDiscoverCover",
  props: {
    coverUrl: {
      type: String as PropType<string | null | undefined>,
      default: null,
    },
    title: {
      type: String,
      default: "",
    },
  },
  setup(props) {
    const failed = ref(false);

    // 仅在 URL 变化时重置失败标记，避免在同一 URL 上无限重试
    watch(
      () => props.coverUrl,
      () => {
        failed.value = false;
      },
      { flush: "sync" },
    );

    return () => {
      const valid = isHttpUrl(props.coverUrl);
      const showImage = valid && !failed.value;

      return h(
        "div",
        {
          class: "yuejian-discover__cover",
          "aria-hidden": "true",
        },
        [
          showImage
            ? h("img", {
                class: "yuejian-discover__cover-image",
                src: props.coverUrl!,
                alt: props.title ? `《${props.title}》封面` : "",
                loading: "lazy",
                decoding: "async",
                onError: () => {
                  failed.value = true;
                },
              })
            : h(
                "span",
                {
                  class: "yuejian-discover__cover-fallback",
                },
                "📖",
              ),
        ],
      );
    };
  },
});

/** 推荐值徽章文案：缺失如实说「评分未知」，不伪造 0。 */
function ratingLabel(item: DiscoveryItem): string {
  return item.ratingPercent === null || item.ratingPercent === undefined
    ? "评分未知"
    : `推荐值 ${item.ratingPercent}%`;
}

/**
 * 关键词高亮（UX-06 / 06 设计稿）：按关键词不区分大小写拆分文本，命中段包 <mark>。
 * 纯 vnode 文本拼接，不走 innerHTML；关键词先做正则转义，元字符按字面匹配。
 * 无关键词或未命中时原样返回字符串（保持「标题是单一文本节点」的既有契约）。
 */
export function highlightText(text: string, keyword: string): string | (string | VNode)[] {
  const kw = keyword.trim();
  if (!kw || !text) {
    return text;
  }
  const escaped = kw.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const parts = text.split(new RegExp(`(${escaped})`, "gi"));
  if (parts.length <= 1) {
    return text;
  }
  return parts.map((part, index) =>
    index % 2 === 1
      ? h("mark", { key: `hl-${index}`, class: "yuejian-discover__hl" }, part)
      : part,
  );
}

/**
 * 搜索浮层列表项（06 设计稿：封面缩略图 + 标题/徽章 + 作者 + 同步入口）。
 * 不直出 entryId；未在架/未建条目给读者面向的说明而不是内部标识。
 */
export function renderItem(item: DiscoveryItem, actions: VNodeChild[], keyword = ""): VNodeChild {
  const syncable = item.inShelf && item.entryId;
  return h(
    "li",
    { key: item.bookId, class: "yuejian-feature__discover-item yuejian-discover__dropdown-item" },
    [
      h("div", { class: "yuejian-discover__thumb" }, [
        h(DiscoverCover, { coverUrl: item.coverUrl, title: item.title }),
      ]),
      h("div", { class: "yuejian-discover__dropdown-body" }, [
        h("div", { class: "yuejian-discover__dropdown-title-row" }, [
          h(
            "span",
            { class: "yuejian-feature__list-title yuejian-discover__dropdown-title" },
            highlightText(item.title, keyword),
          ),
          h("span", { class: "yuejian-discover__chip is-accent" }, ratingLabel(item)),
          h(
            "span",
            { class: item.inShelf ? "yuejian-discover__chip is-ok" : "yuejian-discover__chip" },
            item.inShelf ? "已在书架" : "未在书架",
          ),
        ]),
        h(
          "span",
          { class: "yuejian-feature__list-meta yuejian-discover__dropdown-sub" },
          highlightText(item.author ?? "作者未知", keyword),
        ),
      ]),
      syncable
        ? h("div", { class: "yuejian-feature__actions yuejian-discover__dropdown-actions" }, actions)
        : h("div", { class: "yuejian-discover__dropdown-actions" }, [
            h("span", { class: "yuejian-discover__chip" }, "需先在微信读书加书架后同步"),
          ]),
    ],
  );
}

/**
 * 「为你推荐」卡片（06 设计稿：封面 + 书名/作者/徽章 + 同步入口）。
 * 简介与推荐理由不在 DiscoveryItem 契约内，不伪造；进场动效按索引错峰（上限 220ms）。
 */
export function renderRecCard(item: DiscoveryItem, index: number, actions: VNodeChild[]): VNodeChild {
  const syncable = item.inShelf && item.entryId;
  return h(
    "li",
    {
      key: item.bookId,
      class: "yuejian-discover__card",
      style: { animationDelay: `${Math.min(index * 35, 220)}ms` },
    },
    [
      h("div", { class: "yuejian-discover__rec-cover" }, [
        h(DiscoverCover, { coverUrl: item.coverUrl, title: item.title }),
      ]),
      h("div", { class: "yuejian-discover__card-body" }, [
        h("div", { class: "yuejian-discover__card-info" }, [
          h("h4", { class: "yuejian-discover__card-title" }, item.title),
          h("p", { class: "yuejian-discover__card-author" }, item.author ?? "作者未知"),
          h("div", { class: "yuejian-discover__card-badges" }, [
            h("span", { class: "yuejian-discover__chip is-accent" }, ratingLabel(item)),
            h(
              "span",
              { class: item.inShelf ? "yuejian-discover__chip is-ok" : "yuejian-discover__chip" },
              item.inShelf ? "已在书架" : "外部推荐",
            ),
          ]),
        ]),
        h(
          "div",
          { class: "yuejian-discover__card-footer" },
          syncable
            ? actions
            : [h("span", { class: "yuejian-discover__chip" }, "需先在微信读书加书架后同步")],
        ),
      ]),
    ],
  );
}

export const DiscoverPage = defineComponent({
  name: "YuejianDiscoverPage",
  props: {
    owner: {
      type: Object as PropType<OwnerContext | null>,
      default: null,
    },
  },
  setup(props) {
    const sequencer = new RequestSequencer();
    const query = ref("");
    const dropdownOpen = ref(false);
    const searchBoxRef = shallowRef<HTMLElement | null>(null);
    const syncedEntryId = shallowRef<string | null>(null);
    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;
    let debounceTimer: ReturnType<typeof setTimeout> | null = null;
    let committedQuery = "";

    const emptyPage = (): DiscoveryPageData => ({
      items: [],
      nextPageToken: null,
      complete: true,
    });

    const recommendations = createLoader<DiscoveryPageData>(
      sequencer,
      (data) => data.items.length === 0,
      { status: "loading" },
    );
    const search = createLoader<DiscoveryPageData>(sequencer, (data) => data.items.length === 0, {
      status: "empty",
    });

    const clearDebounce = () => {
      if (debounceTimer !== null) {
        clearTimeout(debounceTimer);
        debounceTimer = null;
      }
    };

    const resetSearch = () => {
      clearDebounce();
      sequencer.cancel(SEARCH_KEY);
      committedQuery = "";
      dropdownOpen.value = false;
      search.state.value = { status: "empty" };
    };

    const loadRecommendations = async (more: boolean) => {
      const current = props.owner;
      if (!current) {
        return;
      }
      const owner: OwnerContext = current;
      const previous = more && recommendations.state.value.status === "ready"
        ? recommendations.state.value.data
        : emptyPage();
      await recommendations.load(more ? "recommendations:more" : "recommendations", async (token) => {
        const { data } = await listRecommendations(owner, previous.nextPageToken ?? undefined, token);
        return {
          items: [...previous.items, ...data.items],
          nextPageToken: data.nextPageToken ?? null,
          complete: data.complete,
        };
      });
    };

    const runSearch = async (more: boolean) => {
      const current = props.owner;
      const trimmedQuery = query.value.trim();
      if (more) {
        if (!current || committedQuery.length === 0 || trimmedQuery !== committedQuery) {
          return;
        }
      }
      const q = more ? committedQuery : trimmedQuery;
      // q 契约 1—100 字：空词不发请求；超长（绕过 maxlength 的注入）同样拒绝。
      if (!current || q.length === 0 || q.length > SEARCH_MAX_LENGTH) {
        resetSearch();
        return;
      }
      committedQuery = q;
      const owner: OwnerContext = current;
      const previous = more && search.state.value.status === "ready"
        ? search.state.value.data
        : emptyPage();
      dropdownOpen.value = true;
      await search.load(SEARCH_KEY, async (token) => {
        const { data } = await searchBooks(q, owner, previous.nextPageToken ?? undefined, token);
        return {
          items: [...previous.items, ...data.items],
          nextPageToken: data.nextPageToken ?? null,
          complete: data.complete,
        };
      });
    };

    const handleInput = (event: Event) => {
      const target = event.target as HTMLInputElement | null;
      query.value = target?.value ?? "";
      clearDebounce();
      const trimmed = query.value.trim();
      if (trimmed.length === 0) {
        resetSearch();
        return;
      }
      if (trimmed !== committedQuery) {
        sequencer.cancel(SEARCH_KEY);
        committedQuery = "";
        dropdownOpen.value = false;
        search.state.value = { status: "empty" };
      }
      debounceTimer = setTimeout(() => {
        debounceTimer = null;
        void runSearch(false);
      }, SEARCH_DEBOUNCE_MS);
    };

    const triggerImmediateSearch = () => {
      clearDebounce();
      if (query.value.trim().length === 0) {
        resetSearch();
        return;
      }
      void runSearch(false);
    };

    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && (dropdownOpen.value || debounceTimer !== null)) {
        clearDebounce();
        dropdownOpen.value = false;
      }
    };

    const handlePointerDown = (event: Event) => {
      if (!dropdownOpen.value && debounceTimer === null) {
        return;
      }
      const container = searchBoxRef.value;
      const target = event.target as Node | null;
      if (
        container &&
        target &&
        typeof container.contains === "function" &&
        container.contains(target)
      ) {
        return;
      }
      clearDebounce();
      dropdownOpen.value = false;
    };

    if (typeof document !== "undefined") {
      document.addEventListener("keydown", handleKeyDown);
      document.addEventListener("pointerdown", handlePointerDown);
    }

    if (getCurrentInstance()) {
      onUnmounted(() => {
        clearDebounce();
        if (typeof document !== "undefined") {
          document.removeEventListener("keydown", handleKeyDown);
          document.removeEventListener("pointerdown", handlePointerDown);
        }
        sequencer.cancelAll();
      });
    }

    const runSync = async (entryId: string) => {
      if (!sync) {
        return;
      }
      syncedEntryId.value = entryId;
      await sync.start("BOOK", entryId);
    };

    const syncRow = (item: DiscoveryItem): VNodeChild[] => {
      const busyOnThis = Boolean(sync?.busy.value) && syncedEntryId.value === item.entryId;
      const actions: VNodeChild[] = [
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button yuejian-discover__sync-btn",
            disabled: sync?.busy.value ?? true,
            onClick: () => item.entryId && void runSync(item.entryId),
          },
          busyOnThis ? "同步中…" : "同步这本书",
        ),
      ];
      // 状态行只给中文短标签：不直出内部 runId，也不直出契约状态枚举。
      if (sync && syncedEntryId.value === item.entryId && sync.snapshot.value) {
        const snapshot = sync.snapshot.value;
        actions.push(
          h(
            "span",
            { class: "yuejian-discover__sync-status" },
            snapshot.timedOut ? "仍在运行，稍后可回来查看" : syncStateLabel(snapshot.state),
          ),
        );
      }
      if (sync && syncedEntryId.value === item.entryId && sync.errorMessage.value) {
        actions.push(
          h(
            "span",
            { class: "yuejian-discover__sync-status is-error" },
            formatUserErrorMessage(sync.errorMessage.value, undefined, "同步失败，请稍后重试。"),
          ),
        );
      }
      return actions;
    };

    void loadRecommendations(false);

    return () => {
      const owner = props.owner;
      if (!owner) {
        return renderOwnerOnly();
      }
      const recommendationsNode = (data: DiscoveryPageData) =>
        h("div", { class: "yuejian-discover__rec-body" }, [
          h(
            "ul",
            { class: "yuejian-discover__grid" },
            data.items.map((item, index) => renderRecCard(item, index, syncRow(item))),
          ),
          h("div", { class: "yuejian-discover__rec-footer" }, [
            h(
              "span",
              { class: "yuejian-discover__cursor-hint" },
              data.complete ? "已加载全部推荐" : "可继续加载更多推荐书目",
            ),
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                disabled: data.nextPageToken === null || data.nextPageToken === undefined,
                onClick: () => void loadRecommendations(true),
              },
              "加载更多推荐",
            ),
          ]),
        ]);

      const searchNode = (data: DiscoveryPageData) =>
        h("div", { class: "yuejian-discover__dropdown-result" }, [
          h(
            "ul",
            { class: "yuejian-discover__dropdown-list" },
            data.items.map((item) => renderItem(item, syncRow(item), committedQuery)),
          ),
          h("div", { class: "yuejian-discover__dropdown-footer" }, [
            h(
              "span",
              { class: "yuejian-discover__cursor-hint" },
              data.complete ? "已加载全部结果" : "还有更多匹配结果",
            ),
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button yuejian-discover__btn-sm",
                disabled: data.nextPageToken === null || data.nextPageToken === undefined,
                onClick: () => void runSearch(true),
              },
              "加载更多结果",
            ),
          ]),
        ]);

      const showDropdown = dropdownOpen.value && query.value.trim().length > 0;
      const kw = query.value.trim();
      const searchState = search.state.value;

      // 浮层头部标题随四态切换（06 设计稿）；计数徽章只在有数据时出现。
      let dropdownTitle: VNodeChild;
      if (searchState.status === "loading") {
        dropdownTitle = `正在检索「${kw}」…`;
      } else if (searchState.status === "error") {
        dropdownTitle = "搜索请求失败";
      } else if (searchState.status === "empty") {
        dropdownTitle = "搜索结果（0 条）";
      } else {
        dropdownTitle = [
          `搜索「${kw}」结果`,
          h(
            "span",
            { class: "yuejian-discover__chip is-accent" },
            `${searchState.data.items.length} 本匹配`,
          ),
        ];
      }

      const recState = recommendations.state.value;
      const recCountText =
        recState.status === "ready"
          ? `当前展示 ${recState.data.items.length} 本`
          : recState.status === "loading"
            ? "加载中…"
            : recState.status === "empty"
              ? "0 本"
              : "加载失败";

      return h("div", { class: "yuejian-feature yuejian-discover" }, [
        h(
          "div",
          {
            class:
              "yuejian-discover__search yuejian-feature__search" +
              (showDropdown ? " is-dropdown-open" : ""),
            ref: searchBoxRef,
          },
          [
            h("div", { class: "yuejian-discover__bar" }, [
              h("div", { class: "yuejian-discover__input-wrap" }, [
                h(
                  "svg",
                  {
                    class: "yuejian-discover__input-icon",
                    viewBox: "0 0 24 24",
                    "aria-hidden": "true",
                    focusable: "false",
                    fill: "none",
                    stroke: "currentColor",
                    "stroke-width": "1.8",
                    "stroke-linecap": "round",
                    "stroke-linejoin": "round",
                  },
                  [
                    h("circle", { cx: "11", cy: "11", r: "7" }),
                    h("path", { d: "M20 20l-3.65-3.65" }),
                  ],
                ),
                h("input", {
                  type: "search",
                  class: "yuejian-discover__input",
                  value: query.value,
                  maxlength: SEARCH_MAX_LENGTH,
                  placeholder: "搜索书名或作者，1—100 字",
                  "aria-label": "搜索电子书关键词",
                  "aria-expanded": showDropdown ? "true" : "false",
                  autocomplete: "off",
                  onInput: handleInput,
                  onKeyup: (event: KeyboardEvent) => {
                    if (event.key === "Enter") {
                      triggerImmediateSearch();
                    }
                  },
                }),
                query.value.length > 0
                  ? h(
                      "button",
                      {
                        type: "button",
                        class: "yuejian-discover__clear",
                        "aria-label": "清空关键词",
                        title: "清空关键词",
                        onClick: () => {
                          query.value = "";
                          resetSearch();
                        },
                      },
                      "✕",
                    )
                  : null,
              ]),
              h(
                "button",
                {
                  type: "button",
                  class: "yuejian-feature__button is-primary",
                  onClick: triggerImmediateSearch,
                },
                "搜索",
              ),
              h(
                "button",
                {
                  type: "button",
                  class: "yuejian-feature__button",
                  onClick: () => void loadRecommendations(false),
                },
                "刷新推荐",
              ),
            ]),
            showDropdown
              ? h(
                  "div",
                  {
                    class: "yuejian-discover__dropdown yuejian-feature__search-dropdown is-open",
                    role: "region",
                    "aria-label": "搜索结果",
                  },
                  [
                    h("div", { class: "yuejian-discover__dropdown-header" }, [
                      h("h4", { class: "yuejian-discover__dropdown-title" }, [dropdownTitle]),
                      h("div", { class: "yuejian-discover__dropdown-meta" }, [
                        h("span", {}, [
                          "按 ",
                          h("kbd", { class: "yuejian-discover__kbd" }, "ESC"),
                          " 或点击外部关闭",
                        ]),
                        h(
                          "button",
                          {
                            type: "button",
                            class: "yuejian-feature__button yuejian-discover__btn-sm",
                            onClick: () => {
                              dropdownOpen.value = false;
                            },
                          },
                          "收起 ✕",
                        ),
                      ]),
                    ]),
                    renderLoadState(search.state.value, {
                      empty: "没有匹配的电子书",
                      emptyDescription: "换个关键词试试。",
                      rows: 3,
                      onRetry: () => void runSearch(false),
                      render: searchNode,
                    }),
                  ],
                )
              : null,
          ],
        ),
        h("section", { class: "yuejian-discover__rec", "aria-label": "为你推荐" }, [
          h("div", { class: "yuejian-discover__rec-header" }, [
            h("h3", { class: "yuejian-discover__rec-title" }, "为你推荐"),
            h("span", { class: "yuejian-discover__chip" }, recCountText),
          ]),
          renderLoadState(recommendations.state.value, {
            empty: "暂无推荐",
            emptyDescription: "暂时没有可推荐的书目。可以先在上方搜索框找书，或点击「刷新推荐」再试一次。",
            rows: 4,
            onRetry: () => void loadRecommendations(false),
            render: recommendationsNode,
          }),
        ]),
      ]);
    };
  },
});
