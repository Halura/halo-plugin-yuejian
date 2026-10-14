// 阅读栏目标签集合（同一份定义供页面壳与后续接线复用）。
// 依据 DEVELOPMENT_PLAN.md §6.1：主人 5 个标签、访客 3 个标签。
// 身份判定必须来自服务端会话探测（B08 接线）；在探测完成前只允许使用访客集合，
// 不得把主人标签先渲染出来再由前端隐藏（§5.6 隐私与「不预取接口」）。
import type { ReadingTab } from "./components/tab-nav";

/** 访客可见标签：书架 / 摘录与想法 / 阅读足迹。 */
export const VISITOR_TABS: ReadingTab[] = [
  { key: "shelf", label: "书架" },
  { key: "excerpts", label: "摘录与想法" },
  { key: "stats", label: "阅读足迹" },
];

/** 主人标签：书架 / 私人笔记 / 划线与想法 / 阅读足迹 / 发现。 */
export const OWNER_TABS: ReadingTab[] = [
  { key: "shelf", label: "书架" },
  { key: "notes", label: "私人笔记" },
  { key: "annotations", label: "划线与想法" },
  { key: "stats", label: "阅读足迹" },
  { key: "discover", label: "发现" },
];

/** 主人与访客共用的标签键（用于地址栏 ?tab= 白名单校验）。 */
export const READING_TAB_KEYS: string[] = Array.from(
  new Set([...OWNER_TABS, ...VISITOR_TABS].map((tab) => tab.key)),
);
