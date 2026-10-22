// 前台阅读栏目入口（T08 页面基础层 + B08/T09 接线 + F04 独立详情路由）。
//
// 本文件的职责边界：
// - 挂载页面壳到服务端模板（src/main/resources/templates/yuejian.html）提供的
//   [data-yuejian-root] 容器上；样式限定在 .yuejian-root 作用域内。
// - **路由骨架**：地址栏 `?tab=` 白名单校验（复用 `READING_TAB_KEYS`），非法/越权
//   回落合法默认值；访客身份下绝不落到主人标签。
// - **独立详情路由（F04）**：支持 `/reading?tab=shelf&entry=<entryId>` 与
//   `/reading?tab=shelf&publication=<publicationId>` 独立全页视图。
//   标签切换清除 entry/publication 详情参数；popstate 重新解析完整路由。
// - **身份**：只经 `probeReadingIdentity()`（`GET O/session`）判定；探测完成前只渲染
//   `VISITOR_TABS`，绝不先渲染主人标签再由前端隐藏。
import { createApp, h, ref, shallowRef } from "vue";

import type { ReadingTab } from "./components/tab-nav";
import { parseReadingRoute, type ReadingRoute } from "./features/book-detail-page";
import { ReadingPanel } from "./features/panel";
import { ReadingShell } from "./layout/reading-shell";
import { resolveReadingTabKey, VISITOR_TABS, OWNER_TABS } from "./tabs";
import { RequestSequencer } from "../shared/http";
import { probeReadingIdentity, type ReadingSession } from "../shared/session";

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
export { BookDetailPage, buildBookDetailUrl, isValidIdentifier, parseReadingRoute } from "./features/book-detail-page";
export type { ReadingTab } from "./components/tab-nav";
export type { StatePanelVariant } from "./components/state-panel";
export type { ChartBar } from "./components/bar-chart";
export type { ReadingRoute } from "./features/book-detail-page";

/**
 * 身份结论的唯一来源暴露给页面层：页面层不得自行读 Cookie/全局变量判定身份，
 * 一律使用本函数（内部即 `GET O/session`，探测失败按访客处理）。
 */
export { probeReadingIdentity } from "../shared/session";
export type { ReadingIdentity, ReadingSession } from "../shared/session";

/** 地址栏标签参数名。 */
const TAB_QUERY_KEY = "tab";

/** 会话探测在 `RequestSequencer` 里的 key（同 key 新请求会取消旧请求）。 */
const IDENTITY_KEY = "identity";

function readTabFromLocation(): string | null {
  if (typeof window === "undefined") {
    return null;
  }
  return new URLSearchParams(window.location.search).get(TAB_QUERY_KEY);
}

/**
 * 把当前标签写回地址栏，保证「刷新后仍停在同一标签」。
 * 用 `replaceState` 而不是 `pushState`：切标签不该在浏览器历史里堆条目。
 * 切换标签时同时清除不适用的详情参数（entry / publication），符合 F04 §6.1 契约。
 */
function writeTabToLocation(key: string): void {
  if (typeof window === "undefined") {
    return;
  }
  const url = new URL(window.location.href);
  url.searchParams.set(TAB_QUERY_KEY, key);
  url.searchParams.delete("entry");
  url.searchParams.delete("publication");
  window.history.replaceState(window.history.state, "", url);
}

/**
 * 挂载阅读栏目骨架并接线身份/标签。
 *
 * 行为：先用 `VISITOR_TABS` 渲染（访客可见），随后异步探测会话；确认主人后换成
 * `OWNER_TABS`，并按主人集合重新解析地址栏里的 `?tab=`（探测前不被主人标签影响）。
 *
 * @returns 实际挂载的元素个数（0 表示页面上没有挂载点，属正常情况）。
 */
export function mountReadingApp(selector = "[data-yuejian-root]"): number {
  const targets = document.querySelectorAll<HTMLElement>(selector);

  targets.forEach((element) => {
    mountReadingPage(element);
  });

  return targets.length;
}

function mountReadingPage(element: HTMLElement): void {
  element.classList.add(ROOT_CLASS);

  // 探测完成前：只可能是访客集合。
  const tabs = shallowRef<ReadingTab[]>(VISITOR_TABS);
  const active = ref(resolveReadingTabKey(readTabFromLocation(), VISITOR_TABS));
  const currentRoute = ref<ReadingRoute>(
    parseReadingRoute(typeof window !== "undefined" ? window.location.search : ""),
  );
  // 会话结论：null（未探测完成）= 访客视图；探测完成后交给页面面板。
  const session = shallowRef<ReadingSession | null>(null);
  const sequencer = new RequestSequencer();

  const select = (key: string) => {
    // 按**当前身份**的集合收紧：访客点不出主人标签，URL 里塞进去也会被回落。
    const resolved = resolveReadingTabKey(key, tabs.value);
    active.value = resolved;
    writeTabToLocation(resolved);
    currentRoute.value = parseReadingRoute(
      typeof window !== "undefined" ? window.location.search : `tab=${resolved}`,
    );
  };

  createApp({
    render: () =>
      h(
        ReadingShell,
        {
          tabs: tabs.value,
          active: active.value,
          "onUpdate:active": select,
        },
        {
          // 页面路由与独立详情视图接线（F04）：面板接收探测结果与当前路由。
          default: () =>
            h(ReadingPanel, {
              active: active.value,
              session: session.value,
              route: currentRoute.value,
              onNavigate: (nextRoute: ReadingRoute) => {
                currentRoute.value = nextRoute;
                active.value = resolveReadingTabKey(nextRoute.tab, tabs.value);
              },
            }),
        },
      ),
  }).mount(element);

  // 浏览器前进/后退：重新解析地址栏与完整路由（仍受当前身份集合约束）。
  window.addEventListener("popstate", () => {
    active.value = resolveReadingTabKey(readTabFromLocation(), tabs.value);
    currentRoute.value = parseReadingRoute(
      typeof window !== "undefined" ? window.location.search : "",
    );
  });

  const token = sequencer.begin(IDENTITY_KEY);
  probeReadingIdentity(token)
    .then((probed) => {
      // 慢响应/已被取消：丢弃，不写界面也不换标签集合。
      if (!sequencer.isCurrent(IDENTITY_KEY, token)) {
        return;
      }
      sequencer.finish(IDENTITY_KEY, token);
      // 身份结论交给页面面板（唯一身份来源；面板不得二次探测）。
      session.value = probed;
      if (probed.identity !== "owner") {
        return;
      }
      tabs.value = OWNER_TABS;
      // 主人标签此刻才允许生效（例如访客访问 ?tab=notes 时探测前落在「书架」）。
      active.value = resolveReadingTabKey(readTabFromLocation(), OWNER_TABS);
      currentRoute.value = parseReadingRoute(
        typeof window !== "undefined" ? window.location.search : "",
      );
    })
    .catch(() => {
      // 取消（页面离开/被新探测取代）或异常：保持访客视图。
    });
}

if (typeof window !== "undefined") {
  if (document.readyState === "loading") {
    window.addEventListener("DOMContentLoaded", () => mountReadingApp());
  } else {
    mountReadingApp();
  }
}
