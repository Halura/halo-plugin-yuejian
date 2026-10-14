// 前台阅读栏目入口（T08 页面基础层；数据接线属 B08 / T09）。
// 只做最小挂载：不请求任何接口、不读取任何凭据；样式限定在 .yuejian-root 作用域内。
//
// 服务端模板（src/main/resources/templates/yuejian.html）提供 .yuejian-root 容器与页面
// 标题区，本入口只负责把页面壳挂到 [data-yuejian-root] 上。
import { createApp, h, ref } from "vue";

import { StatePanel } from "./components/state-panel";
import { ReadingShell } from "./layout/reading-shell";
import { VISITOR_TABS } from "./tabs";

import "./reading.css";

export const ROOT_CLASS = "yuejian-root";

// 组件与页面壳一并导出：B08 用它们拼装真实页面的各分区；本文件只提供无数据的骨架。
export { AppDrawer } from "./components/app-drawer";
export { BarChart } from "./components/bar-chart";
export { BookCard } from "./components/book-card";
export { ProgressBar } from "./components/progress-bar";
export { StatePanel } from "./components/state-panel";
export { TabNav } from "./components/tab-nav";
export { ReadingShell } from "./layout/reading-shell";
export { OWNER_TABS, READING_TAB_KEYS, VISITOR_TABS } from "./tabs";
export type { ReadingTab } from "./components/tab-nav";
export type { StatePanelVariant } from "./components/state-panel";
export type { ChartBar } from "./components/bar-chart";

/**
 * 挂载阅读栏目骨架。
 *
 * 默认只渲染访客可见的标签集合与空状态（§6.1「空公开站点」文案）；主人标签必须在 B08
 * 完成会话探测后由调用方传入，避免未探测身份就先渲染主人入口。
 *
 * @returns 实际挂载的元素个数（0 表示页面上没有挂载点，属正常情况）。
 */
export function mountReadingApp(selector = "[data-yuejian-root]"): number {
  const targets = document.querySelectorAll<HTMLElement>(selector);

  targets.forEach((element) => {
    element.classList.add(ROOT_CLASS);
    const active = ref(VISITOR_TABS[0]?.key ?? "shelf");

    createApp({
      render: () =>
        h(
          ReadingShell,
          {
            tabs: VISITOR_TABS,
            active: active.value,
            "onUpdate:active": (key: string) => {
              active.value = key;
            },
          },
          {
            default: () =>
              h(StatePanel, {
                variant: "empty",
                title: "这里还没有公开的阅读记录",
              }),
          },
        ),
    }).mount(element);
  });

  return targets.length;
}

if (typeof window !== "undefined") {
  if (document.readyState === "loading") {
    window.addEventListener("DOMContentLoaded", () => mountReadingApp());
  } else {
    mountReadingApp();
  }
}
