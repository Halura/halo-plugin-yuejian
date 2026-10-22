// 私人笔记的发布 / 撤回流程（Branch B08 / T09）。
//
// 契约依据（全部来自 B02 冻结主干 + B03 切片）：
// - `POST O/publication-previews`（docs/openapi.yaml:955-1010）：预览不落盘，返回 `sourceHash`
//   与固定 warning（公开副本可能已被访客下载，撤回无法追回）。
// - `POST O/publications`（:1013-1073）：**已存在记录时返回 409 `VERSION_CONFLICT`**
//   （实现证据：`publication/PublicationService.java:116-126`）。
// - `PUT O/publications/{id}`（:1110-1170）：条件更新，会把 status 复位 `PUBLISHED`
//   并清空 `suspendReason`（`PublicationService.java:128-154`）→ 已撤回/已挂起的发布靠它恢复。
// - `DELETE O/publications/{id}`（:1172-1222）：撤回，成功 204 且**不删记录**。
//
// 来源语义（实现证据 `PublicationService.java:242-316`）：
// - `kind=BOOK` 的 `sourceRef` = 本地 `entryId`（`entries.fetch(ref)`），且要过公开核查；
// - `kind=ANNOTATION` 的 `sourceRef` = 标注稳定 ID，且**父书发布必须已存在且可见**，
//   否则 409 `PUBLICATION_BLOCKED` → 所以页面提供「先发布本书，再发布摘录」的顺序；
// - `kind=STATS` 的 `sourceRef` = 统计周期键 `periodKey`。

import {
  createPublication,
  listOwnerPublications,
  listPublicAnnotations,
  previewPublication,
  updatePublication,
  withdrawPublication,
  type OwnerContext,
} from "../../shared/api";
import type {
  PublicationKind,
  PublicationOptions,
  PublicationOwnerItem,
  PublicationPreview,
  PublicationReceipt,
} from "../../shared/contract";
import type { RequestToken } from "../../shared/http";

/** 发布索引键：`kind:sourceRef`（同一 sourceRef 在不同 kind 下是不同来源）。 */
export function publicationKey(kind: PublicationKind, sourceRef: string): string {
  return `${kind}:${sourceRef}`;
}

/** 把主人发布列表整理成 `kind:sourceRef → 记录` 的索引（同键取版本号更大的那条）。 */
export function buildPublicationIndex(
  items: readonly PublicationOwnerItem[],
): Map<string, PublicationOwnerItem> {
  const index = new Map<string, PublicationOwnerItem>();
  items.forEach((item) => {
    const key = publicationKey(item.kind, item.sourceRef);
    const current = index.get(key);
    if (!current || Number(item.revision) >= Number(current.revision)) {
      index.set(key, item);
    }
  });
  return index;
}

export type PublishPlan =
  | { action: "create" }
  | { action: "update"; publicationId: string; expectedRevision: string };

/**
 * 决定本次发布走「首次创建」还是「条件更新」。
 *
 * 规则：来源**已有任何状态的发布记录**（含 `WITHDRAWN`/`SUSPENDED`）就必须走条件更新——
 * 首次发布会 409（记录已存在），而 PUT 同时承担「恢复发布」语义。
 * 纯函数，便于验证；页面不得绕过它直接调 `createPublication`。
 */
export function planPublish(existing: PublicationOwnerItem | undefined): PublishPlan {
  if (!existing) {
    return { action: "create" };
  }
  return {
    action: "update",
    publicationId: existing.publicationId,
    expectedRevision: existing.revision,
  };
}

export interface PublishOutcome {
  receipt: PublicationReceipt;
  action: "create" | "update";
  /** 预览返回的固定提示（撤回无法追回等），必须展示给用户。 */
  warning: string;
}

/** 发布流程：预览（取 sourceHash）→ 首次发布 / 条件更新。 */
export async function publishSource(
  kind: PublicationKind,
  sourceRef: string,
  options: PublicationOptions,
  owner: OwnerContext,
  existing: PublicationOwnerItem | undefined,
  token?: RequestToken,
): Promise<PublishOutcome> {
  const preview = await previewSource(kind, sourceRef, options, owner, token);
  return commitPublish(kind, sourceRef, options, preview, owner, existing, token);
}

/**
 * 预览（不落盘）：取 `sourceHash` 与**逐字段快照**，供确认界面列出“将公开什么”。
 *
 * F01：发布必须“先预览、用户确认、再提交”，所以把原来的 preview+commit 拆开，
 * 确认界面展示的就是服务端真实快照（含 progressPercent/readingState 是否在列）。
 */
