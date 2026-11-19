// 标签导航（通用展示组件）。
// 只负责展示与键盘交互，不认识任何业务数据；标签集合由调用方传入。
// 无障碍依据 DEVELOPMENT_PLAN.md §6.3：标签页可用方向键切换。
import {
  defineComponent,
  getCurrentInstance,
  h,
  nextTick,
  onBeforeUnmount,
  onBeforeUpdate,
  onMounted,
  ref,
  watch,
  type PropType,
} from "vue";

export interface ReadingTab {
  /** 稳定标识，用于 ?tab=<key> 与面板 id；不得放笔记内容或原始搜索词（§6.3）。 */
  key: string;
  label: string;
  /** 可选的计数徽标；0 不展示，避免出现「0」噪声。 */
  count?: number;
}

export const TAB_NAV_CLASS = "yuejian-tabs";

export const TabNav = defineComponent({
  name: "YuejianTabNav",
  props: {
    tabs: { type: Array as PropType<ReadingTab[]>, required: true },
    active: { type: String, required: true },
    label: { type: String, default: "阅读栏目分区" },
  },
  emits: {
    "update:active": (key: string) => typeof key === "string" && key.length > 0,
  },
  setup(props, { emit }) {
    const tablistRef = ref<HTMLElement | null>(null);
    const items: (HTMLButtonElement | null)[] = [];
    const indicatorLeft = ref(0);
    const indicatorWidth = ref(0);
    const indicatorReady = ref(false);
    const canScrollLeft = ref(false);
    const canScrollRight = ref(false);
    let resizeObserver: ResizeObserver | null = null;
    let resizeListenerAttached = false;

    const syncScrollState = () => {
      const el = tablistRef.value;
      if (
        !el ||
        typeof el.scrollWidth !== "number" ||
        typeof el.clientWidth !== "number" ||
        typeof el.scrollLeft !== "number"
      ) {
        canScrollLeft.value = false;
        canScrollRight.value = false;
        return;
      }
      const maxScroll = el.scrollWidth - el.clientWidth;
      if (maxScroll <= 1) {
        canScrollLeft.value = false;
        canScrollRight.value = false;
        return;
      }
      canScrollLeft.value = el.scrollLeft > 1;
      canScrollRight.value = el.scrollLeft < maxScroll - 1;
    };

    const ensureActiveVisible = (activeEl: HTMLButtonElement) => {
      const el = tablistRef.value;
      if (
        !el ||
        typeof el.scrollWidth !== "number" ||
        typeof el.clientWidth !== "number" ||
        typeof el.scrollLeft !== "number" ||
        el.scrollWidth <= el.clientWidth + 1 ||
        typeof activeEl.offsetLeft !== "number" ||
        typeof activeEl.offsetWidth !== "number"
      ) {
        return;
      }
      const itemLeft = activeEl.offsetLeft;
      const itemRight = itemLeft + activeEl.offsetWidth;
      const viewLeft = el.scrollLeft;
      const viewRight = viewLeft + el.clientWidth;
      const edgePad = 16;
      if (itemLeft < viewLeft + edgePad) {
        el.scrollLeft = Math.max(0, itemLeft - edgePad);
      } else if (itemRight > viewRight - edgePad) {
        el.scrollLeft = Math.min(
          el.scrollWidth - el.clientWidth,
          itemRight - el.clientWidth + edgePad,
        );
      }
    };

    const syncIndicator = (scrollActiveIntoView = false) => {
      const activeIndex = props.tabs.findIndex((tab) => tab.key === props.active);
      const activeEl = activeIndex >= 0 ? items[activeIndex] : null;
      if (!activeEl || typeof activeEl.offsetWidth !== "number" || activeEl.offsetWidth <= 0) {
        indicatorReady.value = false;
        syncScrollState();
        return;
      }
      if (scrollActiveIntoView) {
        ensureActiveVisible(activeEl);
      }
      indicatorLeft.value = activeEl.offsetLeft;
      indicatorWidth.value = activeEl.offsetWidth;
      indicatorReady.value = true;
      syncScrollState();
    };

    const scheduleIndicatorSync = (scrollActiveIntoView = false) => {
      void nextTick(() => syncIndicator(scrollActiveIntoView));
    };

    const onWindowResize = () => {
      syncIndicator(false);
    };

    if (getCurrentInstance()) {
      onBeforeUpdate(() => {
        items.length = 0;
      });

      onMounted(() => {
        scheduleIndicatorSync(true);
        if (typeof ResizeObserver !== "undefined" && tablistRef.value) {
          resizeObserver = new ResizeObserver(() => {
            syncIndicator(false);
          });
          resizeObserver.observe(tablistRef.value);
        }
        if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
          window.addEventListener("resize", onWindowResize);
          resizeListenerAttached = true;
        }
      });

      onBeforeUnmount(() => {
        resizeObserver?.disconnect();
        resizeObserver = null;
        if (
          resizeListenerAttached &&
          typeof window !== "undefined" &&
          typeof window.removeEventListener === "function"
        ) {
          window.removeEventListener("resize", onWindowResize);
          resizeListenerAttached = false;
        }
      });
    }

    watch(
      () => [props.active, props.tabs] as const,
      () => {
        scheduleIndicatorSync(true);
      },
      { flush: "post" },
    );

    const select = (key: string) => {
      if (key !== props.active) {
        emit("update:active", key);
      }
    };

    const focusByIndex = (index: number) => {
      const total = props.tabs.length;
      if (total === 0) {
        return;
      }
      const next = props.tabs[((index % total) + total) % total];
      items[props.tabs.indexOf(next)]?.focus();
      select(next.key);
    };

    const onKeydown = (event: KeyboardEvent, index: number) => {
      switch (event.key) {
        case "ArrowRight":
          event.preventDefault();
          focusByIndex(index + 1);
          break;
        case "ArrowLeft":
          event.preventDefault();
          focusByIndex(index - 1);
          break;
        case "Home":
          event.preventDefault();
          focusByIndex(0);
          break;
        case "End":
          event.preventDefault();
          focusByIndex(props.tabs.length - 1);
          break;
        default:
          break;
      }
    };

    return () =>
      h(
        "div",
        {
          ref: tablistRef,
          class: [
            TAB_NAV_CLASS,
            {
              "has-indicator": indicatorReady.value,
              "is-scrollable": canScrollLeft.value || canScrollRight.value,
              "can-scroll-left": canScrollLeft.value,
              "can-scroll-right": canScrollRight.value,
            },
          ],
          role: "tablist",
          "aria-label": props.label,
          onScroll: syncScrollState,
        },
        [
          ...props.tabs.map((tab, index) =>
            h(
              "button",
              {
                ref: (element: unknown) => {
                  items[index] = element ? (element as HTMLButtonElement) : null;
                },
                key: tab.key,
                type: "button",
                class: [
                  `${TAB_NAV_CLASS}__tab`,
                  { "is-active": tab.key === props.active },
                ],
                id: `yuejian-tab-${tab.key}`,
                role: "tab",
                "aria-selected": tab.key === props.active ? "true" : "false",
                "aria-controls": `yuejian-panel-${tab.key}`,
                // 走动式 tabindex：Tab 键进入当前选中项，方向键在组内移动。
                tabindex: tab.key === props.active ? 0 : -1,
                onClick: () => select(tab.key),
                onKeydown: (event: KeyboardEvent) => onKeydown(event, index),
              },
              [
                h("span", { class: `${TAB_NAV_CLASS}__label` }, tab.label),
                tab.count
                  ? h(
                      "span",
                      {
                        class: `${TAB_NAV_CLASS}__count`,
                        "aria-label": `共 ${tab.count} 项`,
                      },
                      String(tab.count),
                    )
                  : null,
              ],
            ),
          ),
          h("span", {
            key: "__indicator",
            class: `${TAB_NAV_CLASS}__indicator`,
            "aria-hidden": "true",
            style: indicatorReady.value
              ? {
                  width: `${indicatorWidth.value}px`,
                  transform: `translate3d(${indicatorLeft.value}px, 0, 0)`,
                }
              : undefined,
          }),
          props.tabs.length > 0
            ? h("span", {
                key: "__scroll-hint",
                class: `${TAB_NAV_CLASS}__scroll-hint`,
                "aria-hidden": "true",
              })
            : null,
        ],
      );
  },
});
