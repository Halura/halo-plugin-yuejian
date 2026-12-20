// 统一 HTTP 客户端（Branch B08 / T09）。
//
// 为什么必须有这一层（BRANCH_PLAN.md B08 工作范围 4 + §验收 4「访客不调用任何 O/C 数据接口，
// 可用网络记录证明」）：全部网络调用只经由本文件的 `fetch`，页面层与 API 层都不直接 fetch。
// 这样「谁调了哪个组」可以静态审计（`grep -rn "fetch(" ui/src` 只应命中本文件）。
//
// 本层负责四件事：
// 1. 统一 baseURL：三组端点前缀见 `API_GROUP`（`DEVELOPMENT_PLAN.md` §5.1；常量见
//    `YuejianConstants.java`），调用方只给组名 + 组内路径。
// 2. 统一请求选项：`credentials: same-origin`、`Accept`、JSON 序列化、`redirect: manual`。
// 3. 错误规范化：一切失败都抛 `YuejianApiError`（契约错误码 + HTTP 状态 + requestId），
//    页面层只需 switch `code`，不必解析响应体。
// 4. 过时响应取消/忽略：`RequestSequencer`（AbortController + 自增请求序号）——
//    同 key 的新请求会 abort 旧请求，调用方用 `isCurrent()` 判定「我的结果还算不算数」，
//    保证慢请求不覆盖新输入（计划列出的真实风险场景之一）。
//
// 契约来源：`docs/openapi.yaml`（B02 冻结）文件头三组前缀表 + `components.schemas.Error`。

import type { ApiEnvelope, ApiErrorBody, ApiMeta, ContractErrorCode } from "./contract";

/** 三组端点前缀（`docs/openapi.yaml:24-27`）。 */
export const API_GROUP = {
  /** P：匿名单向只读，唯一投影出口 `publication/PublicProjection`。 */
  public: "/apis/api.yuejian.tuchuan.xyz/v1alpha1",
  /** O：Halo RBAC + `OwnerGuard`（写端点另需 CSRF + Origin）。 */
  owner: "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1",
  /** C：Console（本前台入口不使用；保留常量以便审计「未调用」）。 */
  console: "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1",
} as const;

export type ApiGroup = keyof typeof API_GROUP;

/**
 * 契约错误码：定义在 `contract.ts`（它才是冻结 schema 的镜像），这里只做再导出，
 * 让既有 `from "./http"` 的引用继续可用。
 */
export type { ContractErrorCode } from "./contract";

/** 仅由本客户端产生的码，**不会**出现在服务端响应里（端点契约未定义，故不放进 API 文档）。 */
export type ClientErrorCode =
  /** 网络层失败（fetch 抛错、DNS/断网）。 */
  | "CLIENT_NETWORK"
  /** HTTP 失败但不是插件错误信封（例如 Halo 自己的 403、网关错误页、非 JSON 响应）。 */
  | "CLIENT_BAD_RESPONSE"
  /** 超过本客户端的请求超时（服务端未在预算内响应）；与「调用方主动取消」不同。 */
  | "CLIENT_TIMEOUT";

export type YuejianErrorCode = ContractErrorCode | ClientErrorCode;

/** 规范化后的 API 错误：页面层唯一需要认识的错误类型。 */
export class YuejianApiError extends Error {
  readonly code: YuejianErrorCode;
  /** HTTP 状态码；`CLIENT_NETWORK` 时为 0，Halo 302 登录跳转时为 302。 */
  readonly status: number;
  readonly retryable: boolean;
  readonly requestId: string | null;

  constructor(init: {
    code: YuejianErrorCode;
    status: number;
    retryable: boolean;
    requestId: string | null;
    message: string;
  }) {
    super(init.message);
    this.name = "YuejianApiError";
    this.code = init.code;
    this.status = init.status;
    this.retryable = init.retryable;
    this.requestId = init.requestId;
  }
}

export function isYuejianApiError(value: unknown): value is YuejianApiError {
  return value instanceof YuejianApiError;
}

/** 请求被 `RequestSequencer`（或调用方）取消。属于「预期内的过时」，不是失败。 */
export class RequestAbortedError extends Error {
  constructor() {
    super("请求已取消（被更新的请求取代或页面已离开）");
    this.name = "RequestAbortedError";
  }
}

