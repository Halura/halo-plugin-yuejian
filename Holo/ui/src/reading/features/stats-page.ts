// 页面 5/6：阅读足迹（Branch B08 / T09）。
//
// - 主人：`GET O/stats?mode=`（docs/openapi.yaml:465-501）——mode 必填，只查当前周期；
//   该周期从未同步时服务端 404（message 带 UNFETCHED 语义）→ 本页把它当**空态**而不是失败态。
//   另有「发布本期统计 / 撤回」：`kind=STATS` 的 `sourceRef` = `periodKey`
//   （实现证据 `publication/PublicationService.java:296-315`），发布后访客页才看得到。
// - 访客：`GET P/summaries`（:1353-1381）只读公开统计（P 组）。

import { defineComponent, h, ref, shallowRef, type PropType, type VNodeChild } from "vue";

import { BarChart, type ChartBar } from "../components/bar-chart";
import { StatePanel } from "../components/state-panel";
import { getStats, listPublicSummaries, statsDataIssue, type OwnerContext } from "../../shared/api";
import type {
  PublicationOwnerItem,
  PublicStats,
  ReadingStatsData,
  StatsMode,
} from "../../shared/contract";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../../shared/http";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import {
  loadPublicationIndex,
  publicationErrorHint,
  publicationKey,
  publicationStatusLabel,
  publishSource,
  withdrawPublished,
} from "./publication";

const MODE_LABELS: Record<StatsMode, string> = {
  weekly: "本周",
  monthly: "本月",
  annually: "本年",
  overall: "全部",
};

function secondsToMinutes(seconds: number | null | undefined): number | null {
  return typeof seconds === "number" ? Math.round(seconds / 60) : null;
}

function statsSummary(data: ReadingStatsData): string {
  const minutes = secondsToMinutes(data.totalReadSeconds);
  const parts = [
    `周期 ${data.periodKey}`,
    minutes === null ? "总时长未知" : `总时长 ${minutes} 分钟`,
    typeof data.readDays === "number" ? `阅读 ${data.readDays} 天` : "阅读天数未知",
    typeof data.dayAverageReadSeconds === "number"
      ? `日均 ${secondsToMinutes(data.dayAverageReadSeconds)} 分钟`
      : "",
  ];
  return parts.filter(Boolean).join(" · ");
}

