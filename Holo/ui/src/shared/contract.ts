// 契约类型（Branch B08 / T09）——严格镜像 `Holo/docs/openapi.yaml`（B02 冻结）的 components.schemas。
//
// 规则（`docs/contract-freeze.md` §6 B08）：
// - 字段名、可选性、类型一律以主干为准；**不得发明前端别名**（B08 不做字段翻译）。
// - `?` = 主干未声明为 `required`；`| null` = 主干里的 `type: [x, 'null']`。
// - 每个类型标注来源 schema 名与冻结文件行号，便于逐行审计。
// - **无 operationId**：B02 冻结的 `openapi.yaml` 未声明 operationId（实测 `grep -c` = 0），
//   因此调用点用「METHOD + 路径 + schema 名」定位契约，行号为冻结文件当前行号。
// - 本文件只有类型，无运行时代码（`verbatimModuleSyntax` 下必须用 `import type` 引入）。

/** 统一元信息（schema `Meta`，openapi.yaml:1402）。 */
export interface ApiMeta {
  /** 来自 `X-Request-Id`，否则为服务端生成的 UUID。 */
  requestId: string;
  /** ISO-8601 UTC。 */
  fetchedAt: string;
  /** 数据是否为缓存/降级结果。 */
  stale: boolean;
}

/** 成功信封：`{data, meta}`（`ApiResponses.ok` / `okList` / `okStatus`）。 */
export interface ApiEnvelope<T> {
  data: T;
  meta: ApiMeta;
}

/**
 * schema `Error.code` 的完整枚举（openapi.yaml:1655-1690，`components.schemas.Error.properties.code.enum`）。
 *
 * 定义放在契约层而不是 HTTP 客户端层：它是**主干声明的取值集合**，
 * 客户端自己产生的码（网络失败、非插件信封、超时）不属于契约，另在 `http.ts` 里补。
 */
export type ContractErrorCode =
  | "VALIDATION_FAILED"
  | "PAGE_TOKEN_INVALID"
  | "LOGIN_REQUIRED"
  | "OWNER_REQUIRED"
  | "CSRF_REJECTED"
  | "NOT_FOUND"
  | "VERSION_CONFLICT"
  | "SYNC_BUSY"
  | "SOURCE_CHANGED"
  | "PUBLICATION_BLOCKED"
  | "CONTENT_TOO_LARGE"
  | "CAPABILITY_UNAVAILABLE"
  | "DATA_LIMIT_EXCEEDED"
  | "VERSION_REQUIRED"
  | "RATE_LIMITED"
  | "INTERNAL_ERROR"
  | "UPSTREAM_BAD_RESPONSE"
  | "UPSTREAM_FAILED"
  | "NOT_CONFIGURED"
  | "UPSTREAM_AUTH_REQUIRED"
  | "SKILL_UPGRADE_REQUIRED"
  | "MIGRATION_REQUIRED"
  | "SAFE_MODE"
  | "UPSTREAM_TIMEOUT";

/** 失败信封（schema `Failure`，openapi.yaml:1432）。 */
export interface ApiErrorBody {
  error: {
    /** schema `Error.code`（openapi.yaml:1651）。 */
    code: ContractErrorCode;
    message: string;
    retryable: boolean;
    requestId: string;
  };
}

/** 分页信封的 data 形状（所有列表端点统一 `{items,page,size,total}`）。 */
export interface PageData<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

/* ------------------------------------------------------------------ 主人会话（O /session） */

/** schema `OkOwnerSession.data`（openapi.yaml:1440）。 */
export interface OwnerSession {
  username: string;
  /** 当前登录用户是否是已绑定的主人；false 一律按访客处理。 */
  boundOwner: boolean;
  /** 写端点 `X-Yuejian-CSRF` 头的值（64 位十六进制）。 */
  csrfToken: string;
  publicOrigin?: string | null;
  timeZone?: string | null;
  publicEnabled?: boolean | null;
}

/* ------------------------------------------------------------ 同步作业（O /sync-runs） */

export type SyncRunKind = "LIBRARY" | "BOOK";
export type SyncRunTrigger = "MANUAL" | "SCHEDULED";
export type SyncRunState =
  | "QUEUED"
  | "RUNNING"
  | "SUCCEEDED"
  | "PARTIAL"
  | "FAILED"
  | "INTERRUPTED";
/** 单条目同步的组件白名单（schema `SyncRunRequest.components.items`）。 */
export type SyncComponentName = "DETAIL" | "PROGRESS" | "ANNOTATIONS";

/** schema `SyncRunRequest`（openapi.yaml:1615）；白名单键，未知字段服务端 400。 */
export interface SyncRunRequest {
  kind: SyncRunKind;
  /** `kind=BOOK` 时必填；`kind=LIBRARY` 时服务端忽略。 */
  entryId?: string;
  /** `kind=BOOK` 时必填非空。 */
  components?: SyncComponentName[];
}