export function isRequestAbortedError(value: unknown): value is RequestAbortedError {
  return value instanceof RequestAbortedError;
}

/** `RequestSequencer.begin()` 的返回值：一次请求的身份 + 取消信号。 */
export interface RequestToken {
  /** 同一 key 内单调递增；只有最新序号的结果才算数。 */
  readonly id: number;
  readonly signal: AbortSignal;
}

/**
 * 请求序号 + 取消控制（每个「数据位」一个 key，例如 `"note:${entryId}"`）。
 *
 * 用法：
 * ```ts
 * const token = sequencer.begin(key);
 * const result = await getPrivateNote(entryId, token);
 * if (!sequencer.isCurrent(key, token)) return; // 慢响应：丢弃，不写界面
 * sequencer.finish(key, token);
 * ```
 * 同一 key 再次 `begin` 会立即 abort 上一个请求，因此「快速切书」时旧请求既不回写也不会
 * 继续占用连接。
 */
export class RequestSequencer {
  private nextId = 1;
  private readonly latest = new Map<string, number>();
  private readonly controllers = new Map<string, AbortController>();

  /** 开始一次请求：取消同 key 的在途请求，返回新 token。 */
  begin(key: string): RequestToken {
    this.controllers.get(key)?.abort();
    // 序号只增（不重号才不会把旧 token 误判成最新）。实际不可能达到 2^53 次请求，
    // 但真到上限时 `id + 1` 会失去精度；只在确实没有在途请求时归零，才是安全的。
    if (this.nextId >= Number.MAX_SAFE_INTEGER && this.controllers.size === 0) {
      this.nextId = 1;
    }
    const id = this.nextId;
    this.nextId += 1;
    const controller = new AbortController();
    this.latest.set(key, id);
    this.controllers.set(key, controller);
    return { id, signal: controller.signal };
  }

  /** 该 token 是否仍是最新且未被取消（不是 → 结果必须丢弃）。 */
  isCurrent(key: string, token: RequestToken): boolean {
    return this.latest.get(key) === token.id && !token.signal.aborted;
  }

  /** 请求正常结束后释放该 key 的登记（仅当它仍是最新时）。 */
  finish(key: string, token: RequestToken): void {
    if (this.latest.get(key) !== token.id) {
      return;
    }
    this.latest.delete(key);
    this.controllers.delete(key);
  }

  /** 主动取消某 key 的在途请求（例如离开页面）。 */
  cancel(key: string): void {
    this.controllers.get(key)?.abort();
    this.controllers.delete(key);
    this.latest.delete(key);
  }

  /** 取消全部在途请求（卸载页面时调用）。 */
  cancelAll(): void {
    this.controllers.forEach((controller) => controller.abort());
    this.controllers.clear();
    this.latest.clear();
  }
}

/** 查询参数值；`undefined`/`null`/空串会被丢弃（不产出 `?q=` 这类空参数）。 */
export type QueryValue = string | number | boolean | null | undefined;

export interface RequestSpec {
  group: ApiGroup;
  /** 组内路径，必须以 `/` 开头（例如 `/private-notes/e-abc`）。 */
  path: string;
  method?: "GET" | "POST" | "PUT" | "DELETE";
  query?: Record<string, QueryValue>;
  /** JSON 请求体；`undefined` 键会被 JSON.stringify 丢弃（契约要求显式 `null` 的键请显式传 null）。 */
  body?: unknown;
  /** 附加请求头（写端点用 `X-Yuejian-CSRF`）。 */
  headers?: Record<string, string>;
  token?: RequestToken;
}

function buildUrl(spec: RequestSpec): string {
  const search = new URLSearchParams();
  Object.entries(spec.query ?? {}).forEach(([name, value]) => {
    if (value === undefined || value === null || value === "") {
      return;
    }
    search.append(name, String(value));
  });
  const query = search.toString();
  return `${API_GROUP[spec.group]}${spec.path}${query ? `?${query}` : ""}`;
}

/** Halo 在 `/apis/**` 上对未登录请求返回 302 到登录页（不是 401）；`redirect: manual` 下它表现为 opaqueredirect。 */
function isLoginRedirect(response: Response): boolean {
  return response.type === "opaqueredirect" || response.status === 0;
}

