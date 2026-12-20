// 契约调用函数（Branch B08 / T09）。
//
// 每个函数都对应 `docs/openapi.yaml`（B02 冻结）或 `docs/openapi/branch-03.yaml`（B03 切片）
// 里**已声明**的一条路由；本文件不新增任何契约外调用（MERGE_PLAN.md B08 门禁项）。
// 主干没有 `operationId`（实测 `grep -c operationId docs/openapi.yaml` = 0），
// 所以每个函数用「METHOD + 组内路径」定位，并在注释里给出主干行号。
//
// 组约定（`docs/openapi.yaml:24-27`）：
// - `owner`（O 组）：只有主人身份可调用。本文件**所有** O 组函数都要求 `OwnerContext`
//   （见下）——访客拿不到它，因此访客页面在**类型层面**就无法调用主人数据接口
//   （BRANCH_PLAN.md B08 §红线）；写端点另用它带 `X-Yuejian-CSRF`。
// - `public`（P 组）：零门禁匿名只读，访客页只允许使用这一组。
// - `console`（C 组）：前台阅读页不使用，本文件不封装（无调用点 = 未调用）。
//
// 过时响应：所有函数都接受可选的 `RequestToken`（来自 `RequestSequencer.begin(key)`）。
// 取消/过时由调用方用 `sequencer.isCurrent(key, token)` 判定后丢弃结果。

import type {
  AnnotationPageData,
  ChapterCatalog,
  DiscoveryPageData,
  EntryDetailData,
  NoteDetail,
  NoteSummary,
  NotebookItem,
  OwnerSession,
  PageData,
  PrivateNoteImage,
  PrivateNotePatch,
  PublicAnnotation,
  PublicBook,
  PublicStats,
  PublicationCreateRequest,
  PublicationOwnerItem,
  PublicationPreview,
  PublicationPreviewRequest,
  PublicationReceipt,
  PublicationUpdateRequest,
  ReadingStatsData,
  ShelfItem,
  ShelfPageData,
  StatsMode,
  SyncRunCreated,
  SyncRunRequest,
  SyncRunView,
} from "./contract";
import {
  request,
  requestMultipart,
  requestText,
  requestVoid,
  type ApiEnvelope,
  type RequestToken,
  type TextResponse,
  YuejianApiError,
} from "./http";

/**
 * 主人能力凭证：**唯一**来源是 `GET O/session` 的 `data.csrfToken`
 * （探针见 `session.ts`；`docs/openapi.yaml:1386-1393` 的 `parameters/CsrfToken` 要求
 * 64 位十六进制）。插件写端点要求该 token 恒定时间比较；读端点虽不校验它，
 * 但仍要求本凭证，以便「访客不得调用 O 组」成为可静态检查的约束。
 */
export interface OwnerContext {
  readonly csrfToken: string;
}

/** 写端点请求头：`X-Yuejian-CSRF`（`Origin` 由浏览器自动带，客户端不可设置）。 */
function csrfHeaders(owner: OwnerContext): Record<string, string> {
  return { "X-Yuejian-CSRF": owner.csrfToken };
}

/**
 * 把裸十进制版本号格式化成 `If-Match` 值。
 * 契约要求 `^"[0-9]+"$`（`docs/openapi.yaml:878`、`:1177`），缺失 428、格式不符 400；
 * 这里提前拦住客户端自己写错的版本号，避免一次无意义的往返。
 */
export function formatIfMatch(revision: string): string {
  const bare = revision.trim().replace(/^"|"$/g, "");
  if (!/^[0-9]+$/.test(bare)) {
    throw new YuejianApiError({
      code: "VALIDATION_FAILED",
      status: 0,
      retryable: false,
      requestId: null,
      message: `版本号必须是十进制字符串（收到 ${JSON.stringify(revision)}）`,
    });
  }
  return `"${bare}"`;
}

function entryPath(entryId: string): string {
  return `/entries/${encodeURIComponent(entryId)}`;
}

function publicationPath(publicationId: string): string {
  return `/publications/${encodeURIComponent(publicationId)}`;
}

/* ============================================================ O 组：会话与同步 */

/** `GET O/session`（docs/openapi.yaml:56-85）——**唯一**身份探测入口；调用方是 `session.ts`。 */
export function getOwnerSession(token?: RequestToken): Promise<ApiEnvelope<OwnerSession>> {
  return request<OwnerSession>({ group: "owner", path: "/session", token });
}

