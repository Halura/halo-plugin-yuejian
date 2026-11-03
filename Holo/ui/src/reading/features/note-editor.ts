// 私人笔记只读查看与导出（F05-7 / B08）。
//
// 承担的验收点：
// - F05-7：Reading 前台笔记改为只读模式，编辑全迁 Console，移除保存按钮与 PUT 调用。
// - 展示：只读展示服务端净化的 `bodyHtml`；提供「去 Console 编辑」入口（指向 Console 笔记页）。
// - 导出：`GET O/private-notes/{entryId}/export` 返回 `text/html` 正文，文件名取 `Content-Disposition`，
//   按钮文案为「导出 HTML」。
// - 过时响应：同 entryId 的新装载会取消旧请求，旧响应回来时按序号丢弃。
// - T5-F1（切换 entryId 必须换数据）：`entryId` 变化时取消在途请求、清空上一本并重新装载。

import {
  defineComponent,
  h,
  ref,
  shallowRef,
  watch,
  type PropType,
} from "vue";

import { StatePanel } from "../components/state-panel";
import {
  exportPrivateNoteMarkdown,
  getPrivateNote,
  type OwnerContext,
} from "../../shared/api";
import type { NoteDetail } from "../../shared/contract";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../../shared/http";
import { createLoader, renderLoadState } from "./loadable";
import { formatLocalDateTime } from "../../shared/format";

/** 保存结果分类（保留类型以兼容旧模块引用）。 */
export type SaveOutcome =
  | { kind: "saved" }
  | { kind: "saved-stale"; revision: string | null }
  | { kind: "conflict"; message: string }
  | { kind: "rejected"; message: string }
  | { kind: "failed"; message: string; retryable: boolean };

/**
 * 把保存异常归类（纯函数，保留用于异常诊断与测试兼容）。
 */
export function classifySaveError(error: unknown): SaveOutcome {
  if (isYuejianApiError(error)) {
    if (error.code === "VERSION_CONFLICT") {
      return { kind: "conflict", message: error.message };
    }
    if (
      error.code === "VERSION_REQUIRED" ||
      error.code === "VALIDATION_FAILED" ||
      error.code === "CONTENT_TOO_LARGE" ||
      error.code === "CAPABILITY_UNAVAILABLE"
    ) {
      return { kind: "rejected", message: error.message };
    }
    return { kind: "failed", message: error.message, retryable: error.retryable };
  }
  return { kind: "failed", message: "保存失败，请稍后重试", retryable: true };
}

/** 从 `Content-Disposition` 解析文件名（RFC 5987 `filename*` 优先，其次带引号的 `filename=`）。纯函数。 */
export function parseDownloadFilename(header: string | null): string | null {
  if (!header) {
    return null;
  }
  const encoded = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(header);
  if (encoded) {
    try {
      return decodeURIComponent(encoded[1].trim());
    } catch {
      return null;
    }
  }
  const quoted = /filename\s*=\s*"([^"]*)"/i.exec(header);
  if (quoted) {
    return quoted[1];
  }
  const plain = /filename\s*=\s*([^;]+)/i.exec(header);
  return plain ? plain[1].trim() : null;
}

