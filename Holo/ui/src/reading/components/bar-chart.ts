// 阅读足迹垂直柱状图（通用展示组件，UI-R2 / t7）。
// 无障碍依据 DEVELOPMENT_PLAN.md §6.3：图表附文字摘要；颜色不是唯一状态提示；真实 0 显示 0。
// 只渲染调用方传入的桶数据，不做单位换算、不补齐缺失桶、不请求接口（§6.2「阅读足迹」）。
import { defineComponent, h, type PropType } from "vue";

export interface ChartBar {
  label: string;
  value: number;
}

export const BAR_CHART_CLASS = "yuejian-chart";

export const BarChart = defineComponent({
  name: "YuejianBarChart",
  props: {
    bars: { type: Array as PropType<ChartBar[]>, required: true },
    /** 数值单位后缀（例如「分钟」），仅用于展示与读屏文案。 */
    unit: { type: String, default: "" },
    /** 文字摘要：图表存在的必要条件（§6.3）。 */
    summary: { type: String, default: "" },
    ariaLabel: { type: String, default: "阅读时长分布" },
    title: { type: String, default: "阅读时长分布" },
  },
  setup(props) {
    return () => {
      const max = props.bars.reduce(
        (acc, bar) => (Number.isFinite(bar.value) && bar.value > acc ? bar.value : acc),
        0,
      );
      const bucketCount = Math.max(props.bars.length, 1);

      return h(
        "figure",
        {
          class: `${BAR_CHART_CLASS} yuejian-stats__chart-card`,
          role: "group",
          "aria-label": props.ariaLabel,
        },
        [
          props.title || props.unit
            ? h("div", { class: "yuejian-stats__chart-head" }, [
                props.title
                  ? h("h3", { class: "yuejian-stats__chart-title" }, props.title)
                  : null,
                props.unit
                  ? h("span", { class: "yuejian-stats__chart-unit" }, `单位：${props.unit}`)
                  : null,
              ])
            : null,
          h(
            "div",
            {
              class: "yuejian-stats__chart-columns",
              style: { "--stats-bucket-count": String(bucketCount) },
            },
            props.bars.map((bar) => {
              const value = Number.isFinite(bar.value) && bar.value > 0 ? bar.value : 0;
              // 真实 0 显示 0 高度；非 0 值保底 6% 可视高度，避免极小正数完全不可见。
              const pct =
                max > 0 && value > 0 ? Math.max(6, Math.round((value / max) * 100)) : 0;
              const valueText = `${value}${props.unit}`;

              return h(
                "div",
                {
                  key: bar.label,
                  class: "yuejian-stats__chart-col",
                  role: "img",
                  "aria-label": `${bar.label} ${valueText}`,
                },
                [
                  h(
                    "span",
                    { class: "yuejian-stats__chart-val yuejian-tabular-nums" },
                    valueText,
                  ),
                  h("div", { class: "yuejian-stats__chart-track" }, [
                    h("div", {
                      class: [
                        "yuejian-stats__chart-fill",
                        "is-animated",
                        value <= 0 ? "is-zero" : "",
                      ]
                        .filter(Boolean)
                        .join(" "),
                      style: { height: `${pct}%` },
                    }),
                  ]),
                  h("span", { class: "yuejian-stats__chart-label" }, bar.label),
                ],
              );
            }),
          ),
          props.summary
            ? h(
                "figcaption",
                { class: `${BAR_CHART_CLASS}__summary yuejian-stats__chart-summary` },
                props.summary,
              )
            : null,
        ],
      );
    };
  },
});