/** `POST O/sync-runs`（docs/openapi.yaml:217-262）——202 + runId；同类作业在跑时 409 `SYNC_BUSY`。 */
export function submitSyncRun(
  body: SyncRunRequest,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<SyncRunCreated>> {
  return request<SyncRunCreated>({
    group: "owner",
    path: "/sync-runs",
    method: "POST",
    body,
    headers: csrfHeaders(owner),
    token,
  });
}

/** `GET O/sync-runs/{runId}`（docs/openapi.yaml:673-706）——轮询作业状态。 */
export function getSyncRun(
  runId: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<SyncRunView>> {
  return request<SyncRunView>({
    group: "owner",
    path: `/sync-runs/${encodeURIComponent(runId)}`,
    headers: csrfHeaders(owner),
    token,
  });
}

/* ============================================================ O 组：书架与条目 */

/** `GET O/shelf` 的查询参数（docs/openapi.yaml:282-289）。 */
export type ShelfQuery = {
  page?: number;
  size?: number;
  type?: ShelfItem["type"];
  /** 主干只声明 `type: string`（枚举未收紧）。 */
  status?: string;
  q?: string;
  sort?: "title" | "recent";
};

/** `GET O/shelf`（docs/openapi.yaml:276-312）。 */
export function listShelf(
  query: ShelfQuery,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<ShelfPageData>> {
  return request<ShelfPageData>({ group: "owner", path: "/shelf", query, headers: csrfHeaders(owner), token });
}

/** `GET O/entries/{entryId}`（docs/openapi.yaml:314-345）。 */
export function getEntry(
  entryId: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<EntryDetailData>> {
  return request<EntryDetailData>({
    group: "owner",
    path: entryPath(entryId),
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `GET O/entries/{entryId}/chapters`（docs/openapi.yaml:347-390）。
 * 主干把响应体声明为开放式对象（未写 `data/meta` 字面），实现经 `ApiResponses.ok` 统一包成
 * `{data,meta}`，因此这里按 `ApiEnvelope<ChapterCatalog>` 取用。
 * 非 BOOK 条目 422 `CAPABILITY_UNAVAILABLE`。
 */
export function listChapters(
  entryId: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<ChapterCatalog>> {
  return request<ChapterCatalog>({
    group: "owner",
    path: `${entryPath(entryId)}/chapters`,
    headers: csrfHeaders(owner),
    token,
  });
}

/** `GET O/entries/{entryId}/annotations` 的查询参数（docs/openapi.yaml:401-405）。 */
export type EntryAnnotationQuery = {
  kind?: "HIGHLIGHT" | "THOUGHT" | "BOOKMARK";
  page?: number;
  size?: number;
};

/** `GET O/entries/{entryId}/annotations`（docs/openapi.yaml:392-432）——kind 缺省 HIGHLIGHT。 */
export function listEntryAnnotations(
  entryId: string,
  query: EntryAnnotationQuery,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<AnnotationPageData>> {
  return request<AnnotationPageData>({
    group: "owner",
    path: `${entryPath(entryId)}/annotations`,
    query,
    headers: csrfHeaders(owner),
    token,
  });
}

/** `GET O/notebooks` 的查询参数（docs/openapi.yaml:438-442）。 */
export type NotebooksQuery = { page?: number; size?: number; q?: string };

/** `GET O/notebooks`（docs/openapi.yaml:434-463）。 */
export function listNotebooks(
  query: NotebooksQuery,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<NotebookItem>>> {
  return request<PageData<NotebookItem>>({
    group: "owner",
    path: "/notebooks",
    query,
    headers: csrfHeaders(owner),
    token,
  });
}

/** 四周期统计的合法 mode（contract.ts:277）。 */
const STATS_MODES: readonly StatsMode[] = ["weekly", "monthly", "annually", "overall"];

/**
 * F02：校验 `GET O/stats` 的 data 形状，返回第一个问题描述（`null` = 通过）。
 *
 * 背景：服务端曾把 Halo CR 模型直接交给统一信封，data 变成 `{metadata,spec}`；
 * 前端读 `data.periodKey` 得到 `undefined`，发布时 `sourceRef` 被 JSON.stringify 丢弃，
 * 服务端回 400 `sourceRef 不合法`。这里做**局部**运行时校验，不用类型断言放行，
 * 也不改成读 `data.spec`（那会把服务端违约固化下来）。
 */
export function statsDataIssue(data: unknown, expectedMode?: StatsMode): string | null {
  if (data === null || typeof data !== "object" || Array.isArray(data)) {
    return "缺少 data 对象";
  }
  const record = data as Record<string, unknown>;
  if ("spec" in record || "metadata" in record) {
    return "data 仍是 {metadata,spec} 嵌套结构，不是契约要求的平铺字段";
  }
  const mode = record.mode;
  if (typeof mode !== "string" || !STATS_MODES.includes(mode as StatsMode)) {
    return `data.mode 非法（${String(mode)}）`;
  }
  if (expectedMode !== undefined && mode !== expectedMode) {
    return `data.mode（${mode}）与请求的周期 ${expectedMode} 不一致`;
  }
  const periodKey = record.periodKey;
  if (typeof periodKey !== "string" || periodKey.trim() === "") {
    return "data.periodKey 缺失或不是非空字符串";
  }
  for (const key of ["totalReadSeconds", "readDays", "dayAverageReadSeconds"] as const) {
    const value = record[key];
    if (value !== undefined && value !== null && !Number.isInteger(value)) {
      return `data.${key} 必须是整数或 null`;
    }
  }
  for (const key of ["periodStart", "periodEnd", "fetchedAt"] as const) {
    const value = record[key];
    if (value !== undefined && value !== null && typeof value !== "string") {
      return `data.${key} 必须是字符串或 null`;
    }
  }
  for (const key of ["buckets", "readSummary", "categories"] as const) {
    const value = record[key];
    if (value !== undefined && value !== null && !Array.isArray(value)) {
      return `data.${key} 必须是数组或 null`;
    }
  }
  if (Array.isArray(record.buckets)) {
    for (const bucket of record.buckets) {
      if (bucket === null || typeof bucket !== "object") {
        return "data.buckets[] 必须是对象";
      }
      const item = bucket as Record<string, unknown>;
      if (typeof item.key !== "string") {
        return "data.buckets[].key 必须是字符串";
      }
      for (const key of ["readSeconds", "readCount"] as const) {
        const value = item[key];
        if (value !== undefined && value !== null && !Number.isInteger(value)) {
          return `data.buckets[].${key} 必须是整数或 null`;
        }
      }
    }
  }
  return null;
}

/** `GET O/stats`（docs/openapi.yaml:465-501）——mode 必填；该周期未同步时 404。 */
export async function getStats(
  mode: StatsMode,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<ReadingStatsData>> {
  const envelope = await request<ReadingStatsData>({
    group: "owner",
    path: "/stats",
    query: { mode },
    headers: csrfHeaders(owner),
    token,
  });
  const issue = statsDataIssue(envelope.data, mode);
  if (issue) {
    throw new YuejianApiError({
      code: "CLIENT_BAD_RESPONSE",
      status: 200,
      retryable: false,
      requestId: null,
      message: `统计响应结构不合法：${issue}。已禁用「发布本期统计」，请刷新或检查服务端版本。`,
    });
  }
  return envelope;
}

/* ============================================================ O 组：发现 */

/** `GET O/search`（docs/openapi.yaml:503-541）——q 必填 1—100 字；翻页用 `nextPageToken`。 */
export function searchBooks(
  q: string,
  owner: OwnerContext,
  nextPageToken?: string,
  token?: RequestToken,
): Promise<ApiEnvelope<DiscoveryPageData>> {
  return request<DiscoveryPageData>({
    group: "owner",
    path: "/search",
    query: { q, nextPageToken },
    headers: csrfHeaders(owner),
    token,
  });
}

/** `GET O/recommendations`（docs/openapi.yaml:543-576）。 */
export function listRecommendations(
  owner: OwnerContext,
  nextPageToken?: string,
  token?: RequestToken,
): Promise<ApiEnvelope<DiscoveryPageData>> {
  return request<DiscoveryPageData>({
    group: "owner",
    path: "/recommendations",
    query: { nextPageToken },
    headers: csrfHeaders(owner),
    token,
  });
}

/** `GET O/similar/{entryId}`（docs/openapi.yaml:578-620）——仅 BOOK，其它 422。 */
export function listSimilar(
  entryId: string,
  owner: OwnerContext,
  nextPageToken?: string,
  token?: RequestToken,
): Promise<ApiEnvelope<DiscoveryPageData>> {
  return request<DiscoveryPageData>({
    group: "owner",
    path: `/similar/${encodeURIComponent(entryId)}`,
    query: { nextPageToken },
    headers: csrfHeaders(owner),
    token,
  });
}

/* ============================================================ O 组：私人笔记 */

/** `GET O/private-notes` 的查询参数（docs/openapi.yaml:713-716）。 */
export type PrivateNotesQuery = { page?: number; size?: number; q?: string };

/** `GET O/private-notes`（docs/openapi.yaml:707-740）——摘要列表，**不含正文**。 */
export function listPrivateNotes(
  query: PrivateNotesQuery,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<NoteSummary>>> {
  return request<PageData<NoteSummary>>({
    group: "owner",
    path: "/private-notes",
    query,
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `GET O/private-notes/{entryId}`（docs/openapi.yaml:742-778）。
 * 未创建时不是 404：返回 `exists=false` 的空骨架，可直接进入编辑。
 */
export function getPrivateNote(
  entryId: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<NoteDetail>> {
  return request<NoteDetail>({
    group: "owner",
    path: `/private-notes/${encodeURIComponent(entryId)}`,
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `PUT O/private-notes/{entryId}`（docs/openapi.yaml:780-855）。
 * 乐观锁：`expectedRevision=null` 表示要求创建（已存在 409），十进制字符串表示条件更新（不符 409）；
 * **409 绝不自动重试**（DEC-012），必须交用户决定。
 */
export function savePrivateNote(
  entryId: string,
  patch: PrivateNotePatch,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<NoteDetail>> {
  return request<NoteDetail>({
    group: "owner",
    path: `/private-notes/${encodeURIComponent(entryId)}`,
    method: "PUT",
    body: patch,
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `DELETE O/private-notes/{entryId}`（docs/openapi.yaml:857-910）——按版本删除，成功 204。
 * `revision` 传裸十进制字符串（如 `12`），本函数负责按契约加引号。
 */
export function deletePrivateNote(
  entryId: string,
  revision: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<void> {
  return requestVoid({
    group: "owner",
    path: `/private-notes/${encodeURIComponent(entryId)}`,
    method: "DELETE",
    headers: { ...csrfHeaders(owner), "If-Match": formatIfMatch(revision) },
    token,
  });
}

/**
 * `GET O/private-notes/{entryId}/export`（docs/openapi.yaml:912-953）。
 * 响应是 `text/html;charset=utf-8` **正文**（不是 JSON 信封），文件名在 `Content-Disposition`；
 * 未保存的笔记 404「笔记尚未保存」。
 */
/**
 * 上传一张私人笔记图片（POST O/private-notes/{entryId}/images）。
 * `FormData` 字段名固定为 `file`，浏览器自动生成 multipart boundary；仅 accept PNG/JPEG，
 * 最终格式/大小由服务端按真实内容判定。返回值只含本站相对地址，不涉及公开附件。
 */
export function uploadPrivateNoteImage(
  entryId: string,
  file: File,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PrivateNoteImage>> {
  const form = new FormData();
  form.append("file", file, file.name);
  return requestMultipart<PrivateNoteImage>({
    group: "owner",
    path: `/private-notes/${encodeURIComponent(entryId)}/images`,
    method: "POST",
    form,
    headers: csrfHeaders(owner),
    token,
  });
}

export function exportPrivateNoteHtml(
  entryId: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<TextResponse> {
  return requestText({
    group: "owner",
    path: `/private-notes/${encodeURIComponent(entryId)}/export`,
    headers: { ...csrfHeaders(owner), Accept: "text/html" },
    token,
  });
}

/** 兼容旧引用别名。 */
export const exportPrivateNoteMarkdown = exportPrivateNoteHtml;

/* ============================================================ O 组：发布与撤回 */

/**
 * `POST O/publication-previews`（docs/openapi.yaml:955-1010 + branch-03.yaml C3）。
 * 预览不落盘、不产生 publicationId；回包 `sourceHash` 必须原样回填到发布请求。
 * 实现强制 `options` 为对象（缺失 → 400），见 branch-03.yaml §2 C3。
 */
export function previewPublication(
  body: PublicationPreviewRequest,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PublicationPreview>> {
  return request<PublicationPreview>({
    group: "owner",
    path: "/publication-previews",
    method: "POST",
    body,
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `POST O/publications`（docs/openapi.yaml:1013-1073 + branch-03.yaml C3）——成功 201。
 * `expectedRevision` 键必填且必须显式 `null`。
 */
export function createPublication(
  body: PublicationCreateRequest,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PublicationReceipt>> {
  return request<PublicationReceipt>({
    group: "owner",
    path: "/publications",
    method: "POST",
    body,
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `PUT O/publications/{id}`（docs/openapi.yaml:1110-1170 + branch-03.yaml C3）。
 * 发布来源不可变更：`id` 必须等于 `p-<sha256(kind:sourceRef)>`，否则 400。
 */
export function updatePublication(
  publicationId: string,
  body: PublicationUpdateRequest,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PublicationReceipt>> {
  return request<PublicationReceipt>({
    group: "owner",
    path: publicationPath(publicationId),
    method: "PUT",
    body,
    headers: csrfHeaders(owner),
    token,
  });
}

/**
 * `DELETE O/publications/{id}`（docs/openapi.yaml:1172-1222）——撤回，成功 **204 且不删记录**。
 * `If-Match` 必填（缺 428），`revision` 传裸十进制字符串。
 */
export function withdrawPublication(
  publicationId: string,
  revision: string,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<void> {
  return requestVoid({
    group: "owner",
    path: publicationPath(publicationId),
    method: "DELETE",
    headers: { ...csrfHeaders(owner), "If-Match": formatIfMatch(revision) },
    token,
  });
}

/** `GET O/publications` 的查询参数（branch-03.yaml C1：kind/status 可省略，省略即不过滤）。 */
export type OwnerPublicationsQuery = {
  kind?: PublicationOwnerItem["kind"];
  status?: PublicationOwnerItem["status"];
  page?: number;
  size?: number;
};

/** `GET O/publications`（docs/openapi.yaml:1075-1108 + branch-03.yaml C1）。 */
export function listOwnerPublications(
  query: OwnerPublicationsQuery,
  owner: OwnerContext,
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<PublicationOwnerItem>>> {
  return request<PageData<PublicationOwnerItem>>({
    group: "owner",
    path: "/publications",
    query,
    headers: csrfHeaders(owner),
    token,
  });
}

/* ============================================================ P 组：公开只读（访客可用） */

/** `GET P/books` 的查询参数（docs/openapi.yaml:1236-1242 + branch-03.yaml C4 的 page 上限）。 */
export type PublicBooksQuery = {
  page?: number;
  size?: number;
  q?: string;
  type?: "BOOK" | "ALBUM";
  status?: "READING" | "FINISHED" | "NOT_STARTED" | "UNKNOWN";
  sort?: "published" | "title" | "progress";
};

/** `GET P/books`（docs/openapi.yaml:1223-1258）——`publicEnabled=false` 时返回空页而不是 403。 */
export function listPublicBooks(
  query: PublicBooksQuery = {},
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<PublicBook>>> {
  return request<PageData<PublicBook>>({ group: "public", path: "/books", query, token });
}

/** `GET P/books/{publicationId}`（docs/openapi.yaml:1259-1285）——不可见一律 404，不泄露存在性。 */
export function getPublicBook(
  publicationId: string,
  token?: RequestToken,
): Promise<ApiEnvelope<PublicBook>> {
  return request<PublicBook>({
    group: "public",
    path: `/books/${encodeURIComponent(publicationId)}`,
    token,
  });
}

/** `GET P/books/{publicationId}/annotations` 的查询参数（branch-03.yaml C2：kind 省略即不过滤）。 */
export type PublicAnnotationQuery = {
  kind?: "HIGHLIGHT" | "THOUGHT";
  page?: number;
  size?: number;
};

/** `GET P/books/{publicationId}/annotations`（docs/openapi.yaml:1286-1322 + C2/C5）。 */
export function listPublicBookAnnotations(
  publicationId: string,
  query: PublicAnnotationQuery = {},
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<PublicAnnotation>>> {
  return request<PageData<PublicAnnotation>>({
    group: "public",
    path: `/books/${encodeURIComponent(publicationId)}/annotations`,
    query,
    token,
  });
}

/** `GET P/annotations`（docs/openapi.yaml:1324-1351 + branch-03.yaml C2）。 */
export function listPublicAnnotations(
  query: PublicAnnotationQuery = {},
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<PublicAnnotation>>> {
  return request<PageData<PublicAnnotation>>({
    group: "public",
    path: "/annotations",
    query,
    token,
  });
}

/** `GET P/summaries` 的查询参数（docs/openapi.yaml:1361-1362）。 */
export type PublicSummariesQuery = { page?: number; size?: number };

/** `GET P/summaries`（docs/openapi.yaml:1353-1381）。 */
export function listPublicSummaries(
  query: PublicSummariesQuery = {},
  token?: RequestToken,
): Promise<ApiEnvelope<PageData<PublicStats>>> {
  return request<PageData<PublicStats>>({ group: "public", path: "/summaries", query, token });
}
