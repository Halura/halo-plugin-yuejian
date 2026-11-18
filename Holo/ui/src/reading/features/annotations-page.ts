// 页面 3/6：划线与想法（主人，Branch B08 / T09；UX-04 改为纯查看页面）。
//
// 调用点（全部 O 组，只读查看 + 用户主动同步）：
// - `GET O/notebooks`（docs/openapi.yaml:434-463）笔记本列表（含书架外）；
// - `GET O/entries/{entryId}`（:314-345）开书详情；
// - `GET O/entries/{entryId}/annotations`（:392-432）划线/想法（kind 缺省 HIGHLIGHT，BOOKMARK 只回计数）；
// - `POST O/sync-runs` + `GET O/sync-runs/{runId}`（:217-262 / :673-706）单条目/书架主动同步。
//
// F06（缓存优先）：本页是**读本地缓存**的页面，进入时只发 GET，不自动出站同步。
// - 选书/kind/页码存在模块级内存里（同一页面会话内切标签后能恢复），**不写任何浏览器存储**；
//   正文与草稿永远不持久化（DEC 红线）。
// - 已有缓存永远先显示；「未缓存」只由服务端证据（远端计数 / 状态）判定，不在前端猜。
// - 只有用户点「抓取本书笔记」才提交 `POST O/sync-runs`，且 components 只含 ANNOTATIONS；
//   点「核查书架」才提交 `LIBRARY` 同步。
// - 切书/切 kind 走同一条「选择通道」key：旧请求被取消，写回前再复核 entryId+kind。

import {
  defineComponent,
  h,
  onUnmounted,
  ref,
  shallowRef,
  type PropType,
  type VNodeChild,
} from "vue";

import { StatePanel } from "../components/state-panel";
import {
  getEntry,
  listEntryAnnotations,
  listNotebooks,
  type OwnerContext,
} from "../../shared/api";
import type {
  AnnotationItem,
  EntryDetailData,
} from "../../shared/contract";
import {
  RequestAbortedError,
  RequestSequencer,
} from "../../shared/http";
import { formatChineseDateTime, formatUserErrorMessage } from "../../shared/format";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import { renderOwnerOnly } from "./note-editor";
import { createSyncRunner, syncStateLabel } from "./sync-run";

import "./annotations.css";

/** 笔记本列表每页条数（服务端 size 上限 100；50 足够，翻页可见后续）。 */
const NOTEBOOKS_PAGE_SIZE = 50;
/** 单书笔记每页条数（服务端 size 上限 100）。 */
const ANNOTATIONS_PAGE_SIZE = 50;

const KIND_LABELS: Record<"HIGHLIGHT" | "THOUGHT" | "BOOKMARK", string> = {
  HIGHLIGHT: "划线",
  THOUGHT: "想法",
  BOOKMARK: "书签（仅计数）",
};

type AnnotationKind = "HIGHLIGHT" | "THOUGHT" | "BOOKMARK";

/** 本页的「选择」：只有 ID/kind/页码这类**非内容**信息，可安全存在进程内。 */
interface Selection {
  entryId: string;
  title: string;
  kind: AnnotationKind;
  notebooksPage: number;
  annotationPage: number;
}

/**
 * 同一页面会话内的上次选择（模块级内存，不落 localStorage/sessionStorage）。
 *
 * 为什么需要：`panel.ts` 切标签时用 `key` 重建页面组件，局部 state 会丢。没有它，
 * 用户每次回到本页都要重新点一本书才能看到（F06 的用户感知）。
 */
let lastSelection: Selection | null = null;

/** 笔记本列表项（与 `GET O/notebooks` 的项目字段对齐；不发明字段）。 */
interface NotebookRow {
  entryId: string;
  title: string;
  author: string;
  highlightCount: number | null;
  thoughtCount: number | null;
}

