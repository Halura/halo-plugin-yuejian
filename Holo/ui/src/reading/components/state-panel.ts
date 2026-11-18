// 状态提示（通用展示组件）：加载中 / 空数据 / 失败可重试 / 中性说明。
// 只渲染传入的文案与回调，不预取任何数据（DEVELOPMENT_PLAN.md §6.2 各页面加载、空数据、失败态）。
//
// UI-R2（t2）：按 docs/design/ui-refresh 的四态骨架重做外观（图标 + 标题 + 说明 + 主动作），
// 但组件契约原样保留，旧页面与既有单测不受影响：
// - `STATE_PANEL_CLASS`（yuejian-state）与 `yuejian-state--{variant}` 修饰类名不变；
// - 加载态仍输出 `yuejian-state__skeleton-row` 骨架行；动作按钮仍为 `yuejian-state__action`；
// - role / aria-live / aria-busy 语义不变（失败用 alert + assertive，其余 status + polite）。
import { defineComponent, h, type PropType, type VNodeChild } from "vue";

export type StatePanelVariant = "loading" | "empty" | "error" | "info";

export const STATE_PANEL_CLASS = "yuejian-state";

/** 每个变体的线性图标路径（24×24 图元；纯装饰，aria-hidden；加载态改用骨架行）。 */
const VARIANT_ICON_PATHS: Record<StatePanelVariant, string | null> = {
  loading: null,
  // 空态：摊开的书页
  empty:
    "M4.5 6.5A2.5 2.5 0 0 1 7 4h12.5v13.5H7A2.5 2.5 0 0 0 4.5 20V6.5ZM4.5 17.5V6.5M8.5 8.5h7M8.5 12h4.5",
  // 失败：警示三角
  error: "M12 4.6 3.9 19h16.2L12 4.6ZM12 10.2v4.1M12 16.7h.01",
  // 说明：信息圆
  info: "M12 3.6a8.4 8.4 0 1 0 0 16.8 8.4 8.4 0 0 0 0-16.8ZM12 8.1h.01M11.1 11.4h.9v4.6h.9",
};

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

      // 加载态用骨架行表达「正在读取」，其余三态用一个线性图标做视觉锚点。
      const iconPath = VARIANT_ICON_PATHS[props.variant] ?? null;
      if (iconPath) {
        body.push(
          h(
            "svg",
            {
              key: "icon",
              class: `${STATE_PANEL_CLASS}__icon`,
              viewBox: "0 0 24 24",
              "aria-hidden": "true",
              focusable: "false",
              fill: "none",
              stroke: "currentColor",
              "stroke-width": "1.6",
              "stroke-linecap": "round",
              "stroke-linejoin": "round",
            },
            [h("path", { d: iconPath })],
          ),
        );
      }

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
        body.push(h("h3", { class: `${STATE_PANEL_CLASS}__title` }, props.title));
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
