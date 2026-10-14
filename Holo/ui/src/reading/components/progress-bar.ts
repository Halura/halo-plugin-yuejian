// 进度条（通用展示组件）。
// 无障碍依据 DEVELOPMENT_PLAN.md §6.3：进度条有可读百分比，颜色不是唯一状态提示；
// 数据模型里 progressPercent 可为 null（未提供），此时不伪造 0（§4.2）。
import { defineComponent, h, type PropType } from "vue";

export const PROGRESS_CLASS = "yuejian-progress";

export const ProgressBar = defineComponent({
  name: "YuejianProgressBar",
  props: {
    /** null = 上游未提供进度；undefined 由调用方决定是否渲染本组件。 */
    percent: { type: Number as PropType<number | null>, default: null },
    label: { type: String, default: "阅读进度" },
  },
  setup(props) {
    return () => {
      const known = typeof props.percent === "number";
      const clamped = known
        ? Math.min(100, Math.max(0, Math.round(props.percent as number)))
        : 0;

      return h(
        "div",
        { class: PROGRESS_CLASS },
        [
          h(
            "div",
            {
              class: `${PROGRESS_CLASS}__track`,
              role: "progressbar",
              "aria-label": props.label,
              "aria-valuemin": "0",
              "aria-valuemax": "100",
              ...(known ? { "aria-valuenow": String(clamped) } : {}),
            },
            known
              ? [
                  h("span", {
                    class: `${PROGRESS_CLASS}__bar`,
                    style: { width: `${clamped}%` },
                  }),
                ]
              : [],
          ),
          h(
            "span",
            { class: `${PROGRESS_CLASS}__value` },
            known ? `${clamped}%` : "进度未知",
          ),
        ],
      );
    };
  },
});
