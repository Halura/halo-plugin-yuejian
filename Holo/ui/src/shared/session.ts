// 会话探测（Branch B08 / T09）。
//
// 唯一身份依据（BRANCH_PLAN.md B08 §红线 + `tabs.ts` 的既有约束）：
// - **只允许**用会话探测接口判定主人/访客：`GET O/session`（docs/openapi.yaml:56-85）。
// - 探测完成前只渲染 `VISITOR_TABS`，**绝不**先渲染主人标签再由前端隐藏。
// - 探测失败按**访客**处理（fail-closed）：拿不到「是主人」的证据就不是主人。
// - 本模块不读 Cookie、不读全局变量、不看 URL——避免出现第二条身份来源。

import { getOwnerSession } from "./api";
import type { OwnerSession } from "./contract";
import { isYuejianApiError, isRequestAbortedError, type RequestToken } from "./http";

/** 页面层唯一需要的身份结论。 */
export type ReadingIdentity = "owner" | "visitor";

/** 结论原因，用于页面层的差异化文案（不是身份判定依据）。 */
export type IdentityReason =
  /** 200 且 `boundOwner=true`。 */
  | "owner"
  /** 未登录：Halo 在 `/apis/**` 上对未登录请求 302 到登录页。 */
  | "anonymous"
  /** 已登录但非主人：403 `OWNER_REQUIRED`（或 Halo RBAC 的 403）。 */
  | "not-owner"
  /** 探测接口不可用（网络/5xx/未知错误）：按访客处理，页面应提示「暂时无法确认身份」。 */
  | "unavailable";

export interface ReadingSession {
  identity: ReadingIdentity;
  reason: IdentityReason;
  /** 仅主人身份有值：写端点所需的 CSRF token 与站点公开配置（均来自会话响应）。 */
  session: OwnerSession | null;
}

const VISITOR = (reason: IdentityReason): ReadingSession => ({
  identity: "visitor",
  reason,
  session: null,
});

/**
 * 探测当前访问者的身份。
 *
 * 返回的 `session.csrfToken` 是**后续所有主人写操作**（`OwnerContext`）的来源；
 * 访客分支永远返回 `session: null`，因此访客页面在类型层面就拿不到 token 去调 O 组写端点。
 *
 * 被 `RequestSequencer` 取消时抛 `RequestAbortedError`（调用方按序号忽略即可）。
 */
export async function probeReadingIdentity(token?: RequestToken): Promise<ReadingSession> {
  try {
    const { data } = await getOwnerSession(token);
    if (data.boundOwner) {
      return { identity: "owner", reason: "owner", session: data };
    }
    return VISITOR("not-owner");
  } catch (error) {
    if (isRequestAbortedError(error)) {
      throw error;
    }
    if (isYuejianApiError(error)) {
      if (error.code === "LOGIN_REQUIRED") {
        return VISITOR("anonymous");
      }
      if (error.code === "OWNER_REQUIRED" || error.status === 403) {
        return VISITOR("not-owner");
      }
      return VISITOR("unavailable");
    }
    return VISITOR("unavailable");
  }
}
