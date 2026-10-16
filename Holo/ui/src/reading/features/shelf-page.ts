// 页面 1/6：书架（Branch B08 / T09）。
//
// 身份无关的外壳，数据源按身份分叉（这是「访客不调 O 组」的落点）：
// - 主人：`GET O/shelf`（docs/openapi.yaml:276-312）+ 同步作业入口（`POST O/sync-runs`）
//   + 开书详情 `GET O/entries/{entryId}`（:314-345）与按需章节目录（:347-390）
//   + 该书私人笔记（复用 `NoteEditor`，走 O 组 private-notes）。
// - 访客：**只**调 `GET P/books`（:1223-1258）、`GET P/books/{publicationId}`（:1259-1285）、
//   `GET P/books/{publicationId}/annotations`（:1286-1322）。
//
// 四态：加载 / 空 / 失败（可重试）/ 有数据；失败一律可见，不静默空白。

import {
  defineComponent,
  h,
  onUnmounted,
  ref,
  shallowRef,
  watch,
  type PropType,
  type VNodeChild,
} from "vue";

import { AppDrawer } from "../components/app-drawer";
import { BookCard } from "../components/book-card";
import { StatePanel } from "../components/state-panel";
import {
  getEntry,
  getPublicBook,
  listChapters,
  listPublicBookAnnotations,
  listPublicBooks,
  listShelf,
  type OwnerContext,
} from "../../shared/api";
import type { EntryDetailData, PublicBook, PublicAnnotation, ShelfItem } from "../../shared/contract";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../../shared/http";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import { NoteEditor } from "./note-editor";
import { createSyncRunner, syncStateLabel } from "./sync-run";

const PAGE_SIZE = 20;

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
    title: item.title,
    author: item.author ?? "",
    coverUrl: item.coverUrl ?? "",
    progressPercent: item.progressPercent ?? null,
    stateLabel: [item.type, item.readingState ?? ""].filter(Boolean).join(" · "),
  };
}

function publicRow(item: PublicBook): ShelfRow {
  return {
    key: item.publicationId,
    title: item.title,
    author: item.author ?? "",
    coverUrl: item.coverUrl ?? "",
    // 访客只在主人勾选 includeProgress 时才有进度；缺省为 undefined（不渲染进度条）。
    progressPercent:
      typeof item.progressPercent === "number" ? item.progressPercent : undefined,
    stateLabel: item.category ?? "公开书目",
  };
}

/**
 * 取条目的来源类型。
 * 实测：`GET O/entries/{entryId}` 的 `data.entry` 是**完整资源对象**（字段在 `spec`），
 * 而契约描述写的是「本地条目 spec」——两种形状都兼容，避免显示占位符「—」（T5-F4）。
 */
function sourceTypeOf(entry: Record<string, unknown>): string {
  const spec = entry["spec"];
  const nested =
    spec && typeof spec === "object"
      ? (spec as Record<string, unknown>)["sourceType"]
      : undefined;
  const value = nested ?? entry["sourceType"];
  return typeof value === "string" && value.length > 0 ? value : "—";
}

