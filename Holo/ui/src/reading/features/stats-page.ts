// 页面 5/6：阅读足迹（UI-R2 / t7）。
//
// - 主人：按周期（本周 / 本月 / 本年 / 累计）查看统计概览、4 张指标卡、中文日期柱状图、
//   本期书目与分类时长分布，以及「先预览 → 二次确认 → 提交 / 撤回」发布控制。
//   未同步周期服务端返回 404 时，视为正常空态而非失败态。
// - 访客：仅请求匿名只读摘要列表接口，展示已公开统计卡片，不发任何主人请求。

import "./stats.css";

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

import { BarChart, type ChartBar } from "../components/bar-chart";
import { getStats, listPublicSummaries, statsDataIssue, type OwnerContext } from "../../shared/api";
import type {
  PublicationOwnerItem,
  PublicationPreview,
  PublicStats,
  ReadingStatsData,
  StatsMode,
  StatsReadSummaryItem,
} from "../../shared/contract";
import {
  BOOK_TITLE_PLACEHOLDER,
  displayBookTitle,
  formatBucketLabel,
  formatLocalDateTime,
  formatStatsPeriod,
  formatUserErrorMessage,
} from "../../shared/format";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../../shared/http";
import { createLoader, pageSummary, renderLoadState } from "./loadable";
import { renderPublishConfirmPanel } from "./publication-confirm-panel";
import {
  commitPublish,
  loadPublicationIndex,
  previewSource,
  publicationErrorHint,
  publicationKey,
  publicationStatusLabel,
  withdrawPublished,
} from "./publication";

const MODE_LABELS: Record<StatsMode, string> = {
  weekly: "本周",
  monthly: "本月",
  annually: "本年",
  overall: "累计",
};

const MODE_ORDER: readonly StatsMode[] = ["weekly", "monthly", "annually", "overall"];

type MetricKey = "duration" | "days" | "avg" | "books";
type MetricSnapshot = Record<MetricKey, number | null>;
type RafCallback = (timestamp: number) => void;
type RafFn = (callback: RafCallback) => number;
type CancelRafFn = (handle: number) => void;

const METRIC_KEYS: readonly MetricKey[] = ["duration", "days", "avg", "books"];
const STATS_COUNT_UP_DURATION_MS = 560;

function emptyMetricSnapshot(): MetricSnapshot {
  return { duration: null, days: null, avg: null, books: null };
}

function secondsToMinutes(seconds: number | null | undefined): number | null {
  return typeof seconds === "number" && Number.isFinite(seconds) ? Math.round(seconds / 60) : null;
}

function clampProgress(progressPercent: number | null | undefined): number | null {
  if (typeof progressPercent !== "number" || !Number.isFinite(progressPercent)) {
    return null;
  }
  return Math.min(100, Math.max(0, Math.round(progressPercent)));
}

function formatNaturalDate(raw: string | null | undefined): string {
  if (typeof raw !== "string") {
    return "—";
  }
  const trimmed = raw.trim();
  if (!trimmed) {
    return "—";
  }
  const dateOnly = /^(\d{4})-(\d{2})-(\d{2})$/.exec(trimmed);
  if (dateOnly) {
    return `${Number(dateOnly[1])}年${Number(dateOnly[2])}月${Number(dateOnly[3])}日`;
  }
  const parsed = new Date(trimmed);
  if (Number.isNaN(parsed.getTime())) {
    return "—";
  }
  return `${parsed.getFullYear()}年${parsed.getMonth() + 1}月${parsed.getDate()}日`;
}

function formatPublicPeriodRange(item: PublicStats): string {
  if (item.mode === "overall" && !item.periodStart && !item.periodEnd) {
    return "累计阅读";
  }
  const start = formatNaturalDate(item.periodStart);
  const end = formatNaturalDate(item.periodEnd);
  if (start === "—" && end === "—") {
    return formatStatsPeriod(item.mode, undefined);
  }
  if (start !== "—" && end !== "—") {
    return `${start} — ${end}`;
  }
  return start !== "—" ? start : end;
}