/**
 * 单次请求的默认超时（毫秒）。
 *
 * 取值必须**大于**上游同步调用的总预算：`WereadGateway.OPERATION_BUDGET` 是 40 秒，
 * 而 `O/search`、`O/recommendations`、`O/similar/{entryId}`、`O/catalog-entries`
 * 与 `O/entries/{entryId}/chapters` 会在**请求内**同步调用微信读书网关。
 * 超时短于该预算会把合法的慢请求误判成失败；60 秒既留出余量，又能把「一直转圈」
 * 变成用户可见、可重试的失败态。
 */
export const REQUEST_TIMEOUT_MS = 60_000;

async function send(spec: RequestSpec): Promise<Response> {
  const headers = new Headers({ Accept: "application/json" });
  Object.entries(spec.headers ?? {}).forEach(([name, value]) => headers.set(name, value));

  let body: string | undefined;
  if (spec.body !== undefined) {
    headers.set("Content-Type", "application/json");
    body = JSON.stringify(spec.body);
  }

  // 调用方的取消信号（`RequestSequencer`）与超时信号合并到同一个 controller：
  // 两者都会 abort `fetch`，但必须区分——「调用方取消」是预期内的过时（静默丢弃），
  // 「超时」是必须让用户看见并重试的失败。
  const external = spec.token?.signal;
  if (external?.aborted) {
    throw new RequestAbortedError();
  }
  const controller = new AbortController();
  const forwardAbort = () => controller.abort();
  external?.addEventListener("abort", forwardAbort);
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, REQUEST_TIMEOUT_MS);

  // 注意：`Origin` 是 fetch 的禁止头，浏览器会自动为同源写请求带上；
  // 客户端既不能也不应设置它（写端点的 Origin 校验由浏览器完成）。
  let response: Response;
  try {
    response = await fetch(buildUrl(spec), {
      method: spec.method ?? "GET",
      headers,
      body,
      credentials: "same-origin",
      redirect: "manual",
      signal: controller.signal,
    });
  } catch (error) {
    if (external?.aborted) {
      throw new RequestAbortedError();
    }
    if (timedOut) {
      throw new YuejianApiError({
        code: "CLIENT_TIMEOUT",
        status: 0,
        retryable: true,
        requestId: null,
        message: `请求超过 ${REQUEST_TIMEOUT_MS / 1000} 秒没有响应，已取消；请稍后重试`,
      });
    }
    if (error instanceof DOMException && error.name === "AbortError") {
      throw new RequestAbortedError();
    }
    throw new YuejianApiError({
      code: "CLIENT_NETWORK",
      status: 0,
      retryable: true,
      requestId: null,
      message: "网络请求失败，请检查网络后重试",
    });
  } finally {
    clearTimeout(timer);
    external?.removeEventListener("abort", forwardAbort);
  }

  if (isLoginRedirect(response)) {
    throw new YuejianApiError({
      code: "LOGIN_REQUIRED",
      status: 302,
      retryable: false,
      requestId: null,
      message: "未登录或会话已过期",
    });
  }
  return response;
}

/** 把失败响应规范化成 `YuejianApiError`（优先用插件错误信封，其次按 HTTP 状态兜底）。 */
async function normalizeFailure(response: Response): Promise<YuejianApiError> {
  let body: ApiErrorBody | null = null;
  try {
    body = (await response.json()) as ApiErrorBody;
  } catch {
    body = null;
  }
  const error = body?.error;
  if (error && typeof error.code === "string" && typeof error.message === "string") {
    return new YuejianApiError({
      code: error.code as YuejianErrorCode,
      status: response.status,
      retryable: Boolean(error.retryable),
      requestId: typeof error.requestId === "string" ? error.requestId : null,
      message: error.message,
    });
  }
  return new YuejianApiError({
    code: "CLIENT_BAD_RESPONSE",
    status: response.status,
    retryable: response.status >= 500,
    requestId: null,
    message: `请求失败（HTTP ${response.status}）`,
  });
}

async function readJson<T>(response: Response): Promise<ApiEnvelope<T>> {
  let payload: unknown;
  try {
    payload = await response.json();
  } catch {
    throw new YuejianApiError({
      code: "CLIENT_BAD_RESPONSE",
      status: response.status,
      retryable: false,
      requestId: null,
      message: "响应不是合法 JSON",
    });
  }
  const envelope = payload as Partial<ApiEnvelope<T>>;
  if (envelope === null || typeof envelope !== "object" || !("data" in envelope)) {
    throw new YuejianApiError({
      code: "CLIENT_BAD_RESPONSE",
      status: response.status,
      retryable: false,
      requestId: null,
      message: "响应缺少 data 信封",
    });
  }
  return envelope as ApiEnvelope<T>;
}