/** schema `OkSyncRunCreated.data`（openapi.yaml:1594）。 */
export interface SyncRunCreated {
  runId: string;
  /** false 表示复用了进行中的同类作业（不另建）。 */
  created: boolean;
}

/** schema `OkSyncRunView.data.components.items`（CCP-B02-02 形状）。 */
export interface SyncRunComponent {
  name: string;
  itemCount?: number | null;
  state: "SUCCEEDED" | "FAILED" | "SKIPPED";
  message?: string | null;
}

/** schema `OkSyncRunView.data`（openapi.yaml:1604）。 */
export interface SyncRunView {
  runId: string;
  kind: SyncRunKind;
  entryId?: string | null;
  trigger: SyncRunTrigger;
  state: SyncRunState;
  startedAt?: string | null;
  finishedAt?: string | null;
  message?: string | null;
  components: SyncRunComponent[];
  /** 终态 FAILED/PARTIAL/INTERRUPTED 为 true。 */
  retryable: boolean;
  retryHint?: string | null;
}

/* --------------------------------------------------------------- 书架（O /shelf） */

/** schema `ShelfItem`（openapi.yaml:1670）。 */
export interface ShelfItem {
  /** 稳定 ID `e-<sha256>`。 */
  entryId: string;
  sourceId: string;
  type: "BOOK" | "ALBUM" | "MP";
  title: string;
  author?: string | null;
  coverUrl?: string | null;
  readingState?: string | null;
  /** 缺失即未知，服务端不做 0 兜底；前端同样不得把 null 显示为 0%。 */
  progressPercent?: number | null;
  inShelf?: boolean | null;
  sourceSecret?: boolean | null;
  /** 微信读书 newRating 0—100 百分制。 */
  rating?: number | null;
}

/** schema `OkShelfPage.data.lastCompleteShelfCounts`（openapi.yaml:1650）。 */
export interface ShelfCounts {
  total: number;
  inShelf: number;
  secret: number;
  unknownPrivacy: number;
  book: number;
  album: number;
  mp: number;
}

/** schema `OkShelfPage.data`（openapi.yaml:1643）。 */
export interface ShelfPageData extends PageData<ShelfItem> {
  /** 从未完整同步为 null。 */
  lastCompleteShelfCounts?: ShelfCounts | null;
  /** 最近一次完整书架同步成功时间；从未成功为 null。 */
  lastSuccessfulShelfAt?: string | null;
}

/* ------------------------------------------------- 条目详情与目录（O /entries/{entryId}） */

/** schema `OkEntryDetail.data.capabilities`（openapi.yaml:1700）。 */
export interface EntryCapabilities {
  detail: boolean;
  /** 仅 BOOK 为 true。 */
  chapters?: boolean;
  annotations?: boolean;
  privateNote?: boolean;
  /** 仅 BOOK 为 true。 */
  similar?: boolean;
  publication?: boolean;
}

/** schema `OkEntryDetail.data.components.*`（openapi.yaml:1710）。 */
export interface ComponentState {
  /** 无 lastSeenRun 即 UNFETCHED；不伪造。 */
  state: "FRESH" | "UNFETCHED" | "STALE" | "ERROR";
  fetchedAt?: string;
  completeness?: string;
  lastError?: string;
}

/** schema `OkEntryDetail.data`（openapi.yaml:1688）。 */
export interface EntryDetailData {
  /** 本地条目 spec；主干声明 `additionalProperties: true`，字段见原始模型。 */
  entry: Record<string, unknown>;
  capabilities: EntryCapabilities;
  components: Record<string, ComponentState>;
}

/** schema `ChapterCatalog`（实现：`weread/dto/ChapterCatalog.java`）。 */
export interface ChapterCatalog {
  bookId: string | null;
  synckey: number | null;
  chapterUpdateTime: number | null;
  chapters: Chapter[];
}

export interface Chapter {
  chapterUid: number | null;
  chapterIdx: number | null;
  title: string | null;
  wordCount: number | null;
  level: number | null;
  updateTime: number | null;
  price: number | null;
  paid: boolean | null;
  isMPChapter: boolean | null;
}

/* ------------------------------------------------------- 源笔记（O /entries/.../annotations） */

/** schema `AnnotationItem`（openapi.yaml:1738）。 */
export interface AnnotationItem {
  annotationId: string;
  kind: "HIGHLIGHT" | "THOUGHT";
  chapterUid?: string;
  chapterTitle?: string | null;
  range?: string | null;
  /** 划线原文/想法正文；主人接口专属，公开接口不输出。 */
  text?: string | null;
  abstractText?: string | null;
  createdAt?: string | null;
}

