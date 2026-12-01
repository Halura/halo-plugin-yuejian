/**
 * 阅间 Console 状态辅助逻辑（不发网络请求，供页面与单测共享）。
 *
 * 对应后端 `GET /apis/console.api.yuejian.tuchuan.xyz/v1alpha1/status`
 * 返回信封中的 `data.upgradeWarning` 字段（网关内存态，插件重启即清空）。
 */

export interface ConsoleStatusData {
  upgradeWarning?: string | null;
}

export interface ConsoleStatusEnvelope {
  data?: ConsoleStatusData | null;
}

export type ConsoleStatusOutcome =
  | { ok: true; payload: ConsoleStatusEnvelope | null | undefined }
  | { ok: false; reason: "http"; status?: number }
  | { ok: false; reason: "network" };

/**
 * 将 `C/status` 请求结果判别为待展示的升级告警文本或 `null`。
 *
 * - 请求失败（HTTP 非 2xx 或网络异常）不伪造告警，统一返回 `null`。
 * - 成功载荷中 `data.upgradeWarning` 为 `null`、缺键、非字符串、空串或纯空白均返回 `null`。
 * - 非空字符串返回去除首尾空白后的消息文本。
 */
export function resolveUpgradeWarning(outcome: ConsoleStatusOutcome): string | null {
  if (!outcome.ok) {
    switch (outcome.reason) {
      case "http":
      case "network":
        return null;
      default: {
        const _exhaustive: never = outcome;
        return _exhaustive;
      }
    }
  }
  const raw = outcome.payload?.data?.upgradeWarning;
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  return trimmed.length > 0 ? trimmed : null;
}