function statsSummary(data: ReadingStatsData): string {
  const minutes = secondsToMinutes(data.totalReadSeconds);
  const avgMinutes = secondsToMinutes(data.dayAverageReadSeconds);
  const parts = [
    formatStatsPeriod(data.mode, data.periodKey),
    minutes === null ? "总时长待同步" : `总时长 ${minutes} 分钟`,
    typeof data.readDays === "number" ? `阅读 ${data.readDays} 天` : "阅读天数待同步",
    avgMinutes !== null ? `日均 ${avgMinutes} 分钟` : "",
  ];
  return parts.filter(Boolean).join(" · ");
}

function formatReadSummaryMeta(item: StatsReadSummaryItem): string {
  const parts: string[] = [];
  const author = typeof item.author === "string" ? item.author.trim() : "";
  if (author) {
    parts.push(author);
  }
  const progress = clampProgress(item.progressPercent);
  if (progress !== null) {
    parts.push(`进度 ${progress}%`);
  }
  return parts.join(" · ");
}

function formatBookHeading(title: unknown): string {
  const display = displayBookTitle(title);
  return display === BOOK_TITLE_PLACEHOLDER ? display : `《${display}》`;
}

function extractMetricTargets(data: ReadingStatsData): MetricSnapshot {
  return {
    duration: secondsToMinutes(data.totalReadSeconds),
    days:
      typeof data.readDays === "number" && Number.isFinite(data.readDays) ? data.readDays : null,
    avg: secondsToMinutes(data.dayAverageReadSeconds),
    books: Array.isArray(data.readSummary) ? data.readSummary.length : null,
  };
}

function getAnimationApis(): { raf: RafFn; cancelRaf: CancelRafFn } | null {
  const win = (globalThis as { window?: Partial<Window> }).window;
  const raf =
    typeof win?.requestAnimationFrame === "function"
      ? win.requestAnimationFrame.bind(win)
      : typeof globalThis.requestAnimationFrame === "function"
        ? globalThis.requestAnimationFrame.bind(globalThis)
        : null;
  if (!raf) {
    return null;
  }
  const cancelRaf =
    typeof win?.cancelAnimationFrame === "function"
      ? win.cancelAnimationFrame.bind(win)
      : typeof globalThis.cancelAnimationFrame === "function"
        ? globalThis.cancelAnimationFrame.bind(globalThis)
        : () => {};
  return { raf, cancelRaf };
}

function prefersReducedMotion(): boolean {
  const win = (globalThis as { window?: Partial<Window> }).window;
  const matchMediaFn =
    typeof win?.matchMedia === "function"
      ? win.matchMedia.bind(win)
      : typeof globalThis.matchMedia === "function"
        ? globalThis.matchMedia.bind(globalThis)
        : null;
  return Boolean(matchMediaFn?.("(prefers-reduced-motion: reduce)")?.matches);
}