/** schema `OkAnnotationPage.data`（openapi.yaml:1718）。 */
export interface AnnotationPageData extends PageData<AnnotationItem> {
  kind: "HIGHLIGHT" | "THOUGHT" | "BOOKMARK";
  state: "FRESH" | "UNFETCHED";
  completeness?: "COMPLETE" | "PARTIAL" | null;
  /** 上游计数；缺失为 null，前端不得做 0 兜底。 */
  remoteTotal?: number | null;
}

/* --------------------------------------------------------- 笔记本（O /notebooks） */

/** schema `OkNotebooksPage.data.items`（openapi.yaml:1767）。 */
export interface NotebookItem {
  entryId: string;
  bookId: string;
  title: string;
  author?: string | null;
  coverUrl?: string | null;
  highlightCount?: number | null;
  thoughtCount?: number | null;
  bookmarkCount?: number | null;
  inShelf?: boolean | null;
}

/* ------------------------------------------------------------- 统计（O /stats） */

export type StatsMode = "weekly" | "monthly" | "annually" | "overall";

export interface StatsBucket {
  key: string;
  readSeconds: number;
  readCount: number;
}

export interface StatsReadSummaryItem {
  entryId: string;
  title: string;
  author?: string | null;
  coverUrl?: string | null;
  readSeconds: number;
  progressPercent?: number | null;
}

export interface StatsCategory {
  category: string;
  readSeconds: number;
  readCount: number;
}

/** schema `OkStats.data`（openapi.yaml:1784）。 */
export interface ReadingStatsData {
  mode: StatsMode;
  /** weekly=`%04d-W%02d`、monthly=`%04d-%02d`、annually=`%04d`、overall=`overall-current`。 */
  periodKey: string;
  periodStart?: string | null;
  periodEnd?: string | null;
  totalReadSeconds?: number | null;
  readDays?: number | null;
  dayAverageReadSeconds?: number | null;
  fetchedAt?: string | null;
  buckets?: StatsBucket[] | null;
  readSummary?: StatsReadSummaryItem[] | null;
  categories?: StatsCategory[] | null;
}

/* ------------------------------------------- 发现（O /search /recommendations /similar） */

/** schema `DiscoveryItem`（openapi.yaml:1840）。 */
export interface DiscoveryItem {
  bookId: string;
  title: string;
  author?: string | null;
  coverUrl?: string | null;
  /** newRating 0—100；缺失为 null。 */
  ratingPercent?: number | null;
  /** 本地已建条目才有；未建为 null。 */
  entryId?: string | null;
  /** 本地书架标记；未建条目恒为 false。 */
  inShelf: boolean;
}

/** schema `OkDiscoveryPage.data`（openapi.yaml:1826）；翻页用 `nextPageToken`，不是 page/size。 */
export interface DiscoveryPageData {
  items: DiscoveryItem[];
  /** 服务端不透明 token（10 分钟过期）；到上游终点为 null。 */
  nextPageToken?: string | null;
  /** true 表示已确认上游终点。 */
  complete: boolean;
}

/* --------------------------------------------------- 私人笔记（O /private-notes） */

/** schema `NoteSummary`（openapi.yaml:1858）：**不含正文**。 */
export interface NoteSummary {
  entryId: string;
  /** 十进制版本字符串。 */
  revision: string;
  title?: string | null;
  bookId?: string | null;
  bookTitle?: string | null;
  author?: string | null;
  updatedAt?: string | null;
}

/** schema `NoteDetail`（openapi.yaml:2312）。 */
export interface NoteDetail {
  entryId: string;
  /** false 表示尚未创建——服务端返回空骨架而不是 404。 */
  exists: boolean;
  /** 未创建为空串；上限 120 Unicode 码点。 */
  title: string;
  /** F05-5a 起由服务端返回 HTML 正文（已过白名单净化）。 */
  bodyHtml?: string;
  /** F05-5a 起为 HTML。 */
  bodyFormat?: string;
  /** @deprecated F05-7 前 reading 前台过渡兼容字段。未创建为空串；正文只出现在主人接口。 */
  markdown: string;
  /** 未创建为 null。 */
  revision?: string | null;
  updatedAt?: string | null;
}

/** 本地上传到私有媒体的图片（POST O/private-notes/{entryId}/images 的 data）。 */
export interface PrivateNoteImage {
  /** 私有媒体 ID（`med_` + 32 位十六进制），不能用于公开附件 URL。 */
  mediaId: string;
  entryId: string;
  /** 仅本站主人登录后可读取的相对地址。 */
  relativeUrl: string;
  width: number;
  height: number;
  mimeType: "image/png" | "image/jpeg";
  byteSize: number;
  createdAt: string;
}

