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
// F06（缓存优先）：本页是**读本地缓存**的页面，进入时只发 GET，不自动出站同步。
// - 选书/kind/页码存在模块级内存里（同一页面会话内切标签后能恢复），**不写任何浏览器存储**；
//   正文与草稿永远不持久化（DEC 红线）。
// - 已有缓存永远先显示；「未缓存」只由服务端证据（远端计数 / 状态）判定，不在前端猜。
// - 只有用户点「抓取本书笔记」才提交 `POST O/sync-runs`，且 components 只含 ANNOTATIONS。
// - 切书/切 kind 走同一条「选择通道」key：旧请求被取消，写回前再复核 entryId+kind。
//
// 顺序要求（有实现依据）：ANNOTATION 的父书发布必须已存在且可见，否则 409 `PUBLICATION_BLOCKED`
// （`publication/PublicationService.java:269-295`）——因此每本书先给「发布本书」再给「发布摘录」。

import { defineComponent, h, onUnmounted, ref, shallowRef, type PropType, type VNodeChild } from "vue";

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
import {
  RequestAbortedError,
  RequestSequencer,
  isRequestAbortedError,
  isYuejianApiError,
} from "../../shared/http";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import {
  BOOK_PROGRESS_PUBLIC_FIELDS,
  commitPublish,
  describePublicSnapshot,
  loadPublicAnnotationIds,
  loadPublicationIndex,
  previewSource,
  publicationErrorHint,
  publicationKey,
  publicationStatusLabel,
  withdrawPublished,
} from "./publication";
import type { PublicationPreview } from "../../shared/contract";
import { NoteEditor, renderOwnerOnly } from "./note-editor";
import { createSyncRunner, describeSync } from "./sync-run";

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

    const publications = shallowRef<Map<string, PublicationOwnerItem>>(new Map());
    const publicAnnotationIds = shallowRef<Set<string>>(new Set());
    const actionBusy = ref(false);
    const actionMessage = ref("");
    const actionError = ref("");
    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;

    /** 待确认的发布动作（预览结果）：null = 没有待确认动作。F01：必须先预览、再由用户分别确认。 */
    const pending = ref<{
      kind: PublicationKind;
      sourceRef: string;
      label: string;
      includeProgress: boolean;
      options: PublicationOptions;
      preview: PublicationPreview;
    } | null>(null);
    const previewBusy = ref(false);
    /** 最近一次尝试的动作，供「操作区 → 重新预览」使用（SOURCE_CHANGED 后必须重预览）。 */
    const lastAttempt = ref<{
      kind: PublicationKind;
      sourceRef: string;
      label: string;
      includeProgress: boolean;
    } | null>(null);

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
     * 这个 GET 只经 `AnnotationQueryService`（本地 CR，零出站），不依赖发布门禁或父书可见性；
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
      actionMessage.value = "";
      actionError.value = "";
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

    const optionsOf = (
      kindOfAction: PublicationKind,
      includeProgress: boolean,
    ): PublicationOptions => (kindOfAction === "BOOK" ? { includeProgress } : {});

    const describeActionError = (label: string, error: unknown) => {
      if (isYuejianApiError(error)) {
        const hint = publicationErrorHint(error.code);
        actionError.value = `${label}失败：${error.message}（${error.code}）${hint ? ` ${hint}` : ""}`;
      } else {
        actionError.value = `${label}失败，请稍后重试。`;
      }
    };

    /**
     * 第一步：预览（不落盘）。F01 要求“先看清将公开什么，再由用户分别确认”；
     * 预览失败时展示服务端给出的**具体**阻断原因，并给出通用操作区。
     */
    const beginPublish = async (
      kindOfAction: PublicationKind,
      sourceRef: string,
      label: string,
      includeProgress = false,
    ) => {
      const owner = props.owner;
      if (!owner || previewBusy.value) {
        return;
      }
      lastAttempt.value = { kind: kindOfAction, sourceRef, label, includeProgress };
      previewBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = `preview:${kindOfAction}:${sourceRef}`;
      const token = sequencer.begin(key);
      try {
        const preview = await previewSource(
          kindOfAction,
          sourceRef,
          optionsOf(kindOfAction, includeProgress),
          owner,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        pending.value = {
          kind: kindOfAction,
          sourceRef,
          label,
          includeProgress,
          options: optionsOf(kindOfAction, includeProgress),
          preview,
        };
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        pending.value = null;
        describeActionError(`${label}（预览）`, error);
      } finally {
        previewBusy.value = false;
      }
    };

    /** 勾选/取消“公开阅读进度”：sourceHash 含这两个字段，必须重新预览，不能沿用旧快照。 */
    const toggleIncludeProgress = async (checked: boolean) => {
      const item = pending.value;
      if (!item || item.kind !== "BOOK" || item.includeProgress === checked) {
        return;
      }
      await beginPublish("BOOK", item.sourceRef, item.label, checked);
    };

    /** 第二步：用户点「确认发布」才真正提交；409 / SOURCE_CHANGED 交用户再次确认，不自动覆盖。 */
    const confirmPending = async () => {
      const owner = props.owner;
      const item = pending.value;
      if (!owner || !item || actionBusy.value) {
        return;
      }
      lastAttempt.value = {
        kind: item.kind,
        sourceRef: item.sourceRef,
        label: item.label,
        includeProgress: item.includeProgress,
      };
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = `publish:${item.kind}:${item.sourceRef}`;
      const token = sequencer.begin(key);
      try {
        const existing = publications.value.get(publicationKey(item.kind, item.sourceRef));
        const outcome = await commitPublish(
          item.kind,
          item.sourceRef,
          item.options,
          item.preview,
          owner,
          existing,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        pending.value = null;
        actionMessage.value = `${item.label}：${outcome.action === "create" ? "首次发布" : "条件更新"}成功，publicationId=${outcome.receipt.publicationId}，版本 ${outcome.receipt.revision}，状态 ${outcome.receipt.status}。提示：${outcome.warning}`;
        await refreshPublications();
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        describeActionError(item.label, error);
        await refreshPublications();
      } finally {
        actionBusy.value = false;
      }
    };

    const cancelPending = () => {
      pending.value = null;
      actionError.value = "";
    };

    /**
     * 通用操作区：只有用户主动点「核查书架」才提交 LIBRARY 作业（可能出站）。
     * 单书同步不会打开完整书架门禁，所以启动关闸/核查过期必须靠这一步恢复。
     */
    const runLibraryCheck = async () => {
      if (!sync || sync.busy.value) {
        return;
      }
      actionMessage.value = "";
      actionError.value = "";
      await sync.start("LIBRARY");
      await loadNotebooks();
      await refreshPublications();
    };

    /** 操作区 → 重新预览（SOURCE_CHANGED / 核查过期后必须重新预览才能发布）。 */
    const retryPreview = async () => {
      const attempt = lastAttempt.value;
      if (!attempt) {
        return;
      }
      await beginPublish(attempt.kind, attempt.sourceRef, attempt.label, attempt.includeProgress);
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
      void refreshPublications();
    }

    onUnmounted(() => {
      sync?.stop();
      // 卸载时取消全部在途请求（含本地 GET 与同步轮询），不留悬挂写回。
      sequencer.cancelAll();
    });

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
        // F01：摘录发布依赖父书发布。父书未发布时给出独立的“先发布本书”动作（需单独确认），
        // 不自动代替用户发布，也不替用户勾选任何公开字段。
        const parentPublication = book
          ? publications.value.get(publicationKey("BOOK", book.entryId))
          : undefined;
        if (!parentPublication && book) {
          actions.push(
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                disabled: previewBusy.value,
                onClick: () => void beginPublish("BOOK", book.entryId, "发布本书", true),
              },
              "先发布本书",
            ),
          );
        }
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
                  void beginPublish("ANNOTATION", item.annotationId, "重新发布摘录", false),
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
                onClick: () => void beginPublish("ANNOTATION", item.annotationId, "发布摘录", false),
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
          !parentPublication
            ? h(
                "p",
                { class: "yuejian-feature__hint is-error" },
                "父书尚未发布：先点「先发布本书」并确认（父书与摘录是两个独立动作，服务端会拒绝未发布父书的摘录）。",
              )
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

      const renderBooks = renderLoadState(notebooks.state.value, {
        empty: appliedQuery.value ? "没有匹配的书" : "还没有任何划线与想法",
        emptyDescription: appliedQuery.value
          ? "换个关键词试试。"
          : "先在书架页执行「同步书架」，或在某本书上执行「抓取本书笔记」。",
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
            renderPager({
              page: data.page,
              size: data.size,
              total: data.total,
              label: "笔记本",
              onGo: (target) => void loadNotebooks(target),
            }),
          ]),
      });

      const renderAnnotationsPanel = () => {
        const current = annotations.state.value;
        return renderLoadState(current, {
          empty: `这本书没有${KIND_LABELS[kind.value]}`,
          onRetry: () => void loadAnnotations(),
          render: (data) => {
            const diagnostic = h(
              "p",
              { class: "yuejian-feature__hint" },
              `本地 ${data.total} 条 · 远端计数 ${data.remoteTotal ?? "未知"} · 完整性 ${data.completeness ?? "未知"} · 状态 ${data.state}`,
            );
            if (data.items.length === 0) {
              const unfetched = data.state === "UNFETCHED";
              const knownRemote = typeof data.remoteTotal === "number" ? data.remoteTotal : null;
              const title = unfetched
                ? knownRemote !== null && knownRemote > 0
                  ? `尚未缓存${KIND_LABELS[kind.value]}（远端已知 ${knownRemote} 条）`
                  : `尚未缓存${KIND_LABELS[kind.value]}`
                : `这本书没有${KIND_LABELS[kind.value]}`;
              const description = unfetched
                ? "本地只有缓存；点上方「抓取本书笔记」显式同步一次（只请求 ANNOTATIONS，不会自动出站）。"
                : "远端计数为 0，本地也没有缓存——这本书确实没有该类内容。";
              return h("div", {}, [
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
            return h("div", {}, [
              diagnostic,
              h("ul", { class: "yuejian-feature__annotations" }, data.items.map(renderAnnotation)),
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
              disabled: actionBusy.value || previewBusy.value,
              onClick: () =>
                void beginPublish(
                  "BOOK",
                  book.entryId,
                  bookPublication ? "更新发布本书" : "发布本书",
                  true,
                ),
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
                onClick: () => void runSyncAnnotations(),
              },
              sync.busy.value ? "抓取中…" : "抓取本书笔记",
            ),
          );
        }
        if (bookPublication) {
          bookActions.push(
            badge(publicationStatusLabel(bookPublication.status), bookPublication.status === "PUBLISHED" ? "ok" : "warn"),
          );
        }

        const syncSnapshot = sync?.snapshot.value ?? null;
        const syncFailed = syncSnapshot !== null &&
          (syncSnapshot.state === "FAILED" || syncSnapshot.state === "PARTIAL");

        return h("div", {}, [
          h("div", { class: "yuejian-feature__actions" }, bookActions),
          syncSnapshot
            ? h(
                "p",
                { class: syncFailed ? "yuejian-feature__hint is-error" : "yuejian-feature__hint" },
                `同步作业 ${syncSnapshot.runId.slice(0, 8)}… ${describeSync(syncSnapshot)}${syncSnapshot.timedOut ? "（仍在运行，可稍后刷新）" : ""}`,
              )
            : null,
          sync?.errorMessage.value
            ? h("div", { class: "yuejian-feature__notice is-error", role: "alert" }, sync.errorMessage.value)
            : null,
          syncFailed && syncSnapshot?.message
            ? h(
                "div",
                { class: "yuejian-feature__notice is-error", role: "status" },
                `上游同步未完全成功：${syncSnapshot.message}。本地缓存已保留，可稍后重试。`,
              )
            : null,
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
          renderAnnotationsPanel(),
          h(NoteEditor, { entryId: book.entryId, owner, bookTitle: book.title }),
        ]);
      };

      /**
       * 发布确认面板：逐字段列出**服务端预览快照**（将公开什么），BOOK 额外给“公开进度”勾选框。
       * 只有点「确认发布」才会写；取消不改任何数据。
       */
      const renderConfirmPanel = (): VNodeChild => {
        const item = pending.value;
        if (!item) {
          return null;
        }
        const fields = describePublicSnapshot(item.preview.snapshot);
        const progressFields = BOOK_PROGRESS_PUBLIC_FIELDS.filter(
          (key) => key in item.preview.snapshot,
        );
        const progressNode =
          item.kind === "BOOK"
            ? h("label", { class: "yuejian-feature__field is-inline" }, [
                h("input", {
                  type: "checkbox",
                  checked: item.includeProgress,
                  disabled: previewBusy.value || actionBusy.value,
                  onChange: (event: Event) =>
                    void toggleIncludeProgress((event.target as HTMLInputElement).checked),
                }),
                h("span", {}, "同时公开阅读进度（progressPercent / readingState）"),
              ])
            : null;
        return h(
          "section",
          {
            class: "yuejian-feature__notice",
            role: "dialog",
            "aria-label": `确认发布：${item.label}`,
          },
          [
            h("h3", {}, `确认发布：${item.label}`),
            h(
              "p",
              { class: "yuejian-feature__hint" },
              "以下字段将公开给匿名访客（来自服务端预览，逐字段列出；未列出的字段不会公开）：",
            ),
            h(
              "ul",
              { class: "yuejian-feature__list" },
              fields.map((field) =>
                h("li", { key: field.key, class: "yuejian-feature__list-item" }, [
                  h("span", { class: "yuejian-feature__list-title" }, field.label),
                  h("span", { class: "yuejian-feature__list-meta" }, field.value),
                ]),
              ),
            ),
            progressNode,
            item.kind === "BOOK"
              ? h(
                  "p",
                  { class: "yuejian-feature__hint" },
                  progressFields.length > 0
                    ? `将公开的进度字段：${progressFields.join("、")}。取消勾选会重新预览，匿名响应就不再包含它们。`
                    : "当前预览未包含进度字段：取消勾选后匿名响应不含 progressPercent/readingState。",
                )
              : null,
            item.preview.parentBookPublicationId
              ? h(
                  "p",
                  { class: "yuejian-feature__hint" },
                  `依赖父书发布：${item.preview.parentBookPublicationId}（父书已发布才可能成功）`,
                )
              : null,
            h(
              "p",
              { class: "yuejian-feature__notice is-error", role: "status" },
              item.preview.warning,
            ),
            h("div", { class: "yuejian-feature__actions" }, [
              h(
                "button",
                {
                  type: "button",
                  class: "yuejian-feature__button is-primary",
                  disabled: actionBusy.value,
                  onClick: () => void confirmPending(),
                },
                "确认发布",
              ),
              h(
                "button",
                {
                  type: "button",
                  class: "yuejian-feature__button",
                  disabled: actionBusy.value,
                  onClick: () => cancelPending(),
                },
                "取消",
              ),
            ]),
          ],
        );
      };

      return h("div", { class: "yuejian-feature" }, [
        h("div", { class: "yuejian-feature__toolbar" }, [
          h("label", { class: "yuejian-feature__field is-inline" }, [
            h("span", {}, "筛选"),
            h("select", {
              value: kind.value,
              onChange: (event: Event) => {
                kind.value = (event.target as HTMLSelectElement).value as AnnotationKind;
                annotationPage.value = 1;
                rememberSelection();
                void loadAnnotations(1);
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
        restoreNotice.value
          ? h("div", { class: "yuejian-feature__notice", role: "status" }, restoreNotice.value)
          : null,
        actionError.value
          ? h("div", { class: "yuejian-feature__notice is-error", role: "alert" }, [
              h("p", {}, actionError.value),
              // 通用操作区：不猜原因，只给三种可执行动作（具体原因在服务端 message 里）。
              h("div", { class: "yuejian-feature__actions" }, [
                h(
                  "button",
                  {
                    type: "button",
                    class: "yuejian-feature__button",
                    disabled: sync?.busy.value ?? false,
                    onClick: () => void runLibraryCheck(),
                  },
                  "核查书架（LIBRARY 同步，可能出站）",
                ),
                h(
                  "button",
                  {
                    type: "button",
                    class: "yuejian-feature__button",
                    disabled: previewBusy.value || lastAttempt.value === null,
                    onClick: () => void retryPreview(),
                  },
                  "重新预览",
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
            ])
          : null,
        actionMessage.value
          ? h("div", { class: "yuejian-feature__notice is-ok", role: "status" }, actionMessage.value)
          : null,
        renderConfirmPanel(),
        h(
          "p",
          { class: "yuejian-feature__hint" },
          "说明：发布状态（已发布/已撤回/已挂起）只代表发布记录本身，不代表此刻访客可见；可见性以「访客可见/不可见」徽章为准（来自匿名接口实时读取）。若已发布却显示访客不可见，请检查插件控制台的公开总开关是否开启、是否处于安全模式，以及完整书架核查是否在有效期内。",
        ),
        h("div", { class: "yuejian-feature__split" }, [
          h("div", { class: "yuejian-feature__split-main" }, [renderBooks]),
          h("div", { class: "yuejian-feature__split-side" }, [renderDetail()]),
        ]),
      ]);
    };
  },
});