function nowMs(): number {
  return typeof globalThis.performance?.now === "function"
    ? globalThis.performance.now()
    : Date.now();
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
    /** T6.5：待确认的发布（预览结果）。null = 没有待确认动作，此时不会发任何提交请求。 */
    const pending = ref<{
      sourceRef: string;
      preview: PublicationPreview;
    } | null>(null);
    const previewBusy = ref(false);
    const displayedMetrics = ref<MetricSnapshot>(emptyMetricSnapshot());

    let activeRafHandle: number | null = null;
    let activeCancelRaf: CancelRafFn | null = null;
    let countUpToken = 0;

    const cancelCountUp = () => {
      countUpToken += 1;
      if (activeRafHandle !== null) {
        activeCancelRaf?.(activeRafHandle);
        activeRafHandle = null;
      }
      activeCancelRaf = null;
    };

    if (getCurrentInstance()) {
      onUnmounted(cancelCountUp);
    }

    watch(
      () => stats.state.value,
      (nextState) => {
        cancelCountUp();
        if (nextState.status === "loading") {
          return;
        }
        if (nextState.status !== "ready" || !nextState.data) {
          displayedMetrics.value = emptyMetricSnapshot();
          return;
        }

        const targets = extractMetricTargets(nextState.data);
        const startValues = { ...displayedMetrics.value };
        const hasDelta = METRIC_KEYS.some((key) => {
          const target = targets[key];
          const from = startValues[key] ?? 0;
          return target !== null && target !== from;
        });

        const anim = getAnimationApis();
        if (!anim || prefersReducedMotion() || !hasDelta) {
          displayedMetrics.value = targets;
          return;
        }

        const initialSnapshot: MetricSnapshot = {
          duration: targets.duration !== null ? (startValues.duration ?? 0) : null,
          days: targets.days !== null ? (startValues.days ?? 0) : null,
          avg: targets.avg !== null ? (startValues.avg ?? 0) : null,
          books: targets.books !== null ? (startValues.books ?? 0) : null,
        };
        displayedMetrics.value = initialSnapshot;

        const token = countUpToken;
        const scheduledAt = nowMs();
        activeCancelRaf = anim.cancelRaf;

        const step: RafCallback = (timestamp) => {
          if (token !== countUpToken) {
            return;
          }
          const current = typeof timestamp === "number" && Number.isFinite(timestamp) ? timestamp : nowMs();
          const elapsed = Math.max(0, current - scheduledAt);
          const progress = Math.min(1, elapsed / STATS_COUNT_UP_DURATION_MS);
          const eased = 1 - Math.pow(1 - progress, 3);

          const frameSnapshot: MetricSnapshot = {
            duration: null,
            days: null,
            avg: null,
            books: null,
          };
          for (const key of METRIC_KEYS) {
            const target = targets[key];
            if (target === null) {
              frameSnapshot[key] = null;
              continue;
            }
            const from = initialSnapshot[key] ?? 0;
            frameSnapshot[key] = progress >= 1 ? target : Math.round(from + (target - from) * eased);
          }
          displayedMetrics.value = frameSnapshot;

          if (progress < 1) {
            activeRafHandle = anim.raf(step);
          } else {
            activeRafHandle = null;
            activeCancelRaf = null;
          }
        };

        activeRafHandle = anim.raf(step);
      },
      { immediate: true, flush: "sync" },
    );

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
          // 该周期尚未同步：契约用 404 表达，属正常空态而非失败态。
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

    const selectMode = (nextMode: StatsMode) => {
      if (mode.value === nextMode) {
        return;
      }
      mode.value = nextMode;
      pending.value = null;
      actionMessage.value = "";
      actionError.value = "";
      void loadOwnerStats();
    };

    /**
     * 第一步：预览（不落盘）。T6.5（Q17 决策 3A）：统计发布与 BOOK / 摘录一样，
     * 必须先拿到服务端逐字段快照、由用户确认后才提交；预览被拒时只显示服务端文案，不进入确认步。
     */
    const beginPublishCurrent = async () => {
      const owner = props.owner;
      const current = stats.state.value;
      if (
        !owner ||
        previewBusy.value ||
        actionBusy.value ||
        current.status !== "ready" ||
        !current.data
      ) {
        return;
      }
      // F02 第二道防线：即使状态已是 ready，也在发写请求前再校验一次形状。
      // 缺 periodKey / 非法 mode 时直接阻断，不发预览与发布请求（不拿 undefined 当 sourceRef）。
      const issue = statsDataIssue(current.data, mode.value);
      if (issue) {
        actionError.value = `统计响应结构不合法：${issue}。已阻止发布，请刷新或检查服务端版本。`;
        return;
      }
      previewBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      pending.value = null;
      const sourceRef = current.data.periodKey;
      const key = `preview:STATS:${sourceRef}`;
      const token = sequencer.begin(key);
      try {
        const preview = await previewSource("STATS", sourceRef, {}, owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        pending.value = { sourceRef, preview };
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        // 预览被拒（PUBLICATION_BLOCKED / NOT_FOUND 等）：显示服务端文案，不进入确认步。
        pending.value = null;
        actionError.value = isYuejianApiError(error)
          ? `预览失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
          : "预览失败，请稍后重试。";
        await refreshPublications();
      } finally {
        previewBusy.value = false;
      }
    };

    /** 第二步：用户点「确认发布」才真正提交；来源已变（409/SOURCE_CHANGED）提示重新预览，不自动重试。 */
    const confirmPublishCurrent = async () => {
      const owner = props.owner;
      const item = pending.value;
      if (!owner || !item || actionBusy.value) {
        return;
      }
      actionBusy.value = true;
      actionMessage.value = "";
      actionError.value = "";
      const key = `publish:STATS:${item.sourceRef}`;
      const token = sequencer.begin(key);
      try {
        const existing = publications.value.get(publicationKey("STATS", item.sourceRef));
        const outcome = await commitPublish(
          "STATS",
          item.sourceRef,
          {},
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
        actionMessage.value = `统计发布${outcome.action === "create" ? "成功" : "更新成功"}：版本 ${outcome.receipt.revision}。提示：${outcome.warning}`;
        await refreshPublications();
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        const code = isYuejianApiError(error) ? error.code : null;
        if (code === "SOURCE_CHANGED" || code === "VERSION_CONFLICT") {
          // 来源已变：必须重新预览（不自动重试、不静默覆盖），所以关掉确认面板。
          pending.value = null;
          const detail = isYuejianApiError(error)
            ? formatUserErrorMessage(error.message, error.code, "").replace(/[，。]+$/, "")
            : "";
          actionError.value = detail
            ? `发布未完成：${detail}。来源已在预览后变化，请重新预览后再确认。`
            : "发布未完成：来源已在预览后变化，请重新预览后再确认。";
        } else {
          actionError.value = isYuejianApiError(error)
            ? `发布失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
            : "发布失败，请稍后重试。";
        }
        await refreshPublications();
      } finally {
        actionBusy.value = false;
      }
    };

    /** 用户取消：只清掉待确认状态，不发任何请求。 */
    const cancelPending = () => {
      pending.value = null;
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
          ? `撤回失败：${formatUserErrorMessage(error.message, error.code, "请稍后重试。")} ${publicationErrorHint(error.code)}`.trim()
          : "撤回失败，请稍后重试。";
      } finally {
        actionBusy.value = false;
      }
    };

    if (props.owner) {
      void refreshPublications();
      void loadOwnerStats();
    } else {
      void loadPublicStats();
    }

    watch(
      () => props.owner,
      (nextOwner, prevOwner) => {
        if (nextOwner === prevOwner) {
          return;
        }
        pending.value = null;
        actionMessage.value = "";
        actionError.value = "";
        if (nextOwner) {
          void refreshPublications();
          void loadOwnerStats();
        } else {
          publications.value = new Map();
          void loadPublicStats();
        }
      },
    );

    return () => {
      const owner = props.owner;
      if (!owner) {
        return h("div", { class: "yuejian-feature yuejian-stats" }, [
          renderLoadState(publicStats.state.value, {
            empty: "还没有公开的阅读统计",
            emptyDescription: "主人发布某一期统计后，这里才会出现数据。",
            rows: 4,
            onRetry: () => void loadPublicStats(),
            render: (data) =>
              h("div", { class: "yuejian-feature yuejian-stats" }, [
                h(
                  "div",
                  { class: "yuejian-stats__public-grid" },
                  data.items.map((item) => {
                    const totalMinutes = secondsToMinutes(item.totalReadSeconds);
                    const readDays =
                      typeof item.readDays === "number" && Number.isFinite(item.readDays)
                        ? item.readDays
                        : null;
                    return h(
                      "article",
                      { key: item.publicationId, class: "yuejian-stats__public-card" },
                      [
                        h("div", { class: "yuejian-stats__public-head" }, [
                          h(
                            "h3",
                            { class: "yuejian-stats__public-title" },
                            MODE_LABELS[item.mode] ?? "阅读统计",
                          ),
                          h("span", { class: "yuejian-stats__badge is-ok" }, "已公开"),
                        ]),
                        h("p", { class: "yuejian-stats__public-metric" }, [
                          h("span", {}, totalMinutes !== null ? `${totalMinutes} 分钟` : "时长未知"),
                          h(
                            "span",
                            { class: "yuejian-stats__public-sub" },
                            ` · 阅读 ${readDays !== null ? readDays : "—"} 天`,
                          ),
                        ]),
                        h(
                          "p",
                          { class: "yuejian-stats__public-meta" },
                          `周期区间：${formatPublicPeriodRange(item)}`,
                        ),
                        h(
                          "p",
                          { class: "yuejian-stats__public-meta" },
                          `发布于 ${formatLocalDateTime(item.publishedAt)}`,
                        ),
                      ],
                    );
                  }),
                ),
                h(
                  "span",
                  { class: "yuejian-feature__hint" },
                  pageSummary(data.page, data.size, data.total),
                ),
              ]),
          }),
        ]);
      }

      const current = stats.state.value;
      const periodKey = current.status === "ready" && current.data ? current.data.periodKey : null;
      const publication = periodKey
        ? publications.value.get(publicationKey("STATS", periodKey))
        : undefined;
      const isPublishedActive = Boolean(publication && publication.status !== "WITHDRAWN");

      const statusBadgeClass =
        publication?.status === "PUBLISHED"
          ? "is-ok"
          : publication?.status === "SUSPENDED"
            ? "is-warn"
            : "is-muted";
      const statusBadgeText =
        publication?.status === "PUBLISHED"
          ? "已公开"
          : publication && publication.status !== "WITHDRAWN"
            ? publicationStatusLabel(publication.status)
            : "私密";

      const rightControls: VNodeChild[] = [
        h("span", { class: `yuejian-stats__badge ${statusBadgeClass}` }, statusBadgeText),
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button is-primary",
            disabled: actionBusy.value || previewBusy.value || periodKey === null,
            onClick: () => void beginPublishCurrent(),
          },
          publication ? "更新发布本期统计" : "发布本期统计",
        ),
      ];

      if (isPublishedActive && publication) {
        rightControls.push(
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
      }

      return h("div", { class: "yuejian-feature yuejian-stats" }, [
        h("div", { class: "yuejian-stats__toolbar" }, [
          h("div", { class: "yuejian-stats__toolbar-group" }, [
            h("span", { class: "yuejian-stats__toolbar-label" }, "统计周期"),
            h(
              "div",
              {
                class: "yuejian-stats__mode-pills",
                role: "group",
                "aria-label": "统计周期切换",
              },
              MODE_ORDER.map((key) => {
                const active = mode.value === key;
                return h(
                  "button",
                  {
                    key,
                    type: "button",
                    class: ["yuejian-stats__mode-pill", active ? "is-active" : ""]
                      .filter(Boolean)
                      .join(" "),
                    "aria-pressed": active ? "true" : "false",
                    onClick: () => selectMode(key),
                  },
                  MODE_LABELS[key],
                );
              }),
            ),
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                onClick: () => {
                  void refreshPublications();
                  void loadOwnerStats();
                },
              },
              "刷新",
            ),
          ]),
          h("div", { class: "yuejian-stats__toolbar-group" }, rightControls),
        ]),
        actionError.value
          ? h("div", { class: "yuejian-notice is-error", role: "alert" }, actionError.value)
          : null,
        actionMessage.value
          ? h("div", { class: "yuejian-notice is-ok", role: "status" }, actionMessage.value)
          : null,
        // T6.5：确认面板与 BOOK / 摘录共用同一个组件（字段清单来自服务端预览快照）
        pending.value
          ? renderPublishConfirmPanel({
              label: "发布本期统计",
              preview: pending.value.preview,
              busy: actionBusy.value,
              onConfirm: () => void confirmPublishCurrent(),
              onCancel: () => cancelPending(),
            })
          : null,
        renderLoadState(current, {
          empty: "该周期还没有同步数据",
          emptyDescription: "先在书架页执行「同步书架」，再回来查看。",
          rows: 4,
          onRetry: () => void loadOwnerStats(),
          render: (data) => {
            if (!data) {
              return null;
            }
            const targets = extractMetricTargets(data);
            const totalMinutes = targets.duration;
            const shown = displayedMetrics.value;
            const naturalPeriod = formatStatsPeriod(data.mode, data.periodKey);

            const metricCards = [
              {
                key: "duration" as const,
                iconText: "时长",
                toneClass: "is-duration",
                value: shown.duration !== null ? String(shown.duration) : "—",
                targetDigits: targets.duration !== null ? String(targets.duration).length : 0,
                unit: targets.duration !== null ? "分钟" : "",
                label:
                  totalMinutes !== null
                    ? `约 ${(totalMinutes / 60).toFixed(1)} 小时累计阅读`
                    : "总阅读时长待同步",
              },
              {
                key: "days" as const,
                iconText: "天数",
                toneClass: "is-days",
                value: shown.days !== null ? String(shown.days) : "—",
                targetDigits: targets.days !== null ? String(targets.days).length : 0,
                unit: targets.days !== null ? "天" : "",
                label: "活跃阅读天数",
              },
              {
                key: "avg" as const,
                iconText: "日均",
                toneClass: "is-avg",
                value: shown.avg !== null ? String(shown.avg) : "—",
                targetDigits: targets.avg !== null ? String(targets.avg).length : 0,
                unit: targets.avg !== null ? "分钟/日" : "",
                label: "本期日均专注时长",
              },
              {
                key: "books" as const,
                iconText: "书目",
                toneClass: "is-books",
                value: shown.books !== null ? String(shown.books) : "—",
                targetDigits: targets.books !== null ? String(targets.books).length : 0,
                unit: targets.books !== null ? "本" : "",
                label: "本期在读书目",
              },
            ];

            const bars: ChartBar[] = (data.buckets ?? []).map((bucket) => ({
              label: formatBucketLabel(bucket.key, data.mode),
              value: secondsToMinutes(bucket.readSeconds) ?? 0,
            }));

            const categories = data.categories ?? [];
            const maxCategoryMinutes = categories.reduce((acc, item) => {
              const m = secondsToMinutes(item.readSeconds) ?? 0;
              return m > acc ? m : acc;
            }, 0);

            return h("div", { class: "yuejian-feature yuejian-stats" }, [
              h("section", { class: "yuejian-stats__hero", "aria-label": "阅读足迹指标概览" }, [
                h("div", { class: "yuejian-stats__period-banner" }, [
                  h("h2", { class: "yuejian-stats__period-title" }, `${naturalPeriod} · 阅读概览`),
                  publication && publication.status !== "WITHDRAWN"
                    ? h(
                        "span",
                        { class: "yuejian-feature__hint" },
                        `${publicationStatusLabel(publication.status)} · 版本 ${publication.revision}`,
                      )
                    : null,
                ]),
                h(
                  "div",
                  { class: "yuejian-stats__metrics" },
                  metricCards.map((card) =>
                    h(
                      "article",
                      {
                        key: card.key,
                        class: "yuejian-stats__metric-card is-animated",
                      },
                      [
                        h(
                          "div",
                          {
                            class: `yuejian-stats__metric-icon ${card.toneClass}`,
                            "aria-hidden": "true",
                          },
                          card.iconText,
                        ),
                        h("div", { class: "yuejian-stats__metric-body" }, [
                          h("div", { class: "yuejian-stats__metric-value-row" }, [
                            h(
                              "span",
                              {
                                class: "yuejian-stats__metric-value yuejian-tabular-nums",
                                style:
                                  card.targetDigits > 0
                                    ? { "--stats-value-digits": String(card.targetDigits) }
                                    : undefined,
                              },
                              card.value,
                            ),
                            card.unit
                              ? h("span", { class: "yuejian-stats__metric-unit" }, card.unit)
                              : null,
                          ]),
                          h("span", { class: "yuejian-stats__metric-label" }, card.label),
                        ]),
                      ],
                    ),
                  ),
                ),
              ]),
              bars.length > 0
                ? h(BarChart, {
                    bars,
                    unit: "分钟",
                    title: "阅读时长分布",
                    summary: statsSummary(data),
                    ariaLabel: `${MODE_LABELS[data.mode]}阅读时长分布`,
                  })
                : h("section", { class: "yuejian-stats__chart-card" }, [
                    h("div", { class: "yuejian-stats__chart-head" }, [
                      h("h3", { class: "yuejian-stats__chart-title" }, "阅读时长分布"),
                    ]),
                    h("p", { class: "yuejian-feature__hint" }, "该周期暂无分桶明细数据。"),
                  ]),
              h("div", { class: "yuejian-stats__bottom" }, [
                h("section", { class: "yuejian-stats__chart-card", "aria-label": "本期书目" }, [
                  h("div", { class: "yuejian-stats__chart-head" }, [
                    h("h3", { class: "yuejian-stats__chart-title" }, "本期书目"),
                  ]),
                  data.readSummary && data.readSummary.length > 0
                    ? h(
                        "ul",
                        { class: "yuejian-stats__books" },
                        data.readSummary.map((item, index) => {
                          const metaText = formatReadSummaryMeta(item);
                          const readMinutes = secondsToMinutes(item.readSeconds);
                          const progress = clampProgress(item.progressPercent);
                          return h(
                            "li",
                            {
                              key: item.entryId || `read-summary-${index}`,
                              class: "yuejian-stats__book-item",
                            },
                            [
                              h("div", { class: "yuejian-stats__book-main" }, [
                                h(
                                  "span",
                                  { class: "yuejian-stats__book-title" },
                                  formatBookHeading(item.title),
                                ),
                                metaText
                                  ? h("span", { class: "yuejian-stats__book-meta" }, metaText)
                                  : null,
                              ]),
                              h("div", { class: "yuejian-stats__book-right" }, [
                                h(
                                  "span",
                                  {
                                    class: "yuejian-stats__book-duration yuejian-tabular-nums",
                                  },
                                  readMinutes !== null ? `阅读 ${readMinutes} 分钟` : "时长待同步",
                                ),
                                progress !== null
                                  ? h(
                                      "div",
                                      {
                                        class: "yuejian-stats__mini-progress",
                                        "aria-hidden": "true",
                                      },
                                      [h("span", { style: { width: `${progress}%` } })],
                                    )
                                  : null,
                              ]),
                            ],
                          );
                        }),
                      )
                    : h("p", { class: "yuejian-feature__hint" }, "该周期暂无在读书目明细。"),
                ]),
                h(
                  "section",
                  { class: "yuejian-stats__chart-card", "aria-label": "分类时长分布" },
                  [
                    h("div", { class: "yuejian-stats__chart-head" }, [
                      h("h3", { class: "yuejian-stats__chart-title" }, "分类时长分布"),
                    ]),
                    categories.length > 0
                      ? h(
                          "ul",
                          { class: "yuejian-stats__categories" },
                          categories.map((category) => {
                            const catMinutes = secondsToMinutes(category.readSeconds) ?? 0;
                            const pct =
                              maxCategoryMinutes > 0 && catMinutes > 0
                                ? Math.max(4, Math.round((catMinutes / maxCategoryMinutes) * 100))
                                : 0;
                            return h(
                              "li",
                              { key: category.category, class: "yuejian-stats__cat-item" },
                              [
                                h("div", { class: "yuejian-stats__cat-head" }, [
                                  h("strong", {}, category.category),
                                  h(
                                    "span",
                                    { class: "yuejian-stats__cat-meta yuejian-tabular-nums" },
                                    `${catMinutes} 分钟 · ${category.readCount} 次`,
                                  ),
                                ]),
                                h("div", { class: "yuejian-stats__cat-track" }, [
                                  h("span", {
                                    class: "yuejian-stats__cat-fill",
                                    style: { width: `${pct}%` },
                                  }),
                                ]),
                              ],
                            );
                          }),
                        )
                      : h("p", { class: "yuejian-feature__hint" }, "该周期暂无分类分布数据。"),
                  ],
                ),
              ]),
            ]);
          },
        }),
      ]);
    };
  },
});
