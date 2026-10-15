// 页面 3/6：划线与想法（主人，Branch B08 / T09）——也是「发布摘录 / 撤回」的交互中心。
//
// 调用点（全部 O 组，P 组只用于**核对访客可见性**）：
// - `GET O/notebooks`（docs/openapi.yaml:434-463）笔记本列表（含书架外）；
// - `GET O/entries/{entryId}`（:314-345）开书详情；
// - `GET O/entries/{entryId}/annotations`（:392-432）划线/想法（kind 缺省 HIGHLIGHT，BOOKMARK 只回计数）；
// - `POST O/sync-runs` + `GET O/sync-runs/{runId}`（:217-262 / :673-706）单条目同步；
// - 发布/撤回经 `features/publication.ts`（预览 → 首次发布 / 条件更新 → 撤回）；
// - `GET P/annotations`（:1324-1351）只用来判断「访客此刻是否真的能看到这条摘录」。
//
// 顺序要求（有实现依据）：ANNOTATION 的父书发布必须已存在且可见，否则 409 `PUBLICATION_BLOCKED`
// （`publication/PublicationService.java:269-295`）——因此每本书先给「发布本书」再给「发布摘录」。

import { defineComponent, h, shallowRef, ref, type PropType, type VNodeChild } from "vue";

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
  PublicationKind,
  PublicationOptions,
  PublicationOwnerItem,
} from "../../shared/contract";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../../shared/http";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import {
  loadPublicAnnotationIds,
  loadPublicationIndex,
  publicationErrorHint,
  publicationKey,
  publicationStatusLabel,
  publishSource,
  withdrawPublished,
} from "./publication";
import { NoteEditor, renderOwnerOnly } from "./note-editor";
import { createSyncRunner } from "./sync-run";

const PAGE_SIZE = 50;

const KIND_LABELS: Record<"HIGHLIGHT" | "THOUGHT" | "BOOKMARK", string> = {
  HIGHLIGHT: "划线",
  THOUGHT: "想法",
  BOOKMARK: "书签（仅计数）",
};

