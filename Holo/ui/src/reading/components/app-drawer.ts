// 侧边抽屉（通用展示组件）。
// 无障碍依据 DEVELOPMENT_PLAN.md §6.3：抽屉具备标题、焦点约束、Escape 关闭、关闭后焦点恢复；
// 手机全屏、桌面为侧边面板。组件不 Teleport，避免逃出 .yuejian-root 样式作用域（§3.3）。
import {
  defineComponent,
  h,
  nextTick,
  ref,
  watch,
  type PropType,
} from "vue";

export const DRAWER_CLASS = "yuejian-drawer";

const FOCUSABLE_SELECTOR = [
  "a[href]",
  "button:not([disabled])",
  "input:not([disabled])",
  "select:not([disabled])",
  "textarea:not([disabled])",
  '[tabindex]:not([tabindex="-1"])',
].join(",");

let drawerSeq = 0;

export const AppDrawer = defineComponent({
  name: "YuejianAppDrawer",
  props: {
    open: { type: Boolean, required: true },
    title: { type: String, required: true },
    /** md = 桌面侧边面板宽度；lg = 更宽的详情面板。手机端两者都全屏（§6.2）。 */
    size: { type: String as PropType<"md" | "lg">, default: "md" },
  },
  emits: {
    close: () => true,
  },
  setup(props, { emit, slots }) {
    const panel = ref<HTMLElement | null>(null);
    let restoreTarget: HTMLElement | null = null;
    const titleId = `yuejian-drawer-title-${(drawerSeq += 1)}`;

    const focusableItems = (): HTMLElement[] => {
      const root = panel.value;
      if (!root) {
        return [];
      }
      // 只保留可见可聚焦项（getClientRects 为空说明未渲染或已隐藏）。
      return Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter(
        (item) => item.getClientRects().length > 0,
      );
    };

    watch(
      () => props.open,
      async (open) => {
        if (open) {
          // 记录打开前的焦点来源，关闭后还原（§6.3）。
          restoreTarget =
            typeof document !== "undefined"
              ? (document.activeElement as HTMLElement | null)
              : null;
          await nextTick();
          const [first] = focusableItems();
          (first ?? panel.value)?.focus();
        } else {
          restoreTarget?.focus?.();
          restoreTarget = null;
        }
      },
    );

    const onKeydown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.stopPropagation();
        emit("close");
        return;
      }
      if (event.key !== "Tab") {
        return;
      }
      const items = focusableItems();
      if (items.length === 0) {
        event.preventDefault();
        panel.value?.focus();
        return;
      }
      const first = items[0];
      const last = items[items.length - 1];
      const active = document.activeElement as HTMLElement | null;
      if (event.shiftKey && (active === first || active === panel.value)) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && active === last) {
        event.preventDefault();
        first.focus();
      }
    };

    return () => {
      if (!props.open) {
        return null;
      }
      return h(
        "div",
        { class: DRAWER_CLASS, onKeydown },
        [
          h("div", {
            class: `${DRAWER_CLASS}__scrim`,
            "aria-hidden": "true",
            onClick: () => emit("close"),
          }),
          h(
            "section",
            {
              ref: (element: unknown) => {
                panel.value = (element as HTMLElement | null) ?? null;
              },
              class: [`${DRAWER_CLASS}__panel`, `${DRAWER_CLASS}__panel--${props.size}`],
              role: "dialog",
              "aria-modal": "true",
              "aria-labelledby": titleId,
              tabindex: "-1",
            },
            [
              h("header", { class: `${DRAWER_CLASS}__header` }, [
                h("h2", { class: `${DRAWER_CLASS}__title`, id: titleId }, props.title),
                h(
                  "button",
                  {
                    type: "button",
                    class: `${DRAWER_CLASS}__close`,
                    "aria-label": "关闭",
                    onClick: () => emit("close"),
                  },
                  "关闭",
                ),
              ]),
              h("div", { class: `${DRAWER_CLASS}__body` }, slots.default?.()),
            ],
          ),
        ],
      );
    };
  },
});
