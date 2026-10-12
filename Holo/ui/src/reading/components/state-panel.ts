// 状态提示（通用展示组件）：加载中 / 空数据 / 失败可重试 / 中性说明。
// 只渲染传入的文案与回调，不预取任何数据（DEVELOPMENT_PLAN.md §6.2 各页面加载、空数据、失败态）。
import { defineComponent, h, type PropType, type VNodeChild } from "vue";

export type StatePanelVariant = "loading" | "empty" | "error" | "info";

export const STATE_PANEL_CLASS = "yuejian-state";

export const StatePanel = defineComponent({
  name: "YuejianStatePanel",
  props: {
    variant: {
      type: String as PropType<StatePanelVariant>,
      required: true,
    },
    title: { type: String, default: "" },
    description: { type: String, default: "" },
    /** 有值时渲染动作按钮（失败态为「重试」，空态可作其他主动作）。 */
    actionLabel: { type: String, default: "" },
    /** 加载态的骨架行数。 */
    rows: { type: Number, default: 3 },
  },
  emits: {
    action: () => true,
  },
  setup(props, { emit }) {
    return () => {
      const body: VNodeChild[] = [];

      if (props.variant === "loading") {
        for (let index = 0; index < props.rows; index += 1) {
          body.push(
            h("span", {
              key: `row-${index}`,
              class: `${STATE_PANEL_CLASS}__skeleton-row`,
              "aria-hidden": "true",
            }),
          );
        }
      }

      if (props.title) {
        body.push(h("p", { class: `${STATE_PANEL_CLASS}__title` }, props.title));
      }
      if (props.description) {
        body.push(
          h("p", { class: `${STATE_PANEL_CLASS}__description` }, props.description),
        );
      }
      if (props.actionLabel) {
        body.push(
          h(
            "button",
            {
              type: "button",
              class: `${STATE_PANEL_CLASS}__action`,
              onClick: () => emit("action"),
            },
            props.actionLabel,
          ),
        );
      }

      return h(
        "div",
        {
          class: [STATE_PANEL_CLASS, `${STATE_PANEL_CLASS}--${props.variant}`],
          // 加载中与空态用 status（非打断），失败用 alert（需要用户注意）。
          role: props.variant === "error" ? "alert" : "status",
          "aria-live": props.variant === "error" ? "assertive" : "polite",
          "aria-busy": props.variant === "loading" ? "true" : "false",
        },
        body,
      );
    };
  },
});
