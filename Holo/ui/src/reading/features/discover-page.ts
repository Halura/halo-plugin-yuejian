// 页面 6/6：发现（主人，Branch B08 / T09）。
//
// 调用点（全部 O 组）：
// - `GET O/recommendations`（docs/openapi.yaml:543-576）个性化推荐；
// - `GET O/search?q=`（:503-541）电子书搜索（q 必填 1—100 字，scope 固定 10）。
// 两者都用**服务端不透明 token** 翻页（`nextPageToken`，10 分钟过期；`complete=true` 表示到终点），
// 不是 page/size 分页——因此本页不做页码控件，只做「加载更多」。
// 主干的 `POST O/catalog-entries`（建立本地条目）本页不使用（T09 闭环不需要），故不封装调用。

import {
  defineComponent,
  h,
  ref,
  shallowRef,
  watch,
  type PropType,
  type VNodeChild,
} from "vue";

import { listRecommendations, searchBooks, type OwnerContext } from "../../shared/api";
import type { DiscoveryItem, DiscoveryPageData } from "../../shared/contract";
import { RequestSequencer } from "../../shared/http";
import { createLoader, renderLoadState } from "./loadable";
import { createSyncRunner, syncStateLabel } from "./sync-run";
import { renderOwnerOnly } from "./note-editor";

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
 * - 固定宽高比（3:4），object-fit: contain；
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
          class: "yuejian-feature__discover-cover",
          "aria-hidden": "true",
        },
        [
          showImage
            ? h("img", {
                class: "yuejian-feature__discover-cover-image",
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
                  class: "yuejian-feature__discover-cover-fallback",
                },
                "📖",
              ),
        ],
      );
    };
  },
});

export function renderItem(item: DiscoveryItem, actions: VNodeChild[]): VNodeChild {
  return h(
    "li",
    { key: item.bookId, class: "yuejian-feature__list-item yuejian-feature__discover-item" },
    [
      h(DiscoverCover, { coverUrl: item.coverUrl, title: item.title }),
      h("div", { class: "yuejian-feature__discover-content" }, [
        h("span", { class: "yuejian-feature__list-title" }, item.title),
        h(
          "span",
          { class: "yuejian-feature__list-meta" },
          [
            item.author ?? "",
            item.ratingPercent === null || item.ratingPercent === undefined
              ? "评分未知"
              : `推荐值 ${item.ratingPercent}%`,
            item.inShelf ? "已在书架" : "未在书架",
            item.entryId ? `条目 ${item.entryId.slice(0, 10)}…` : "未建条目",
          ]
            .filter(Boolean)
            .join(" · "),
        ),
        item.inShelf && item.entryId
          ? h("div", { class: "yuejian-feature__actions" }, actions)
          : null,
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
    const syncedEntryId = shallowRef<string | null>(null);
    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;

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
      const q = query.value.trim();
      if (!current || q.length === 0) {
        return;
      }
      const owner: OwnerContext = current;
      const previous = more && search.state.value.status === "ready"
        ? search.state.value.data
        : emptyPage();
      await search.load(more ? "search:more" : `search:${q}`, async (token) => {
        const { data } = await searchBooks(q, owner, previous.nextPageToken ?? undefined, token);
        return {
          items: [...previous.items, ...data.items],
          nextPageToken: data.nextPageToken ?? null,
          complete: data.complete,
        };
      });
    };

    const runSync = async (entryId: string) => {
      if (!sync) {
        return;
      }
      syncedEntryId.value = entryId;
      await sync.start("BOOK", entryId);
    };

    const syncRow = (item: DiscoveryItem): VNodeChild[] => {
      const actions: VNodeChild[] = [
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button",
            disabled: sync?.busy.value ?? true,
            onClick: () => item.entryId && void runSync(item.entryId),
          },
          "同步这本书",
        ),
      ];
      if (sync && syncedEntryId.value === item.entryId && sync.snapshot.value) {
        actions.push(
          h(
            "span",
            { class: "yuejian-feature__hint" },
            `作业 ${sync.snapshot.value.runId.slice(0, 8)}… ${syncStateLabel(sync.snapshot.value.state)}`,
          ),
        );
      }
      if (sync && syncedEntryId.value === item.entryId && sync.errorMessage.value) {
        actions.push(h("span", { class: "yuejian-feature__hint is-error" }, sync.errorMessage.value));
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
        h("div", {}, [
          h(
            "ul",
            { class: "yuejian-feature__list" },
            data.items.map((item) => renderItem(item, syncRow(item))),
          ),
          h("div", { class: "yuejian-feature__pager" }, [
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
            h(
              "span",
              { class: "yuejian-feature__hint" },
              data.complete ? "已到推荐列表终点" : "还有更多（token 10 分钟内有效）",
            ),
          ]),
        ]);

      const searchNode = (data: DiscoveryPageData) =>
        h("div", {}, [
          h(
            "ul",
            { class: "yuejian-feature__list" },
            data.items.map((item) => renderItem(item, syncRow(item))),
          ),
          h("div", { class: "yuejian-feature__pager" }, [
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                disabled: data.nextPageToken === null || data.nextPageToken === undefined,
                onClick: () => void runSearch(true),
              },
              "加载更多结果",
            ),
            h("span", { class: "yuejian-feature__hint" }, data.complete ? "已到终点" : "还有更多"),
          ]),
        ]);

      return h("div", { class: "yuejian-feature" }, [
        h("div", { class: "yuejian-feature__toolbar" }, [
          h("label", { class: "yuejian-feature__field is-inline" }, [
            h("span", {}, "搜索电子书"),
            h("input", {
              type: "search",
              value: query.value,
              placeholder: "1—100 字关键词",
              onInput: (event: Event) => {
                query.value = (event.target as HTMLInputElement).value;
              },
              onKeyup: (event: KeyboardEvent) => {
                if (event.key === "Enter") {
                  void runSearch(false);
                }
              },
            }),
          ]),
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button is-primary",
              onClick: () => void runSearch(false),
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
        h("h3", { class: "yuejian-feature__section-title" }, "为你推荐"),
        renderLoadState(recommendations.state.value, {
          empty: "暂无推荐",
          emptyDescription: "上游没有返回推荐内容（可能需要先配置凭据）。",
          rows: 4,
          onRetry: () => void loadRecommendations(false),
          render: recommendationsNode,
        }),
        h("h3", { class: "yuejian-feature__section-title" }, "搜索结果"),
        renderLoadState(search.state.value, {
          empty: "还没有搜索",
          emptyDescription: "输入关键词后回车或点「搜索」。",
          rows: 3,
          onRetry: () => void runSearch(false),
          render: searchNode,
        }),
      ]);
    };
  },
});
