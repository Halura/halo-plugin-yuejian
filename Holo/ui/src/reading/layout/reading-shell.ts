// 阅读栏目页面基础布局（页面壳）。
// 结构依据 DEVELOPMENT_PLAN.md §6.1/§6.2：顶部标签导航 + 主区 + 右栏（手机端右栏下移）；
// 页面标题「阅读」与副标题由服务端模板渲染（templates/yuejian.html），此处不重复。
import { defineComponent, h, type PropType } from "vue";

import { TabNav, type ReadingTab } from "../components/tab-nav";

export const SHELL_CLASS = "yuejian-shell";

export const ReadingShell = defineComponent({
  name: "YuejianReadingShell",
  props: {
    tabs: { type: Array as PropType<ReadingTab[]>, required: true },
    active: { type: String, required: true },
    /** 右栏无障碍名称；右栏为空时不渲染。 */
    asideLabel: { type: String, default: "辅助信息" },
  },
  emits: {
    "update:active": (key: string) => typeof key === "string" && key.length > 0,
  },
  setup(props, { emit, slots }) {
    return () => {
      const asideNodes = slots.aside?.();
      const hasAside = Boolean(asideNodes && asideNodes.length > 0);
      return h(
        "div",
        {
          class: [
            SHELL_CLASS,
            hasAside ? `${SHELL_CLASS}--has-aside` : null,
          ]
            .filter(Boolean)
            .join(" "),
        },
        [
          h(TabNav, {
            tabs: props.tabs,
            active: props.active,
            "onUpdate:active": (key: string) => emit("update:active", key),
          }),
          h(
            "div",
            {
              class: [
                `${SHELL_CLASS}__body`,
                hasAside ? `${SHELL_CLASS}__body--has-aside` : null,
              ]
                .filter(Boolean)
                .join(" "),
            },
            [
              h(
                "div",
                {
                  class: `${SHELL_CLASS}__main`,
                  role: "tabpanel",
                  id: `yuejian-panel-${props.active}`,
                  "aria-labelledby": `yuejian-tab-${props.active}`,
                  tabindex: "-1",
                },
                slots.default?.(),
              ),
              hasAside
                ? h(
                    "aside",
                    { class: `${SHELL_CLASS}__aside`, "aria-label": props.asideLabel },
                    asideNodes,
                  )
                : null,
            ],
          ),
        ],
      );
    };
  },
});