export async function previewSource(
  kind: PublicationKind,
  sourceRef: string,
  options: PublicationOptions,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<PublicationPreview> {
  const { data } = await previewPublication({ kind, sourceRef, options }, owner, token);
  return data;
}

/** 提交已预览过的发布：首次创建 / 条件更新（回填预览的 sourceHash）。不自动重试 409。 */
export async function commitPublish(
  kind: PublicationKind,
  sourceRef: string,
  options: PublicationOptions,
  preview: PublicationPreview,
  owner: OwnerContext,
  existing: PublicationOwnerItem | undefined,
  token?: RequestToken,
): Promise<PublishOutcome> {
  const plan = planPublish(existing);
  const shared = {
    kind,
    sourceRef,
    options,
    expectedSourceHash: preview.sourceHash,
  };
  const created =
    plan.action === "create"
      ? await createPublication({ ...shared, expectedRevision: null }, owner, token)
      : await updatePublication(
          plan.publicationId,
          { ...shared, expectedRevision: plan.expectedRevision },
          owner,
          token,
        );
  return { receipt: created.data, action: plan.action, warning: preview.warning };
}

/** BOOK 发布时可选的“进度”字段：勾选与取消直接影响匿名响应是否包含它们。 */
export const BOOK_PROGRESS_PUBLIC_FIELDS = ["progressPercent", "readingState"] as const;

const PUBLIC_FIELD_LABELS: Record<string, string> = {
  title: "书名",
  author: "作者",
  coverUrl: "封面地址",
  category: "分类",
  intro: "简介",
  publisher: "出版方",
  sourceFetchedAt: "来源抓取时间",
  publishedAt: "发布时间",
  readingState: "阅读状态",
  progressPercent: "阅读进度（%）",
  kind: "类型",
  text: "正文",
  abstract: "摘要",
  chapterTitle: "章节",
  mode: "周期类型",
  periodStart: "周期开始",
  periodEnd: "周期结束",
  totalReadSeconds: "总阅读秒数",
  readDays: "阅读天数",
};

/** 字段中文名；未登记的新字段直接显示原键名，避免确认界面漏字段。 */
export function publicFieldLabel(key: string): string {
  return PUBLIC_FIELD_LABELS[key] ?? key;
}

/** 把预览快照压成「字段 → 展示值」列表，用于发布确认界面逐项列出将公开的内容。 */
export function describePublicSnapshot(
  snapshot: Record<string, unknown>,
): Array<{ key: string; label: string; value: string }> {
  return Object.entries(snapshot).map(([key, value]) => ({
    key,
    label: publicFieldLabel(key),
    value: formatPublicValue(value),
  }));
}

function formatPublicValue(value: unknown): string {
  if (value === null || value === undefined) {
    return "（空）";
  }
  const text = typeof value === "string" ? value : JSON.stringify(value);
  return text.length > 80 ? `${text.slice(0, 80)}…` : text;
}

/** 撤回发布（204，不删记录）。 */
export async function withdrawPublished(
  publicationId: string,
  revision: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<void> {
  await withdrawPublication(publicationId, revision, owner, token);
}

/** 发布索引每页条数（服务端 size 上限 100）。 */
const PUBLICATION_INDEX_PAGE_SIZE = 100;
/** 分页读全的防御性上限（1800 条）；超过说明数据异常，不静默当成“读完了”。 */
const PUBLICATION_INDEX_MAX_PAGES = 18;

/** 拉取主人发布索引（页面用；`kind` 为 undefined 时取全部）。
 *
 * F01：必须**分页读全**。旧实现只读 `size: 100` 的第一页，发布记录超过 100 条时，
 * 第 101 条以后会被当成“不存在”而走首次发布 → 必然 409 VERSION_CONFLICT。
 */
export async function loadPublicationIndex(
  owner: OwnerContext,
  kind: PublicationKind | undefined,
  token?: RequestToken,
): Promise<Map<string, PublicationOwnerItem>> {
  const items: PublicationOwnerItem[] = [];
  let page = 1;
  for (let guard = 0; guard < PUBLICATION_INDEX_MAX_PAGES; guard += 1) {
    const { data } = await listOwnerPublications(
      { kind, page, size: PUBLICATION_INDEX_PAGE_SIZE },
      owner,
      token,
    );
    items.push(...data.items);
    if (data.items.length === 0 || items.length >= data.total) {
      break;
    }
    page += 1;
  }
  return buildPublicationIndex(items);
}

/**
 * 访客当前能看到哪些已发布摘录（P 组匿名只读）。
 *
 * 主人页面调用它是**允许**的（P 组零门禁、且不含主人数据）；目的是让「发布后主人视图与
 * 访客视图状态一致」「撤回后访客不再可见」在同一屏里可观察，而不是靠口头承诺。
 * 访客页面本身只调用 P 组接口，不调用本函数的主人侧部分。
 */
export async function loadPublicAnnotationIds(token?: RequestToken): Promise<Set<string>> {
  const { data } = await listPublicAnnotations({ size: 100 }, token);
  return new Set(data.items.map((item) => item.publicationId));
}

/** 把发布错误码翻译成可操作的中文提示（空字符串表示用服务端原文即可）。 */
export function publicationErrorHint(code: string | null): string {
  switch (code) {
    case "PUBLICATION_BLOCKED":
      // F01：不再把所有阻断都归因为“父书未发布”。具体原因看服务端 message
      // （“先发布父书”只是其中一种），这里只指向通用操作区，不解析任何中文文本做业务判断。
      return "具体原因见上方服务端消息。可到「发布操作区」检查：父书是否已发布、来源是否仍在书架且非私密、完整书架核查是否已成功且未过期。";
    case "NOT_FOUND":
      return "来源不存在：请先同步书架/笔记后再试。";
    case "VERSION_CONFLICT":
      return "发布记录已被其他窗口改动：页面会重新加载最新版本，请再次确认后重试。";
    case "SOURCE_CHANGED":
      return "来源内容已变化：请重新预览后再发布。";
    case "SAFE_MODE":
      return "站点公开地址未配置（safeMode），所有写操作被服务端拒绝。";
    case "CSRF_REJECTED":
      return "写保护校验未通过（CSRF/Origin），请刷新页面后重试。";
    default:
      return "";
  }
}

/** 发布状态的中文短标签。 */
export function publicationStatusLabel(status: PublicationOwnerItem["status"]): string {
  switch (status) {
    case "PUBLISHED":
      return "已发布";
    case "SUSPENDED":
      return "已挂起";
    case "WITHDRAWN":
      return "已撤回";
    default:
      return status;
  }
}