/** schema `PrivateNotePatch`（openapi.yaml:2352）。 */
export interface PrivateNotePatch {
  /** 可空/可空白；非空时 ≤120 码点。 */
  title?: string | null;
  /** F05-5a：正文键为 `bodyHtml`（HTML，服务端再净化一次）。 */
  bodyHtml?: string;
  /** @deprecated F05-7 前 reading 前台过渡兼容字段。注意：F05-5a 后端只要收到 markdown 键即返回 400。 */
  markdown?: string;
  /** **键必填**；null = 要求创建（已存在 409），十进制字符串 = 条件更新（不符 409）。 */
  expectedRevision: string | null;
}

/* --------------------------------------------- 发布（O /publications，T07/B03） */

export type PublicationKind = "BOOK" | "ANNOTATION" | "STATS";
export type PublicationStatus = "PUBLISHED" | "SUSPENDED" | "WITHDRAWN";

/**
 * schema `PublicationOptions`（openapi.yaml:1913）。
 * 语义由实现强制：BOOK 只允许 `includeProgress`；ANNOTATION/STATS 必须为空对象。
 */
export interface PublicationOptions {
  includeProgress?: boolean;
}

/** schema `PublicationPreviewRequest`（openapi.yaml:1921）。 */
export interface PublicationPreviewRequest {
  kind: PublicationKind;
  /** 非空字符串，≤253 字符。 */
  sourceRef: string;
  /** 主干未声明 required；B03 切片 C3 建议补为必填，实现强制必填（缺失/非对象 → 400）。 */
  options?: PublicationOptions;
}

/** schema `PublicationCreateRequest`（openapi.yaml:1932）。 */
export interface PublicationCreateRequest {
  kind: PublicationKind;
  sourceRef: string;
  options?: PublicationOptions;
  /** 来自预览的 64 位小写 sha256。 */
  expectedSourceHash: string;
  /** 键必填且必须显式传 `null`（首次发布语义）；键缺失服务端 428。 */
  expectedRevision: null;
}

/** schema `PublicationUpdateRequest`（openapi.yaml:1941）。 */
export interface PublicationUpdateRequest {
  kind: PublicationKind;
  sourceRef: string;
  options?: PublicationOptions;
  expectedSourceHash: string;
  /** 必须是十进制字符串（metadata.version）；为 null 服务端 400。 */
  expectedRevision: string;
}

/** schema `PublicationPreview`（openapi.yaml:1952）。 */
export interface PublicationPreview {
  kind: PublicationKind;
  sourceRef: string;
  /** 64 位小写 sha256，发布时须回填到 expectedSourceHash。 */
  sourceHash: string;
  /** 仅 ANNOTATION 有值。 */
  parentBookPublicationId?: string | null;
  sourceFetchedAt?: string | null;
  /** 逐字段投影快照（已移除 publicationId/publishedAt）。 */
  snapshot: Record<string, unknown>;
  warning: string;
}

/** schema `PublicationReceipt`（openapi.yaml:1974）。 */
export interface PublicationReceipt {
  /** 稳定 ID `p-<sha256>`。 */
  publicationId: string;
  revision: string;
  status: PublicationStatus;
  publishedAt: string;
  updatedAt: string;
}

/** schema `PublicationOwnerItem`（openapi.yaml:1988）。 */
export interface PublicationOwnerItem {
  publicationId: string;
  revision: string;
  kind: PublicationKind;
  status: PublicationStatus;
  sourceRef: string;
  suspendReason?: string | null;
  publishedAt?: string | null;
}

/* ------------------------------------------- 公开只读（P 组，T07/B03；零门禁） */

/** schema `PublicBook`（openapi.yaml:2018）。 */
export interface PublicBook {
  publicationId: string;
  sourceType: "BOOK";
  title: string;
  author?: string | null;
  coverUrl?: string | null;
  category?: string | null;
  intro?: string | null;
  publisher?: string | null;
  publishedAt: string;
  sourceFetchedAt: string;
  /** 仅主人勾选 includeProgress 后才有。 */
  readingState?: string | null;
  progressPercent?: number | null;
}

/** schema `PublicAnnotation`（openapi.yaml:2066）；公开笔记正文只到这里。 */
export interface PublicAnnotation {
  publicationId: string;
  bookPublicationId: string;
  bookTitle?: string | null;
  kind: "HIGHLIGHT" | "THOUGHT";
  text: string;
  abstract?: string | null;
  chapterTitle?: string | null;
  publishedAt: string;
}

/** schema `PublicStats`（openapi.yaml:2084）。 */
export interface PublicStats {
  publicationId: string;
  mode: StatsMode;
  periodStart?: string | null;
  periodEnd?: string | null;
  totalReadSeconds?: number | null;
  readDays?: number | null;
  sourceFetchedAt: string;
  publishedAt: string;
}