/** 发起请求并返回统一成功信封 `{data, meta}`。失败一律抛 `YuejianApiError`。 */
/**
 * 上传类请求（multipart/form-data，例如私人笔记私有图片）：body 为 FormData，
 * 浏览器自动带 boundary，绝不手动设 Content-Type，也不 JSON.stringify；
 * 其余（同源 Cookie、manual redirect、CSRF 头、超时/取消、错误规范化）与 JSON 通道一致。
 */
export interface MultipartRequestSpec {
  group: ApiGroup;
  path: string;
  method: "POST";
  form: FormData;
  headers?: Record<string, string>;
  token?: RequestToken;
}

export async function requestMultipart<T>(spec: MultipartRequestSpec): Promise<ApiEnvelope<T>> {
  const headers = new Headers({ Accept: "application/json" });
  Object.entries(spec.headers ?? {}).forEach(([name, value]) => headers.set(name, value));

  const external = spec.token?.signal;
  if (external?.aborted) {
    throw new RequestAbortedError();
  }
  const controller = new AbortController();
  const forwardAbort = () => controller.abort();
  external?.addEventListener("abort", forwardAbort);
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, REQUEST_TIMEOUT_MS);

  let response: Response;
  try {
    response = await fetch(buildUrl({ group: spec.group, path: spec.path }), {
      method: spec.method,
      headers,
      body: spec.form,
      credentials: "same-origin",
      redirect: "manual",
      signal: controller.signal,
    });
  } catch (error) {
    if (external?.aborted) {
      throw new RequestAbortedError();
    }
    if (timedOut) {
      throw new YuejianApiError({
        code: "CLIENT_TIMEOUT",
        status: 0,
        retryable: true,
        requestId: null,
        message: `请求超过 ${REQUEST_TIMEOUT_MS / 1000} 秒没有响应，已取消；请稍后重试`,
      });
    }
    if (error instanceof DOMException && error.name === "AbortError") {
      throw new RequestAbortedError();
    }
    throw new YuejianApiError({
      code: "CLIENT_NETWORK",
      status: 0,
      retryable: true,
      requestId: null,
      message: "网络请求失败，请检查网络后重试",
    });
  } finally {
    clearTimeout(timer);
    external?.removeEventListener("abort", forwardAbort);
  }

  if (isLoginRedirect(response)) {
    throw new YuejianApiError({
      code: "LOGIN_REQUIRED",
      status: 302,
      retryable: false,
      requestId: null,
      message: "未登录或会话已过期",
    });
  }
  if (!response.ok) {
    throw await normalizeFailure(response);
  }
  return readJson<T>(response);
}

/** 发起请求并返回统一成功信封 `{data, meta}`。失败一律抛 `YuejianApiError`。 */
export async function request<T>(spec: RequestSpec): Promise<ApiEnvelope<T>> {
  const response = await send(spec);
  if (!response.ok) {
    throw await normalizeFailure(response);
  }
  return readJson<T>(response);
}

/** 发起请求并丢弃响应体：用于契约里的 204（`DELETE O/publications/{id}`、`DELETE O/private-notes/{entryId}`）。 */
export async function requestVoid(spec: RequestSpec): Promise<void> {
  const response = await send(spec);
  if (response.status === 204) {
    return;
  }
  if (!response.ok) {
    throw await normalizeFailure(response);
  }
}

/** 非 JSON 响应（`GET O/private-notes/{entryId}/export` 返回 `text/markdown` 正文）。 */
export interface TextResponse {
  text: string;
  /** 原样返回 `Content-Disposition`（含 RFC 5987 `filename*`），由下载方决定文件名。 */
  contentDisposition: string | null;
}

export async function requestText(spec: RequestSpec): Promise<TextResponse> {
  const response = await send(spec);
  if (!response.ok) {
    throw await normalizeFailure(response);
  }
  return {
    text: await response.text(),
    contentDisposition: response.headers.get("Content-Disposition"),
  };
}

/** 供 `session.ts` 复用的类型再导出，避免页面层直接依赖响应体结构。 */
export type { ApiEnvelope, ApiMeta };