function badge(text: string, tone: "ok" | "warn" | "muted"): VNodeChild {
  return h("span", { class: `yuejian-feature__badge is-${tone}` }, text);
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
    const kind = shallowRef<"HIGHLIGHT" | "THOUGHT" | "BOOKMARK">("HIGHLIGHT");
    const selected = shallowRef<{ entryId: string; title: string } | null>(null);
    const detail = createLoader<EntryDetailData>(sequencer, () => false);

    const notebooks = createLoader<{
      items: { entryId: string; title: string; author: string; highlightCount: number | null; thoughtCount: number | null }[];
      page: number;
      size: number;
      total: number;
    }>(sequencer, (data) => data.items.length === 0);

    const annotations = createLoader<{
      items: AnnotationItem[];
      state: string;
      remoteTotal: number | null;
      completeness: string | null;
      page: number;
      size: number;
      total: number;
    }>(sequencer, (data) => data.items.length === 0);

    const publications = shallowRef<Map<string, PublicationOwnerItem>>(new Map());
    const publicAnnotationIds = shallowRef<Set<string>>(new Set());
    const actionBusy = ref(false);
    const actionMessage = ref("");
    const actionError = ref("");
    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;

    const loadNotebooks = async () => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      await notebooks.load(`notebooks:${appliedQuery.value}`, async (token) => {
        const { data } = await listNotebooks(
          { page: 1, size: PAGE_SIZE, q: appliedQuery.value || undefined },
          owner,
          token,
        );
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

    const loadAnnotations = async () => {
      const owner = props.owner;
      const book = selected.value;
      if (!owner || !book) {
        return;
      }
      await detail.load(`entry:${book.entryId}`, async (token) => {
        const { data } = await getEntry(book.entryId, owner, token);
        return data;
      });
      await annotations.load(`annotations:${book.entryId}:${kind.value}`, async (token) => {
        const { data } = await listEntryAnnotations(
          book.entryId,
          { kind: kind.value, page: 1, size: 100 },
          owner,
          token,
        );
        return {
          items: data.items,
          state: data.state,
          remoteTotal: data.remoteTotal ?? null,
          completeness: data.completeness ?? null,
          page: data.page,
          size: data.size,
          total: data.total,
        };
      });
    };

    /** 重新读取「主人发布状态」与「访客此刻可见的摘录」，用于核对两端一致。 */
    const refreshPublications = async () => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      const key = "publications";
      const token = sequencer.begin(key);
      try {
        const index = await loadPublicationIndex(owner, undefined, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        const visible = await loadPublicAnnotationIds(token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        publications.value = index;
        publicAnnotationIds.value = visible;
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        actionError.value = isYuejianApiError(error)
          ? `发布状态读取失败：${error.message}（${error.code}）`
          : "发布状态读取失败，请稍后重试。";
      }
    };

    const selectBook = (book: { entryId: string; title: string }) => {
      selected.value = book;
      actionMessage.value = "";
      actionError.value = "";
      void loadAnnotations();
    };

    const runAction = async (
      kindOfAction: PublicationKind,
      sourceRef: string,
      options: PublicationOptions,
      label: string,
    ) => {
      const owner = props.owner;
      if (!owner || actionBusy.value) {
        return;
      }
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = `publish:${kindOfAction}:${sourceRef}`;
      const token = sequencer.begin(key);
      try {
        const existing = publications.value.get(publicationKey(kindOfAction, sourceRef));
        const outcome = await publishSource(
          kindOfAction,
          sourceRef,
          options,
          owner,
          existing,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        actionMessage.value = `${label}：${outcome.action === "create" ? "首次发布" : "条件更新"}成功，publicationId=${outcome.receipt.publicationId}，版本 ${outcome.receipt.revision}，状态 ${outcome.receipt.status}。提示：${outcome.warning}`;
        await refreshPublications();
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        if (isYuejianApiError(error)) {
          const hint = publicationErrorHint(error.code);
          actionError.value = `${label}失败：${error.message}（${error.code}）${hint ? ` ${hint}` : ""}`;
        } else {
          actionError.value = `${label}失败，请稍后重试。`;
        }
        await refreshPublications();
      } finally {
        actionBusy.value = false;
      }
    };

    const runWithdraw = async (publicationId: string, revision: string, label: string) => {
      const owner = props.owner;
      if (!owner || actionBusy.value) {
        return;
      }
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = `withdraw:${publicationId}`;
      const token = sequencer.begin(key);
      try {
        // 撤回前先取一次最新版本，避免用过时 revision 触发 409（不是自动重试：只有一次显式读取）。
        const index = await loadPublicationIndex(owner, undefined, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        const current = Array.from(index.values()).find(
          (item) => item.publicationId === publicationId,
        );
        // 用刚读到的最新版本撤回；服务端仍会校验 If-Match，不符会回 409（交用户决定，不自动重试）。
        await withdrawPublished(publicationId, current?.revision ?? revision, owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        actionMessage.value = `${label}已撤回：访客不再可见（记录保留，状态 WITHDRAWN）。`;
        await refreshPublications();
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        if (isYuejianApiError(error)) {
          const hint = publicationErrorHint(error.code);
          actionError.value = `${label}撤回失败：${error.message}（${error.code}）${hint ? ` ${hint}` : ""}`;
        } else {
          actionError.value = `${label}撤回失败，请稍后重试。`;
        }
      } finally {
        actionBusy.value = false;
      }
    };

    const runSyncBook = async () => {
      const book = selected.value;
      if (!sync || !book) {
        return;
      }
      await sync.start("BOOK", book.entryId);
      await loadAnnotations();
    };

    void loadNotebooks();
    void refreshPublications();

    return () => {
      const owner = props.owner;
      if (!owner) {
        return renderOwnerOnly();
      }
      const book = selected.value;

      const bookPublication = book
        ? publications.value.get(publicationKey("BOOK", book.entryId))
        : undefined;

      const renderAnnotation = (item: AnnotationItem) => {
        const publication = publications.value.get(publicationKey("ANNOTATION", item.annotationId));
        const visible = publication ? publicAnnotationIds.value.has(publication.publicationId) : false;
        const actions: VNodeChild[] = [];
        if (publication) {
          actions.push(
            badge(publicationStatusLabel(publication.status), publication.status === "PUBLISHED" ? "ok" : "warn"),
          );
          actions.push(
            badge(
              publication.status === "PUBLISHED" && visible ? "访客可见" : "访客不可见",
              publication.status === "PUBLISHED" && visible ? "ok" : "muted",
            ),
          );
          actions.push(
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                disabled: actionBusy.value,
                onClick: () =>
                  void runAction("ANNOTATION", item.annotationId, {}, "重新发布摘录"),
              },
              "更新发布",
            ),
          );
          if (publication.status !== "WITHDRAWN") {
            actions.push(
              h(
                "button",
                {
                  type: "button",
                  class: "yuejian-feature__button is-danger",
                  disabled: actionBusy.value,
                  onClick: () =>
                    void runWithdraw(publication.publicationId, publication.revision, "摘录"),
                },
                "撤回",
              ),
            );
          }
        } else {
          actions.push(
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button is-primary",
                disabled: actionBusy.value,
                onClick: () => void runAction("ANNOTATION", item.annotationId, {}, "发布摘录"),
              },
              "发布摘录",
            ),
          );
        }

        return h("li", { key: item.annotationId, class: "yuejian-feature__annotation" }, [
          h("p", { class: "yuejian-feature__annotation-text" }, item.text ?? "（无正文）"),
          item.abstractText
            ? h("p", { class: "yuejian-feature__annotation-abstract" }, item.abstractText)
            : null,
          h("p", { class: "yuejian-feature__list-meta" }, [
            KIND_LABELS[item.kind],
            item.chapterTitle ?? "",
            item.createdAt ?? "",
            item.annotationId.slice(0, 12) + "…",
          ]
            .filter(Boolean)
            .join(" · ")),
          h("div", { class: "yuejian-feature__actions" }, actions),
        ]);
      };

      const renderBooks = renderLoadState(notebooks.state.value, {
        empty: appliedQuery.value ? "没有匹配的书" : "还没有任何划线与想法",
        emptyDescription: appliedQuery.value
          ? "换个关键词试试。"
          : "先在书架页执行「同步书架」，或在某本书上执行「同步本书」。",
        rows: 4,
        onRetry: () => void loadNotebooks(),
        render: (data) =>
          h("div", { class: "yuejian-feature__list" }, [
            ...data.items.map((item) =>
              h(
                "button",
                {
                  key: item.entryId,
                  type: "button",
                  class: [
                    "yuejian-feature__list-item",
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
            h("span", { class: "yuejian-feature__hint" }, pageSummary(data.page, data.size, data.total)),
          ]),
      });

      const renderDetail = () => {
        if (!book) {
          return h(StatePanel, {
            variant: "info",
            title: "选择左侧一本书",
            description: "先发布本书，再发布它的摘录（父书不可见时发布摘录会被 409 拒绝）。",
          });
        }
        const bookActions: VNodeChild[] = [];
        bookActions.push(
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              disabled: actionBusy.value,
              onClick: () => void runAction("BOOK", book.entryId, { includeProgress: true }, "发布本书"),
            },
            bookPublication ? "更新发布本书" : "发布本书",
          ),
        );
        if (bookPublication && bookPublication.status !== "WITHDRAWN") {
          bookActions.push(
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button is-danger",
                disabled: actionBusy.value,
                onClick: () =>
                  void runWithdraw(bookPublication.publicationId, bookPublication.revision, "本书"),
              },
              "撤回本书",
            ),
          );
        }
        if (sync) {
          bookActions.push(
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                disabled: sync.busy.value,
                onClick: () => void runSyncBook(),
              },
              sync.busy.value ? "同步中…" : "同步本书",
            ),
          );
        }
        if (bookPublication) {
          bookActions.push(
            badge(publicationStatusLabel(bookPublication.status), bookPublication.status === "PUBLISHED" ? "ok" : "warn"),
          );
        }

        return h("div", {}, [
          h("div", { class: "yuejian-feature__actions" }, bookActions),
          renderLoadState(detail.state.value, {
            empty: "条目不存在",
            onRetry: () => void loadAnnotations(),
            render: (data) =>
              h("div", {}, [
                h(
                  "p",
                  { class: "yuejian-feature__hint" },
                  `能力：${Object.entries(data.capabilities)
                    .filter(([, enabled]) => enabled === true)
                    .map(([name]) => name)
                    .join("、") || "—"}`,
                ),
              ]),
          }),
          h("div", { class: "yuejian-feature__toolbar" }, [
            h(
              "button",
              { type: "button", class: "yuejian-feature__button", onClick: () => void loadAnnotations() },
              "刷新笔记",
            ),
          ]),
          renderLoadState(annotations.state.value, {
            empty: `这本书没有${KIND_LABELS[kind.value]}`,
            emptyDescription: "先在书架页同步，或用上方的「同步本书」按需拉取远端笔记。",
            rows: 4,
            onRetry: () => void loadAnnotations(),
            render: (data) =>
              h("div", {}, [
                h(
                  "p",
                  { class: "yuejian-feature__hint" },
                  `本地 ${data.total} 条 · 远端计数 ${data.remoteTotal ?? "未知"} · 完整性 ${data.completeness ?? "未知"} · 状态 ${data.state}`,
                ),
                h("ul", { class: "yuejian-feature__annotations" }, data.items.map(renderAnnotation)),
              ]),
          }),
          h(NoteEditor, { entryId: book.entryId, owner, bookTitle: book.title }),
        ]);
      };

      return h("div", { class: "yuejian-feature" }, [
        h("div", { class: "yuejian-feature__toolbar" }, [
          h("label", { class: "yuejian-feature__field is-inline" }, [
            h("span", {}, "筛选"),
            h("select", {
              value: kind.value,
              onChange: (event: Event) => {
                kind.value = (event.target as HTMLSelectElement).value as
                  | "HIGHLIGHT"
                  | "THOUGHT"
                  | "BOOKMARK";
                void loadAnnotations();
              },
            }, [
              h("option", { value: "HIGHLIGHT" }, KIND_LABELS.HIGHLIGHT),
              h("option", { value: "THOUGHT" }, KIND_LABELS.THOUGHT),
              h("option", { value: "BOOKMARK" }, KIND_LABELS.BOOKMARK),
            ]),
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
                  void loadNotebooks();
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
                void loadNotebooks();
              },
            },
            "查询",
          ),
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              onClick: () => void refreshPublications(),
            },
            "刷新发布状态",
          ),
        ]),
        actionError.value
          ? h("div", { class: "yuejian-feature__notice is-error", role: "alert" }, actionError.value)
          : null,
        actionMessage.value
          ? h("div", { class: "yuejian-feature__notice is-ok", role: "status" }, actionMessage.value)
          : null,
        h("div", { class: "yuejian-feature__split" }, [
          h("div", { class: "yuejian-feature__split-main" }, [renderBooks]),
          h("div", { class: "yuejian-feature__split-side" }, [renderDetail()]),
        ]),
      ]);
    };
  },
});