export const AnnotationsPage = defineComponent({
  name: "YuejianAnnotationsPage",
  props: {
    owner: {
      type: Object as PropType<OwnerContext | null>,
      default: null,
    },
  },
  setup(props) {
    const sequencer = new RequestSequencer();
    const query = ref("");
    const appliedQuery = ref("");
    const kind = shallowRef<AnnotationKind>("HIGHLIGHT");
    const selected = shallowRef<{ entryId: string; title: string } | null>(null);
    const notebooksPage = ref(1);
    const annotationPage = ref(1);
    const restoreNotice = ref("");
    const detail = createLoader<EntryDetailData>(sequencer, () => false);

    const notebooks = createLoader<{
      items: NotebookRow[];
      page: number;
      size: number;
      total: number;
    }>(sequencer, (data) => data.items.length === 0);

    // 注意：`isEmpty` 恒 false——「0 条」不等于「页面空态」。
    // 空列表要连同「远端计数/完整性/状态」诊断一起渲染（F06：不得假空），
    // 而 `renderLoadState` 的 empty 分支不会渲染数据，所以这里必须走 ready 分支。
    const annotations = createLoader<{
      items: AnnotationItem[];
      kind: AnnotationKind;
      state: "FRESH" | "UNFETCHED";
      remoteTotal: number | null;
      completeness: string | null;
      page: number;
      size: number;
      total: number;
    }>(sequencer, () => false);

    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;

    const loadNotebooks = async (targetPage = notebooksPage.value) => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      await notebooks.load(`notebooks:${appliedQuery.value}:${targetPage}`, async (token) => {
        const { data } = await listNotebooks(
          { page: targetPage, size: NOTEBOOKS_PAGE_SIZE, q: appliedQuery.value || undefined },
          owner,
          token,
        );
        notebooksPage.value = data.page;
        return {
          items: data.items.map((item) => ({
            entryId: item.entryId,
            title: item.title,
            author: item.author ?? "",
            highlightCount: item.highlightCount ?? null,
            thoughtCount: item.thoughtCount ?? null,
          })),
          page: data.page,
          size: data.size,
          total: data.total,
        };
      });
    };

    /**
     * 读本地缓存。
     *
     * 这个 GET 只经 `AnnotationQueryService`（本地 CR，零出站）；
     * 匿名仍不可读（O 组 + OwnerGuard，本页只在 `props.owner` 存在时才能到这里）。
     */
    const loadAnnotations = async (targetPage = annotationPage.value) => {
      const owner = props.owner;
      const book = selected.value;
      if (!owner || !book) {
        return;
      }
      const entryId = book.entryId;
      const requestedKind = kind.value;
      // 同一个 key：切书/切 kind 都算同一「选择通道」的新一代请求，旧请求被取消。
      await detail.load("entry:selection", async (token) => {
        const { data } = await getEntry(entryId, owner, token);
        return data;
      });
      // 详情返回时选择可能已被改掉：此时不再发一份“旧书”请求（避免多余流量）。
      if (selected.value?.entryId !== entryId || kind.value !== requestedKind) {
        return;
      }
      await annotations.load("annotations:selection", async (token) => {
        const { data } = await listEntryAnnotations(
          entryId,
          { kind: requestedKind, page: targetPage, size: ANNOTATIONS_PAGE_SIZE },
          owner,
          token,
        );
        // 写入前复核（第二道防线）：选择已变则丢弃，不把 A 的响应写成 B 的内容。
        if (selected.value?.entryId !== entryId || kind.value !== requestedKind) {
          throw new RequestAbortedError();
        }
        annotationPage.value = data.page;
        return {
          items: data.items,
          kind: data.kind,
          state: data.state,
          remoteTotal: data.remoteTotal ?? null,
          completeness: data.completeness ?? null,
          page: data.page,
          size: data.size,
          total: data.total,
        };
      });
    };

    const rememberSelection = () => {
      const book = selected.value;
      if (!book) {
        return;
      }
      lastSelection = {
        entryId: book.entryId,
        title: book.title,
        kind: kind.value,
        notebooksPage: notebooksPage.value,
        annotationPage: annotationPage.value,
      };
    };

    const selectBook = (book: { entryId: string; title: string }) => {
      selected.value = book;
      annotationPage.value = 1;
      restoreNotice.value = "";
      rememberSelection();
      void loadAnnotations(1);
    };

    /**
     * 首次进入：先读本地笔记本列表，再恢复同一会话内的上次选书（若仍在当前页），
     * 最后直接读本地缓存。全程不发任何同步请求。
     */
    const boot = async () => {
      const wanted = lastSelection;
      await loadNotebooks(wanted?.notebooksPage ?? notebooksPage.value);
      if (!wanted) {
        return;
      }
      const state = notebooks.state.value;
      const stillThere =
        state.status === "ready" && state.data.items.some((item) => item.entryId === wanted.entryId);
      if (!stillThere) {
        // 非法/已不在列表的 ID：丢弃，不带着一个不存在的选择发请求。
        lastSelection = null;
        restoreNotice.value = "上次选择的书已不在当前列表，已回到未选书状态。";
        return;
      }
      kind.value = wanted.kind;
      annotationPage.value = wanted.annotationPage;
      selected.value = { entryId: wanted.entryId, title: wanted.title };
      await loadAnnotations(wanted.annotationPage);
    };

    /**
     * 只有用户主动点「核查书架」才提交 LIBRARY 作业（可能出站）。
     */
    const runLibraryCheck = async () => {
      if (!sync || sync.busy.value) {
        return;
      }
      await sync.start("LIBRARY");
      await loadNotebooks();
      if (selected.value) {
        await loadAnnotations();
      }
    };

    /**
     * 显式抓取「本书笔记」：只请求 ANNOTATIONS（不重抽 DETAIL/PROGRESS）。
     * 仅在用户点击时提交；完成后不论 SUCCEEDED/PARTIAL/FAILED 都重读本地缓存，
     * 上游失败时旧缓存保留（这里从不删除本地内容，也不从计数推断删除）。
     */
    const runSyncAnnotations = async () => {
      const book = selected.value;
      if (!sync || !book) {
        return;
      }
      await sync.start("BOOK", book.entryId, ["ANNOTATIONS"]);
      if (selected.value?.entryId !== book.entryId) {
        return; // 同步期间切了书：不为旧书写回结果
      }
      await loadAnnotations();
    };

    if (props.owner) {
      void boot();
    }

    onUnmounted(() => {
      sync?.stop();
      // 卸载时取消全部在途请求（含本地 GET 与同步轮询），不留悬挂写回。
      sequencer.cancelAll();
    });

    const renderAnnotation = (item: AnnotationItem, index: number): VNodeChild => {
      const isThought = item.kind === "THOUGHT";
      const kindClass = isThought ? "is-thought" : "is-highlight";
      const kindLabel = KIND_LABELS[item.kind];
      // UX-04：三重视觉区分只由 CSS 决定（标签/外框/底色），DOM 语义保持一致，
      // 旧的 yuejian-feature__annotation + is-highlight/is-thought 钩子继续保留供既有断言与样式复用。
      return h(
        "li",
        {
          key: item.annotationId,
          class: `yuejian-annotations__card yuejian-feature__annotation ${kindClass}`,
          style: `--item-idx:${index}`,
        },
        [
          h("div", { class: "yuejian-annotations__head" }, [
            h("span", { class: `yuejian-annotations__kind ${kindClass}` }, kindLabel),
            h(
              "span",
              { class: "yuejian-annotations__meta" },
              [item.chapterTitle ?? "", formatChineseDateTime(item.createdAt)]
                .filter(Boolean)
                .join(" · "),
            ),
          ]),
          h("p", { class: "yuejian-annotations__text" }, item.text ?? "（无正文）"),
          item.abstractText
            ? h("p", { class: "yuejian-annotations__abstract" }, item.abstractText)
            : null,
        ],
      );
    };

    const renderPager = (params: {
      page: number;
      size: number;
      total: number;
      onGo: (page: number) => void;
      label: string;
    }) => {
      const totalPages = Math.max(1, Math.ceil(params.total / Math.max(1, params.size)));
      return h("div", { class: "yuejian-feature__pager" }, [
        h("span", {}, `${params.label} ${pageSummary(params.page, params.size, params.total)}`),
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button",
            disabled: params.page <= 1,
            onClick: () => params.onGo(Math.max(1, params.page - 1)),
          },
          "上一页",
        ),
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button",
            disabled: params.page >= totalPages,
            onClick: () => params.onGo(Math.min(totalPages, params.page + 1)),
          },
          "下一页",
        ),
      ]);
    };

    const renderBooks = (): VNodeChild =>
      renderLoadState(notebooks.state.value, {
        empty: appliedQuery.value ? "没有匹配的书" : "还没有任何划线与想法",
        emptyDescription: appliedQuery.value
          ? "换个关键词试试。"
          : "先在书架页执行「同步书架」，或在某本书上执行「抓取本书笔记」。",
        rows: 4,
        onRetry: () => void loadNotebooks(),
        render: (data) =>
          h("div", { class: "yuejian-annotations__books" }, [
            h(
              "div",
              { class: "yuejian-feature__list" },
              data.items.map((item) =>
                h(
                  "button",
                  {
                    key: item.entryId,
                    type: "button",
                    class: [
                      "yuejian-feature__list-item",
                      "yuejian-annotations__book",
                      { "is-active": selected.value?.entryId === item.entryId },
                    ],
                    onClick: () => selectBook({ entryId: item.entryId, title: item.title }),
                  },
                  [
                    h("span", { class: "yuejian-feature__list-title" }, item.title),
                    h(
                      "span",
                      { class: "yuejian-feature__list-meta" },
                      `划线 ${item.highlightCount ?? "未知"} · 想法 ${item.thoughtCount ?? "未知"}`,
                    ),
                  ],
                ),
              ),
            ),
            renderPager({
              page: data.page,
              size: data.size,
              total: data.total,
              label: "笔记本",
              onGo: (target) => void loadNotebooks(target),
            }),
          ]),
      });

    /** 把契约状态码翻成读者能看懂的中文（不直出 FRESH/UNFETCHED/COMPLETE 等内部取值）。 */
    const stateText = (value: "FRESH" | "UNFETCHED"): string =>
      value === "UNFETCHED" ? "尚未缓存" : "已同步";
    const completenessText = (value: string | null): string =>
      value === "COMPLETE" ? "完整" : value === "PARTIAL" ? "部分" : "未知";

    const renderAnnotationsPanel = (): VNodeChild => {
      const current = annotations.state.value;
      return renderLoadState(current, {
        empty: `这本书没有${KIND_LABELS[kind.value]}`,
        onRetry: () => void loadAnnotations(),
        render: (data) => {
          const knownRemote = typeof data.remoteTotal === "number" ? data.remoteTotal : null;
          const diagnostic = h(
            "p",
            { class: "yuejian-annotations__diagnostic" },
            `本地 ${data.total} 条 · 远端已知 ${knownRemote === null ? "未知" : `${knownRemote} 条`} · 同步状态：${stateText(data.state)} · 完整性：${completenessText(data.completeness)}`,
          );
          if (data.items.length === 0) {
            const unfetched = data.state === "UNFETCHED";
            const title = unfetched
              ? knownRemote !== null && knownRemote > 0
                ? `尚未缓存${KIND_LABELS[kind.value]}（远端已知 ${knownRemote} 条）`
                : `尚未缓存${KIND_LABELS[kind.value]}`
              : `这本书没有${KIND_LABELS[kind.value]}`;
            const description = unfetched
              ? "本地只有缓存；点上方「抓取本书笔记」同步一次即可（不会自动同步）。"
              : "远端计数为 0，本地也没有缓存——这本书确实没有该类内容。";
            return h("div", { class: "yuejian-annotations__books" }, [
              h(StatePanel, { variant: "empty", title, description }),
              diagnostic,
              knownRemote !== null && data.total < knownRemote
                ? h(
                    "p",
                    { class: "yuejian-feature__hint" },
                    `不完整：本地 ${data.total} 条 / 远端 ${knownRemote} 条。`,
                  )
                : null,
            ]);
          }
          return h("div", { class: "yuejian-annotations__books" }, [
            diagnostic,
            h("ul", { class: "yuejian-annotations__items" }, data.items.map(renderAnnotation)),
            renderPager({
              page: data.page,
              size: data.size,
              total: data.total,
              label: KIND_LABELS[kind.value],
              onGo: (target) => void loadAnnotations(target),
            }),
          ]);
        },
      });
    };

    const renderDetail = (): VNodeChild => {
      const book = selected.value;
      if (!book) {
        return h(StatePanel, {
          variant: "info",
          title: "选择左侧一本书",
          description: "从左侧选择一本书，查看已同步的划线与想法。",
        });
      }

      return h("div", { class: "yuejian-annotations__books" }, [
        renderLoadState(detail.state.value, {
          empty: "条目不存在",
          onRetry: () => void loadAnnotations(),
          render: () => h("div", {}),
        }),
        renderAnnotationsPanel(),
      ]);
    };

    return () => {
      const owner = props.owner;
      if (!owner) {
        return renderOwnerOnly();
      }
      const book = selected.value;
      const syncSnapshot = sync?.snapshot.value ?? null;
      const syncFailed =
        syncSnapshot !== null &&
        (syncSnapshot.state === "FAILED" || syncSnapshot.state === "PARTIAL");

      return h("div", { class: "yuejian-annotations" }, [
        h("div", { class: "yuejian-feature__toolbar" }, [
          h("label", { class: "yuejian-feature__field is-inline" }, [
            h("span", {}, "筛选"),
            h(
              "select",
              {
                value: kind.value,
                onChange: (event: Event) => {
                  kind.value = (event.target as HTMLSelectElement).value as AnnotationKind;
                  annotationPage.value = 1;
                  rememberSelection();
                  void loadAnnotations(1);
                },
              },
              [
                h("option", { value: "HIGHLIGHT" }, KIND_LABELS.HIGHLIGHT),
                h("option", { value: "THOUGHT" }, KIND_LABELS.THOUGHT),
                h("option", { value: "BOOKMARK" }, KIND_LABELS.BOOKMARK),
              ],
            ),
          ]),
          h("label", { class: "yuejian-feature__field is-inline" }, [
            h("span", {}, "找书"),
            h("input", {
              type: "search",
              value: query.value,
              onInput: (event: Event) => {
                query.value = (event.target as HTMLInputElement).value;
              },
              onKeyup: (event: KeyboardEvent) => {
                if (event.key === "Enter") {
                  appliedQuery.value = query.value.trim();
                  void loadNotebooks(1);
                }
              },
            }),
          ]),
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              onClick: () => {
                appliedQuery.value = query.value.trim();
                void loadNotebooks(1);
              },
            },
            "查询",
          ),
          sync
            ? h(
                "button",
                {
                  type: "button",
                  class: "yuejian-feature__button",
                  disabled: sync.busy.value,
                  onClick: () => void runLibraryCheck(),
                },
                sync.busy.value ? "核查中…" : "核查书架",
              )
            : null,
        ]),
        restoreNotice.value
          ? h("div", { class: "yuejian-notice", role: "status" }, restoreNotice.value)
          : null,
        syncSnapshot
          ? h(
              "p",
              { class: syncFailed ? "yuejian-feature__hint is-error" : "yuejian-feature__hint" },
              `最近一次同步：${syncStateLabel(syncSnapshot.state)}${syncSnapshot.timedOut ? "（仍在运行，可稍后刷新）" : ""}`,
            )
          : null,
        sync?.errorMessage.value
          ? h(
              "div",
              { class: "yuejian-notice is-error", role: "alert" },
              formatUserErrorMessage(sync.errorMessage.value, undefined, "同步提交失败，请稍后重试。"),
            )
          : null,
        syncFailed && syncSnapshot?.message
          ? h(
              "div",
              { class: "yuejian-notice is-error", role: "status" },
              `上游同步未完全成功：${formatUserErrorMessage(syncSnapshot.message, undefined, "请稍后重试").replace(/。+$/, "")}。本地缓存已保留，可稍后重试。`,
            )
          : null,
        h("div", { class: "yuejian-feature__split" }, [
          h("div", { class: "yuejian-feature__split-main" }, [
            h(
              "section",
              { class: "yuejian-annotations__panel", "aria-label": "笔记书目" },
              [
                h("div", { class: "yuejian-annotations__panel-head" }, [
                  h("h2", { class: "yuejian-annotations__panel-title" }, "笔记书目"),
                ]),
                renderBooks(),
              ],
            ),
          ]),
          h("div", { class: "yuejian-feature__split-side" }, [
            h(
              "section",
              { class: "yuejian-annotations__panel", "aria-label": "划线与想法" },
              [
                h("div", { class: "yuejian-annotations__panel-head" }, [
                  h(
                    "h2",
                    { class: "yuejian-annotations__panel-title" },
                    book ? book.title : "划线与想法",
                  ),
                  book
                    ? h("div", { class: "yuejian-annotations__panel-actions" }, [
                        sync
                          ? h(
                              "button",
                              {
                                type: "button",
                                class: "yuejian-feature__button",
                                disabled: sync.busy.value,
                                onClick: () => void runSyncAnnotations(),
                              },
                              sync.busy.value ? "抓取中…" : "抓取本书笔记",
                            )
                          : null,
                        h(
                          "button",
                          {
                            type: "button",
                            class: "yuejian-feature__button",
                            onClick: () => void loadAnnotations(),
                          },
                          "刷新笔记",
                        ),
                      ])
                    : null,
                ]),
                renderDetail(),
              ],
            ),
          ]),
        ]),
      ]);
    };
  },
});
