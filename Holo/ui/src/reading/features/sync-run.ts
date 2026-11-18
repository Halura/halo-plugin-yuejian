// 同步作业控制（Branch B08 / T09 闭环第一步「同步」）。
//
// 契约：`POST O/sync-runs`（docs/openapi.yaml:217-262）异步受理，202 + `runId`；
// 同一 key（LIBRARY 或 BOOK+entryId）已在跑时 409 `SYNC_BUSY`；
// 进度查询只能用 `GET O/sync-runs/{runId}`（:673-706）——主干里 `GET O/sync-runs` 列表
// 自述「计划中·尚未实现」，**禁止调用**。
//
// 终态：`SUCCEEDED` / `PARTIAL` / `FAILED` / `INTERRUPTED`（`OkSyncRunView.data.state`）。
// 轮询有上限，避免页面无限等待；超时如实显示「仍在运行」而不是假成功。

import { ref, shallowRef, type Ref } from "vue";

import { getSyncRun, submitSyncRun, type OwnerContext } from "../../shared/api";
import { formatUserErrorMessage } from "../../shared/format";
import type {
  SyncComponentName,
  SyncRunComponent,
  SyncRunKind,
  SyncRunState,
  SyncRunView,
} from "../../shared/contract";
import {
  RequestSequencer,
  isRequestAbortedError,
  isYuejianApiError,
  type RequestToken,
} from "../../shared/http";

/** 轮询间隔与上限（30 秒内未结束就交还控制权，界面显示「仍在运行」）。 */
const POLL_INTERVAL_MS = 1500;
const POLL_LIMIT = 20;

const TERMINAL_STATES: readonly SyncRunState[] = [
  "SUCCEEDED",
  "PARTIAL",
  "FAILED",
  "INTERRUPTED",
];

export function isTerminalSyncState(state: SyncRunState): boolean {
  return TERMINAL_STATES.includes(state);
}

export interface SyncSnapshot {
  runId: string;
  state: SyncRunState;
  message: string;
  components: SyncRunComponent[];
  /** 轮询到上限仍未结束。 */
  timedOut: boolean;
}

export interface SyncRunner {
  readonly snapshot: Ref<SyncSnapshot | null>;
  readonly busy: Ref<boolean>;
  readonly errorMessage: Ref<string>;
  /** 提交一次同步并轮询到终态（或超时）。成功终态返回 true。
   *
   *  `components` 只在 kind=BOOK 时有意义：F06 的「首次抓取本书笔记」只请求
   *  `["ANNOTATIONS"]`，不把 DETAIL/PROGRESS 再抓一遍（复用现有契约，不新增接口）。
   *  缺省保持既有「同步本书」三组件行为，不改其他调用点。
   */
  start(kind: SyncRunKind, entryId?: string, components?: SyncComponentName[]): Promise<boolean>;
  /** 停止轮询（组件卸载时调用）。 */
  stop(): void;
}

export function createSyncRunner(owner: OwnerContext, sequencer: RequestSequencer): SyncRunner {
  const snapshot = shallowRef<SyncSnapshot | null>(null);
  const busy = ref(false);
  const errorMessage = ref("");
  let timer: number | undefined;

  const stop = () => {
    if (timer !== undefined) {
      window.clearTimeout(timer);
      timer = undefined;
    }
  };

  const poll = async (runId: string, token: RequestToken): Promise<boolean> => {
    for (let attempt = 0; attempt < POLL_LIMIT; attempt += 1) {
      await new Promise<void>((resolve) => {
        timer = window.setTimeout(resolve, POLL_INTERVAL_MS);
      });
      timer = undefined;
      if (!sequencer.isCurrent(`sync:${runId}`, token)) {
        return false;
      }
      const { data } = await getSyncRun(runId, owner, token);
      snapshot.value = {
        runId,
        state: data.state,
        message: data.message ?? "",
        components: data.components,
        timedOut: false,
      };
      if (isTerminalSyncState(data.state)) {
        return data.state === "SUCCEEDED";
      }
    }
    const current = snapshot.value;
    if (current) {
      snapshot.value = { ...current, timedOut: true };
    }
    return false;
  };

  const start = async (kind: SyncRunKind, entryId?: string,
                       components?: SyncComponentName[]): Promise<boolean> => {
    if (busy.value) {
      return false;
    }
    busy.value = true;
    errorMessage.value = "";
    const key = `sync-submit:${kind}:${entryId ?? "library"}`;
    const token = sequencer.begin(key);
    try {
      const created = await submitSyncRun(
        kind === "BOOK"
          ? { kind, entryId, components: components ?? ["DETAIL", "PROGRESS", "ANNOTATIONS"] }
          : { kind },
        owner,
        token,
      );
      if (!sequencer.isCurrent(key, token)) {
        return false;
      }
      sequencer.finish(key, token);
      const runId = created.data.runId;
      snapshot.value = {
        runId,
        state: "QUEUED",
        message: created.data.created ? "已提交同步作业" : "复用了进行中的同类作业",
        components: [],
        timedOut: false,
      };
      const pollToken = sequencer.begin(`sync:${runId}`);
      return await poll(runId, pollToken);
    } catch (error) {
      if (isRequestAbortedError(error)) {
        return false;
      }
      if (isYuejianApiError(error) && error.code === "SYNC_BUSY") {
        errorMessage.value = "已有同类同步在进行中，请等待完成后再试。";
      } else if (isYuejianApiError(error)) {
        errorMessage.value = formatUserErrorMessage(
          error.message,
          error.code,
          "同步提交失败，请稍后重试。",
        );
      } else {
        errorMessage.value = "同步提交失败，请稍后重试。";
      }
      return false;
    } finally {
      busy.value = false;
    }
  };

  return { snapshot, busy, errorMessage, start, stop };
}

/** 终态/中间态的中文短标签。 */
export function syncStateLabel(state: SyncRunState): string {
  switch (state) {
    case "QUEUED":
      return "排队中";
    case "RUNNING":
      return "运行中";
    case "SUCCEEDED":
      return "成功";
    case "PARTIAL":
      return "部分成功";
    case "FAILED":
      return "失败";
    case "INTERRUPTED":
      return "已中断";
    default:
      return state;
  }
}

/** 供页面展示：把作业快照压成一行文字。 */
export function describeSync(view: Pick<SyncRunView, "state" | "components">): string {
  const parts = [syncStateLabel(view.state)];
  view.components.forEach((component) => {
    const count =
      typeof component.itemCount === "number" ? `（${component.itemCount} 项）` : "";
    parts.push(`${component.name}: ${syncStateLabel(component.state as SyncRunState)}${count}`);
  });
  return parts.join(" · ");
}