function kv(label: string, value: string | null | undefined): VNodeChild {
  return h("p", { class: "yuejian-feature__kv" }, [
    h("span", { class: "yuejian-feature__k" }, label),
    h("span", {}, value === null || value === undefined || value === "" ? "—" : value),
  ]);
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
    const rows = createLoader<RowPage>(sequencer, (data) => data.items.length === 0);
    const sync = props.owner ? createSyncRunner(props.owner, sequencer) : null;

    const selected = shallowRef<ShelfRow | null>(null);
    const entryDetail = createLoader<EntryDetailData>(sequencer, () => false);
    const publicDetail = createLoader<PublicBook>(sequencer, () => false);
    const sideExtra = shallowRef<string>("");
    const sideExtraBusy = ref(false);
    const sideExtraError = ref("");

    const load = async () => {
      const owner = props.owner;
      if (owner) {
        await rows.load(`shelf:${page.value}`, async (token) => {
          const { data } = await listShelf(
            { page: page.value, size: PAGE_SIZE, sort: "title" },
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
      await rows.load(`public-books:${page.value}`, async (token) => {
        const { data } = await listPublicBooks({ page: page.value, size: PAGE_SIZE }, token);
        return {
          items: data.items.map(publicRow),
          page: data.page,
          size: data.size,
          total: data.total,
          footer: "只显示主人已公开的书目",
        };
      });
    };

    /** 打开一本书：「开书」——主人取本地详情与能力，访客取公开投影。 */
    const openBook = (row: ShelfRow) => {
      selected.value = row;
      sideExtra.value = "";
      sideExtraError.value = "";
      const owner = props.owner;
      if (owner) {
        void entryDetail.load(`entry:${row.key}`, async (token) => {
          const { data } = await getEntry(row.key, owner, token);
          return data;
        });
      } else {
        void publicDetail.load(`public-book:${row.key}`, async (token) => {
          const { data } = await getPublicBook(row.key, token);
          return data;
        });
      }
    };

    /** 章节目录（主人，按需）与公开摘录（访客，按需）。 */
    const loadSideExtra = async () => {
      const row = selected.value;
      if (!row || sideExtraBusy.value) {
        return;
      }
      sideExtraBusy.value = true;
      sideExtraError.value = "";
      const owner = props.owner;
      const key = owner ? `chapters:${row.key}` : `public-annotations:${row.key}`;
      const token = sequencer.begin(key);
      try {
        if (owner) {
          const { data } = await listChapters(row.key, owner, token);
          if (!sequencer.isCurrent(key, token)) {
            return;
          }
          sequencer.finish(key, token);
          const titles = data.chapters
            .slice(0, 5)
            .map((chapter) => chapter.title ?? "(未命名章节)")
            .join("、");
          sideExtra.value = `共 ${data.chapters.length} 章：${titles}${data.chapters.length > 5 ? "…" : ""}`;
        } else {
          const { data } = await listPublicBookAnnotations(row.key, { size: 100 }, token);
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
        }
      } catch (error) {
        if (isRequestAbortedError(error) || !sequencer.isCurrent(key, token)) {
          return;
        }
        sideExtraError.value = isYuejianApiError(error)
          ? `${error.message}（${error.code}）`
          : "加载失败，请稍后重试。";
      } finally {
        sideExtraBusy.value = false;
      }
    };

    const runSync = async () => {
      if (!sync) {
        return;
      }
      const ok = await sync.start("LIBRARY");
      // 同步结束后刷新可见数据（无论成败都刷新，让部分成功的结果也能看到）。
      await load();
      void ok;
    };

    // 首屏与「身份切换」共用同一条路径：`immediate` 让它同时承担初始加载，
    // 避免再写一次 `void load()`——两处并存时，日后把 watch 改成 immediate 就会双发请求。
    watch(() => props.owner, () => {
      page.value = 1;
      selected.value = null;
      void load();
    }, { immediate: true });

    onUnmounted(() => {
      sync?.stop();
      sequencer.cancelAll();
    });

    const renderToolbar = () => {
      const items: VNodeChild[] = [
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button",
            onClick: () => void load(),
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
      return h("div", { class: "yuejian-feature__toolbar" }, items);
    };

    const renderDrawer = () => {
      const row = selected.value;
      if (!row) {
        return null;
      }
      const owner = props.owner;
      const body: VNodeChild[] = [];

      if (owner) {
        const detail = entryDetail.state.value;
        body.push(
          renderLoadState(detail, {
            empty: "条目不存在",
            onRetry: () => openBook(row),
            render: (data) => {
              const flags = Object.entries(data.capabilities)
                .filter(([, enabled]) => enabled === true)
                .map(([name]) => name)
                .join("、");
              return h("div", {}, [
                kv("类型", sourceTypeOf(data.entry)),
                kv("能力", flags || "—"),
                kv(
                  "组件状态",
                  Object.entries(data.components)
                    .map(([name, state]) => `${name}:${state.state}`)
                    .join(" · ") || "—",
                ),
              ]);
            },
          }),
        );
        body.push(
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              disabled: sideExtraBusy.value,
              onClick: () => void loadSideExtra(),
            },
            "载入章节目录",
          ),
        );
        // T5-F1 第一道防线：`key` 让切换书目时重建编辑器实例（第二道防线在 NoteEditor 内部的 watch）。
        body.push(
          h(NoteEditor, {
            key: row.key,
            entryId: row.key,
            owner,
            bookTitle: row.title,
            onSaved: () => void load(),
          }),
        );
      } else {
        body.push(
          renderLoadState(publicDetail.state.value, {
            empty: "内容不存在",
            onRetry: () => openBook(row),
            render: (data) =>
              h("div", {}, [
                kv("分类", data.category),
                kv("出版方", data.publisher),
                kv("简介", data.intro),
                kv("发布时间", data.publishedAt),
              ]),
          }),
        );
        body.push(
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              disabled: sideExtraBusy.value,
              onClick: () => void loadSideExtra(),
            },
            "载入公开摘录",
          ),
        );
      }

      if (sideExtraError.value) {
        body.push(
          h("div", { class: "yuejian-feature__notice is-error", role: "alert" }, sideExtraError.value),
        );
      }
      if (sideExtra.value) {
        body.push(h("p", { class: "yuejian-feature__hint" }, sideExtra.value));
      }

      return h(
        AppDrawer,
        {
          open: true,
          title: row.title,
          size: "lg",
          onClose: () => {
            selected.value = null;
          },
        },
        { default: () => body },
      );
    };

    return () =>
      h("div", { class: "yuejian-feature" }, [
        renderToolbar(),
        renderLoadState(rows.state.value, {
          empty: props.owner ? "书架还没有书" : "还没有公开的书目",
          emptyDescription: props.owner
            ? "点击「同步书架」从微信读书拉取（需要已配置凭据）。"
            : "主人尚未公开任何书目。",
          rows: 4,
          onRetry: () => void load(),
          render: (data) =>
            h("div", {}, [
              h(
                "div",
                { class: "yuejian-feature__grid" },
                data.items.map((row) =>
                  h(BookCard, {
                    key: row.key,
                    title: row.title,
                    author: row.author,
                    coverUrl: row.coverUrl,
                    progressPercent: row.progressPercent,
                    stateLabel: row.stateLabel,
                    active: selected.value?.key === row.key,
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
        props.owner ? null : h(StatePanel, { variant: "info", title: "访客视图", description: "只读取公开接口（P 组）。" }),
        renderDrawer(),
      ]);
  },
});