export const StatsPage = defineComponent({
  name: "YuejianStatsPage",
  props: {
    owner: {
      type: Object as PropType<OwnerContext | null>,
      default: null,
    },
  },
  setup(props) {
    const sequencer = new RequestSequencer();
    const mode = shallowRef<StatsMode>("weekly");
    const stats = createLoader<ReadingStatsData | null>(sequencer, (data) => data === null);
    const publicStats = createLoader<{
      items: PublicStats[];
      page: number;
      size: number;
      total: number;
    }>(sequencer, (data) => data.items.length === 0);

    const publications = shallowRef<Map<string, PublicationOwnerItem>>(new Map());
    const actionBusy = ref(false);
    const actionMessage = ref("");
    const actionError = ref("");

    const loadOwnerStats = async () => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      await stats.load(`stats:${mode.value}`, async (token) => {
        try {
          const { data } = await getStats(mode.value, owner, token);
          return data;
        } catch (error) {
          // 该周期尚未同步：契约用 404 表达「UNFETCHED」，属空态而非失败态。
          if (isYuejianApiError(error) && error.code === "NOT_FOUND") {
            return null;
          }
          throw error;
        }
      });
    };

    const loadPublicStats = async () => {
      await publicStats.load("public-summaries", async (token) => {
        const { data } = await listPublicSummaries({ page: 1, size: 20 }, token);
        return { items: data.items, page: data.page, size: data.size, total: data.total };
      });
    };

    const refreshPublications = async () => {
      const owner = props.owner;
      if (!owner) {
        return;
      }
      publications.value = await loadPublicationIndex(owner, "STATS").catch(() => publications.value);
    };

    const publishCurrent = async () => {
      const owner = props.owner;
      const current = stats.state.value;
      if (!owner || actionBusy.value || current.status !== "ready" || !current.data) {
        return;
      }
      // F02 第二道防线：即使状态已是 ready，也在发写请求前再校验一次形状。
      // 缺 periodKey / 非法 mode 时直接阻断，不发预览与发布请求（不拿 undefined 当 sourceRef）。
      const issue = statsDataIssue(current.data, mode.value);
      if (issue) {
        actionError.value = `统计响应结构不合法：${issue}。已阻止发布，请刷新或检查服务端版本。`;
        return;
      }
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const sourceRef = current.data.periodKey;
      const key = `publish:STATS:${sourceRef}`;
      const token = sequencer.begin(key);
      try {
        const existing = publications.value.get(publicationKey("STATS", sourceRef));
        const outcome = await publishSource("STATS", sourceRef, {}, owner, existing, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        actionMessage.value = `统计发布${outcome.action === "create" ? "成功" : "更新成功"}：版本 ${outcome.receipt.revision}。提示：${outcome.warning}`;
        await refreshPublications();
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        actionError.value = isYuejianApiError(error)
          ? `发布失败：${error.message}（${error.code}）${publicationErrorHint(error.code)}`
          : "发布失败，请稍后重试。";
        await refreshPublications();
      } finally {
        actionBusy.value = false;
      }
    };

    const withdrawStats = async (publicationId: string, revision: string) => {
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
        await withdrawPublished(publicationId, revision, owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        actionMessage.value = "已撤回本期统计：访客不再可见。";
        await refreshPublications();
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        actionError.value = isYuejianApiError(error)
          ? `撤回失败：${error.message}（${error.code}）`
          : "撤回失败，请稍后重试。";
      } finally {
        actionBusy.value = false;
      }
    };

    if (props.owner) {
      void refreshPublications();
    }
    void loadPublicStats();
    if (props.owner) {
      void loadOwnerStats();
    }

    return () => {
      const owner = props.owner;
      if (!owner) {
        return h("div", { class: "yuejian-feature" }, [
          renderLoadState(publicStats.state.value, {
            empty: "还没有公开的阅读统计",
            emptyDescription: "主人发布某一期统计后，这里才会出现数据。",
            rows: 4,
            onRetry: () => void loadPublicStats(),
            render: (data) =>
              h("div", { class: "yuejian-feature__stats" }, [
                ...data.items.map((item) =>
                  h("article", { key: item.publicationId, class: "yuejian-feature__card" }, [
                    h("h3", {}, `${MODE_LABELS[item.mode]}（${item.periodStart ?? "—"} ~ ${item.periodEnd ?? "—"}）`),
                    h(
                      "p",
                      {},
                      `${secondsToMinutes(item.totalReadSeconds) ?? "未知"} 分钟 · 阅读 ${item.readDays ?? "未知"} 天`,
                    ),
                    h("p", { class: "yuejian-feature__list-meta" }, `发布于 ${item.publishedAt}`),
                  ]),
                ),
                h("span", { class: "yuejian-feature__hint" }, pageSummary(data.page, data.size, data.total)),
              ]),
          }),
        ]);
      }

      const current = stats.state.value;
      const periodKey = current.status === "ready" && current.data ? current.data.periodKey : null;
      const publication = periodKey
        ? publications.value.get(publicationKey("STATS", periodKey))
        : undefined;

      const actions: VNodeChild[] = [
        h("label", { class: "yuejian-feature__field is-inline" }, [
          h("span", {}, "周期"),
          h(
            "select",
            {
              value: mode.value,
              onChange: (event: Event) => {
                mode.value = (event.target as HTMLSelectElement).value as StatsMode;
                void loadOwnerStats();
              },
            },
            (Object.keys(MODE_LABELS) as StatsMode[]).map((key) =>
              h("option", { value: key }, MODE_LABELS[key]),
            ),
          ),
        ]),
        h(
          "button",
          { type: "button", class: "yuejian-feature__button", onClick: () => void loadOwnerStats() },
          "刷新",
        ),
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button is-primary",
            disabled: actionBusy.value || periodKey === null,
            onClick: () => void publishCurrent(),
          },
          publication ? "更新发布本期统计" : "发布本期统计",
        ),
      ];
      if (publication && publication.status !== "WITHDRAWN") {
        actions.push(
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button is-danger",
              disabled: actionBusy.value,
              onClick: () => void withdrawStats(publication.publicationId, publication.revision),
            },
            "撤回本期统计",
          ),
        );
        actions.push(
          h(
            "span",
            { class: "yuejian-feature__hint" },
            `发布状态：${publicationStatusLabel(publication.status)}（版本 ${publication.revision}）`,
          ),
        );
      }

      return h("div", { class: "yuejian-feature" }, [
        h("div", { class: "yuejian-feature__toolbar" }, actions),
        actionError.value
          ? h("div", { class: "yuejian-feature__notice is-error", role: "alert" }, actionError.value)
          : null,
        actionMessage.value
          ? h("div", { class: "yuejian-feature__notice is-ok", role: "status" }, actionMessage.value)
          : null,
        renderLoadState(current, {
          empty: "该周期还没有同步数据",
          emptyDescription: "先在书架页执行「同步书架」，再回来查看。",
          rows: 4,
          onRetry: () => void loadOwnerStats(),
          render: (data) => {
            if (!data) {
              return h(StatePanel, {
                variant: "empty",
                title: "该周期还没有同步数据",
                description: "服务端返回 UNFETCHED（404）。",
              });
            }
            const minutes = secondsToMinutes(data.totalReadSeconds);
            const bars: ChartBar[] = (data.buckets ?? []).map((bucket) => ({
              label: bucket.key,
              value: secondsToMinutes(bucket.readSeconds) ?? 0,
            }));
            return h("div", {}, [
              h("p", { class: "yuejian-feature__hint" }, statsSummary(data)),
              bars.length > 0
                ? h(BarChart, {
                    bars,
                    unit: "分钟",
                    summary: `${MODE_LABELS[data.mode]}共 ${minutes ?? 0} 分钟，分 ${bars.length} 个时间桶。`,
                    ariaLabel: `${MODE_LABELS[data.mode]}阅读时长分布`,
                  })
                : h("p", { class: "yuejian-feature__hint" }, "该周期没有分桶数据。"),
              data.categories && data.categories.length > 0
                ? h(
                    "ul",
                    { class: "yuejian-feature__list" },
                    data.categories.map((category) =>
                      h("li", { key: category.category, class: "yuejian-feature__list-item" }, [
                        h("span", { class: "yuejian-feature__list-title" }, category.category),
                        h(
                          "span",
                          { class: "yuejian-feature__list-meta" },
                          `${secondsToMinutes(category.readSeconds) ?? 0} 分钟 · ${category.readCount} 次`,
                        ),
                      ]),
                    ),
                  )
                : null,
            ]);
          },
        }),
      ]);
    };
  },
});
