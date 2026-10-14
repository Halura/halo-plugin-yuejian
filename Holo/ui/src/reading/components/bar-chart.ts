// 阅读足迹条形图（通用展示组件）。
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
  },
  setup(props) {
    return () => {
      const max = props.bars.reduce(
        (acc, bar) => (Number.isFinite(bar.value) && bar.value > acc ? bar.value : acc),
        0,
      );

      return h("figure", { class: BAR_CHART_CLASS, role: "group", "aria-label": props.ariaLabel }, [
        h(
          "ul",
          { class: `${BAR_CHART_CLASS}__bars` },
          props.bars.map((bar) =>
            h(
              "li",
              {
                key: bar.label,
                class: `${BAR_CHART_CLASS}__bar`,
              },
              [
                h("span", { class: `${BAR_CHART_CLASS}__bar-label` }, bar.label),
                h(
                  "span",
                  {
                    class: `${BAR_CHART_CLASS}__bar-track`,
                    role: "img",
                    "aria-label": `${bar.label} ${bar.value}${props.unit}`,
                  },
                  [
                    h("span", {
                      class: `${BAR_CHART_CLASS}__bar-fill`,
                      // max 为 0 时全部为 0 高度，但数值仍以文字呈现（真实 0 显示 0）。
                      style: { width: max > 0 ? `${(bar.value / max) * 100}%` : "0%" },
                    }),
                  ],
                ),
                h(
                  "span",
                  { class: `${BAR_CHART_CLASS}__bar-value` },
                  `${bar.value}${props.unit}`,
                ),
              ],
            ),
          ),
        ),
        props.summary
          ? h("figcaption", { class: `${BAR_CHART_CLASS}__summary` }, props.summary)
          : null,
      ]);
    };
  },
});