/** 浏览器下载 HTML 文本（导出入口的落盘动作）。 */
export function downloadHtml(text: string, filename: string): void {
  if (typeof document === "undefined") {
    return;
  }
  const blob = new Blob([text], { type: "text/html;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.rel = "noopener";
  document.body.append(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

export const NoteEditor = defineComponent({
  name: "YuejianNoteEditor",
  props: {
    entryId: { type: String, required: true },
    /** 主人能力凭证（访客拿不到 → 结构上无法渲染本组件）。 */
    owner: { type: Object as PropType<OwnerContext>, required: true },
    /** 展示用书名（可选）。 */
    bookTitle: { type: String, default: "" },
  },
  emits: {
    saved: () => true,
    dirtyChange: (dirty: boolean) => typeof dirty === "boolean",
  },
  setup(props, { expose }) {
    const sequencer = new RequestSequencer();
    const loader = createLoader<NoteDetail>(sequencer, () => false);

    const title = ref("");
    const bodyHtml = ref("");
    const revision = shallowRef<string | null>(null);
    const exists = ref(false);
    const updatedAt = shallowRef<string | null>(null);
    const busy = ref(false);
    const exportMessage = ref("");

    if (expose) {
      expose({
        isDirty: () => false,
      });
    }

    const seed = (detail: NoteDetail) => {
      title.value = detail.title || "";
      bodyHtml.value = detail.bodyHtml ?? detail.markdown ?? "";
      revision.value = detail.revision ?? null;
      exists.value = detail.exists;
      updatedAt.value = detail.updatedAt ?? null;
    };

    /** 清空展示内容（切换 entryId 时必须调用，避免残留上一本笔记）。 */
    const resetForm = () => {
      title.value = "";
      bodyHtml.value = "";
      revision.value = null;
      exists.value = false;
      updatedAt.value = null;
      exportMessage.value = "";
    };

    const reload = async () => {
      const requested = props.entryId;
      exportMessage.value = "";
      await loader.load(`note:${requested}`, async (token) => {
        const { data } = await getPrivateNote(requested, props.owner, token);
        return data;
      });
      // 期间已切到别的条目：本次装载结果作废，不写界面。
      if (props.entryId !== requested) {
        return;
      }
      const state = loader.state.value;
      if (state.status === "ready") {
        seed(state.data);
      }
    };

    const doExport = async () => {
      exportMessage.value = "";
      busy.value = true;
      const key = `note-export:${props.entryId}`;
      const token = sequencer.begin(key);
      try {
        const result = await exportPrivateNoteMarkdown(props.entryId, props.owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        const fallback = `${title.value.trim() || props.bookTitle || props.entryId}.html`;
        downloadHtml(result.text, parseDownloadFilename(result.contentDisposition) ?? fallback);
        exportMessage.value = "已导出 HTML 文件。";
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        exportMessage.value = isYuejianApiError(error)
          ? `${error.message}（${error.code}）`
          : "导出失败，请稍后重试。";
      } finally {
        busy.value = false;
      }
    };

    // T5-F1：entryId 变化时取消在途请求、清空上一本笔记并重新装载。
    watch(
      () => props.entryId,
      () => {
        sequencer.cancelAll();
        resetForm();
        void reload();
      },
    );

    void reload();

    return () => {
      if (loader.state.value.status !== "ready") {
        return renderLoadState(loader.state.value, {
          empty: "笔记不存在",
          onRetry: () => void reload(),
          render: () => null,
        });
      }

      const consoleEditUrl = `/console/yuejian/notes?entryId=${encodeURIComponent(props.entryId)}`;
      const statusLine = [
        exists.value ? `服务端版本 ${revision.value ?? "0"}` : "尚未创建笔记",
        // BL-04 / D2=A：时间点按浏览器本地时区显示并标注时区（不再直出后端 ISO 串）。
        updatedAt.value ? `最后更新 ${formatLocalDateTime(updatedAt.value)}` : "",
      ]
        .filter(Boolean)
        .join(" · ");

      return h("section", { class: "yuejian-feature__editor" }, [
        h("div", { class: "yuejian-feature__editor-head" }, [
          h(
            "h3",
            { class: "yuejian-feature__editor-title" },
            props.bookTitle ? `私人笔记 · ${props.bookTitle}` : "私人笔记",
          ),
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              disabled: busy.value,
              onClick: () => void reload(),
            },
            "刷新",
          ),
        ]),
        title.value
          ? h("div", { class: "yuejian-feature__field" }, [
              h("h4", { class: "yuejian-feature__note-title" }, title.value),
            ])
          : null,
        h("div", { class: "yuejian-feature__field" }, [
          h("div", {
            class: "yuejian-feature__note-body markdown-body",
            innerHTML: exists.value
              ? bodyHtml.value || "<p class=\"yuejian-feature__empty-note\">（笔记内容为空）</p>"
              : "<p class=\"yuejian-feature__empty-note\">当前书籍尚未创建私人笔记。如需记录，请前往 Console 编辑。</p>",
          }),
        ]),
        h("div", { class: "yuejian-feature__actions" }, [
          h(
            "a",
            {
              class: "yuejian-feature__button is-primary",
              href: consoleEditUrl,
              target: "_blank",
              rel: "noopener",
            },
            "去 Console 编辑",
          ),
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              disabled: busy.value || !exists.value,
              onClick: () => void doExport(),
            },
            "导出 HTML",
          ),
          h("span", { class: "yuejian-feature__hint" }, statusLine),
        ]),
        exportMessage.value
          ? h("div", { class: "yuejian-feature__notice", role: "status" }, exportMessage.value)
          : null,
      ]);
    };
  },
});

/** 无身份时的占位（理论上不可达：主人标签只在探测到主人后才渲染）。 */
export function renderOwnerOnly(): ReturnType<typeof h> {
  return h(StatePanel, {
    variant: "info",
    title: "私人笔记仅主人可见",
    description: "当前会话被判定为访客。",
  });
}
