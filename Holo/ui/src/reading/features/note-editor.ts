// 私人笔记编辑器（Branch B08 / T09）。
//
// 承担的验收点：
// - 保存成功 → 重新读取服务端结果并通知父级刷新可见数据（emit `saved`）。
// - **409 `VERSION_CONFLICT` 绝不自动覆盖/重试**（DEC-012）：保留用户输入，给出明确提示，
//   并提供两个**用户可见的**出口：「重新加载服务端版本」与「保留我的输入并覆盖服务端」。
// - 导出：`GET O/private-notes/{entryId}/export` 返回 `text/markdown` 正文（不是 JSON 信封），
//   文件名取 `Content-Disposition`（RFC 5987 `filename*` 优先）。
// - 过时响应：同 entryId 的新装载/新保存会取消旧请求，旧响应回来时按序号丢弃。
// - **T5-F1（切换 entryId 必须换数据）**：`entryId` 变化时取消在途请求、清空上一本的
//   输入/冲突态并重新装载；调用方还应给 `<NoteEditor>` 传 `key`（两道防线，缺一不可）。
// - **T5-F2（保存期间的新输入不被覆盖）**：提交前记录 snapshot；响应回来时若用户自提交后
//   又改动过，**只更新版本号、不覆盖输入**，并如实提示「新改动尚未保存」。
//   注意分工：`RequestSequencer` 拦的是「过期响应」，拦不住「同一个请求期间的输入变化」。

import {
  defineComponent,
  getCurrentInstance,
  h,
  onUnmounted,
  ref,
  shallowRef,
  watch,
  type PropType,
} from "vue";

import { StatePanel } from "../components/state-panel";
import {
  exportPrivateNoteMarkdown,
  getPrivateNote,
  savePrivateNote,
  type OwnerContext,
} from "../../shared/api";
import type { NoteDetail } from "../../shared/contract";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../../shared/http";
import { createLoader, renderLoadState } from "./loadable";

/** 保存结果分类。`conflict` 必须交用户决定，其余为输入问题或可重试失败。 */
export type SaveOutcome =
  | { kind: "saved" }
  /** 保存成功，但用户在请求期间又改动了输入：版本号已更新，输入未被覆盖（T5-F2）。 */
  | { kind: "saved-stale"; revision: string | null }
  | { kind: "conflict"; message: string }
  | { kind: "rejected"; message: string }
  | { kind: "failed"; message: string; retryable: boolean };

/**
 * 把保存异常归类（纯函数，便于验证）。
 * 契约错误码：409 `VERSION_CONFLICT`（乐观锁不符）、428 `VERSION_REQUIRED`、
 * 400 `VALIDATION_FAILED`（含原始 HTML 被拒）、413 `CONTENT_TOO_LARGE`、
 * 422 `CAPABILITY_UNAVAILABLE`（非 BOOK/ALBUM）。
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

/** 浏览器下载一个 Markdown 文本（导出入口的落盘动作）。 */
function downloadMarkdown(text: string, filename: string): void {
  const blob = new Blob([text], { type: "text/markdown;charset=utf-8" });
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
  setup(props, { emit, expose }) {
    const sequencer = new RequestSequencer();
    const loader = createLoader<NoteDetail>(sequencer, () => false);

    const title = ref("");
    const markdown = ref("");
    const revision = shallowRef<string | null>(null);
    const exists = ref(false);
    const updatedAt = shallowRef<string | null>(null);
    const dirty = ref(false);
    const busy = ref(false);
    const outcome = shallowRef<SaveOutcome | null>(null);
    const exportMessage = ref("");

    watch(dirty, (val) => {
      emit("dirtyChange", val);
    });

    if (expose) {
      expose({
        isDirty: () => dirty.value,
      });
    }

    const seed = (detail: NoteDetail) => {
      title.value = detail.title;
      markdown.value = detail.markdown;
      revision.value = detail.revision ?? null;
      exists.value = detail.exists;
      updatedAt.value = detail.updatedAt ?? null;
      dirty.value = false;
    };

    /** 清空表单与全部瞬时状态（切换 entryId 时必须调用，避免把上一本的草稿带过来）。 */
    const resetForm = () => {
      title.value = "";
      markdown.value = "";
      revision.value = null;
      exists.value = false;
      updatedAt.value = null;
      dirty.value = false;
      outcome.value = null;
      exportMessage.value = "";
    };

    /** 用户自 `snapshot` 之后是否又改动过输入（T5-F2 的判定依据）。 */
    const editedSince = (snapshot: { title: string; markdown: string }): boolean =>
      title.value !== snapshot.title || markdown.value !== snapshot.markdown;

    /**
     * 应用保存结果（T5-F2）：用户未再改动 → 用服务端内容刷新表单；
     * 用户已改动 → **保留其输入**，只同步版本号并如实提示「新改动尚未保存」。
     */
    const applySaveResult = (
      data: NoteDetail,
      snapshot: { title: string; markdown: string },
    ) => {
      revision.value = data.revision ?? revision.value;
      exists.value = data.exists;
      updatedAt.value = data.updatedAt ?? null;
      if (editedSince(snapshot)) {
        dirty.value = true;
        outcome.value = { kind: "saved-stale", revision: revision.value };
        return;
      }
      title.value = data.title;
      markdown.value = data.markdown;
      dirty.value = false;
      outcome.value = { kind: "saved" };
    };

    const reload = async () => {
      const requested = props.entryId;
      outcome.value = null;
      await loader.load(`note:${requested}`, async (token) => {
        const { data } = await getPrivateNote(requested, props.owner, token);
        return data;
      });
      // 期间已切到别的条目（或本实例正被复用到另一本书）：本次装载结果作废，不写表单。
      if (props.entryId !== requested) {
        return;
      }
      const state = loader.state.value;
      if (state.status === "ready") {
        seed(state.data);
      }
    };

    const save = async () => {
      if (busy.value) {
        return;
      }
      const requested = props.entryId;
      // T5-F2：提交前记录用户输入；响应回来时据此判断是否需要「不覆盖」。
      const snapshot = { title: title.value, markdown: markdown.value };
      busy.value = true;
      outcome.value = null;
      const key = `note-save:${requested}`;
      const token = sequencer.begin(key);
      try {
        const { data } = await savePrivateNote(
          requested,
          {
            title: snapshot.title,
            markdown: snapshot.markdown,
            expectedRevision: revision.value,
          },
          props.owner,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        if (props.entryId !== requested) {
          // T5-F1：保存结果属于上一本书，绝不能写进当前表单。
          return;
        }
        applySaveResult(data, snapshot);
        emit("saved");
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        outcome.value = classifySaveError(error);
      } finally {
        busy.value = false;
      }
    };

    /**
     * 「保留我的输入并覆盖服务端」：用户显式选择后才执行。
     * 只做**一次**重新读取 + **一次**带新版本号的保存；再次 409 仍回到冲突态，绝不循环重试。
     */
    const overwriteWithServerRevision = async () => {
      if (busy.value) {
        return;
      }
      const requested = props.entryId;
      const snapshot = { title: title.value, markdown: markdown.value };
      busy.value = true;
      const key = `note-overwrite:${requested}`;
      const token = sequencer.begin(key);
      try {
        const latest = await getPrivateNote(requested, props.owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        const { data } = await savePrivateNote(
          requested,
          {
            title: snapshot.title,
            markdown: snapshot.markdown,
            expectedRevision: latest.data.revision ?? null,
          },
          props.owner,
          token,
        );
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        if (props.entryId !== requested) {
          return;
        }
        applySaveResult(data, snapshot);
        emit("saved");
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        outcome.value = classifySaveError(error);
      } finally {
        busy.value = false;
      }
    };

    const doExport = async () => {
      exportMessage.value = "";
      const key = `note-export:${props.entryId}`;
      const token = sequencer.begin(key);
      try {
        const result = await exportPrivateNoteMarkdown(props.entryId, props.owner, token);
        if (!sequencer.isCurrent(key, token)) {
          return;
        }
        sequencer.finish(key, token);
        const fallback = `${title.value.trim() || props.bookTitle || props.entryId}.md`;
        downloadMarkdown(result.text, parseDownloadFilename(result.contentDisposition) ?? fallback);
        exportMessage.value = "已导出 Markdown 文件。";
      } catch (error) {
        if (isRequestAbortedError(error)) {
          return;
        }
        exportMessage.value = isYuejianApiError(error)
          ? `${error.message}（${error.code}）`
          : "导出失败，请稍后重试。";
      }
    };

    // T5-F1 的第二道防线：entryId 变化时取消在途请求、清空上一本的草稿与冲突态并重新装载。
    // （第一道防线是调用方给 <NoteEditor> 传 `key`；只做其中一道都会在别的复用路径上复发。）
    watch(
      () => props.entryId,
      () => {
        sequencer.cancelAll();
        resetForm();
        void reload();
      },
    );

    /**
     * 有未保存修改时拦截页面的刷新/关闭。
     *
     * 这里**刻意不落 `localStorage`**：私人笔记正文属于三条红线里的「始终私密」，
     * 写进浏览器持久化存储会在共用设备上留下痕迹、并跨越会话存活。`beforeunload`
     * 只做一次即时提醒，不产生任何持久化副本。
     */
    const warnBeforeUnload = (event: BeforeUnloadEvent) => {
      if (!dirty.value) {
        return;
      }
      event.preventDefault();
      // 现代浏览器忽略自定义文案、只显示自带提示；但仍需 returnValue 才会触发提示。
      event.returnValue = "";
    };

    // 有组件实例时（真实运行）在卸载时取消在途请求并摘掉离开提示；直接调用 setup() 的单元测试
    // 没有实例，此时跳过注册，避免产生「onUnmounted called without active instance」的噪音警告。
    if (getCurrentInstance()) {
      window.addEventListener("beforeunload", warnBeforeUnload);
      onUnmounted(() => {
        window.removeEventListener("beforeunload", warnBeforeUnload);
        sequencer.cancelAll();
      });
    }

    void reload();

    const renderNotice = () => {
      const current = outcome.value;
      if (!current || current.kind === "saved" || current.kind === "saved-stale") {
        return null;
      }
      if (current.kind === "conflict") {
        return h("div", { class: "yuejian-feature__notice is-conflict", role: "alert" }, [
          h("p", { class: "yuejian-feature__notice-title" }, "保存冲突：服务端版本已变化"),
          h(
            "p",
            {},
            `${current.message}（你的输入已保留在编辑框里，未被覆盖。）`,
          ),
          h("div", { class: "yuejian-feature__actions" }, [
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button",
                onClick: () => void reload(),
              },
              "重新加载服务端版本（放弃我的修改）",
            ),
            h(
              "button",
              {
                type: "button",
                class: "yuejian-feature__button is-primary",
                onClick: () => void overwriteWithServerRevision(),
              },
              "保留我的输入并覆盖服务端",
            ),
          ]),
        ]);
      }
      return h(
        "div",
        { class: "yuejian-feature__notice is-error", role: "alert" },
        [
          h(
            "p",
            { class: "yuejian-feature__notice-title" },
            current.kind === "rejected" ? "保存被拒绝：请修改后重试" : "保存失败",
          ),
          h("p", {}, current.message),
        ],
      );
    };

    return () => {
      if (loader.state.value.status !== "ready") {
        return renderLoadState(loader.state.value, {
          empty: "笔记不存在",
          onRetry: () => void reload(),
          render: () => null,
        });
      }

      const statusLine = [
        exists.value ? `服务端版本 ${revision.value ?? "0"}` : "尚未创建（首次保存会新建）",
        updatedAt.value ? `最后更新 ${updatedAt.value}` : "",
        dirty.value ? "有未保存修改" : "",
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
            "重新加载",
          ),
        ]),
        h("label", { class: "yuejian-feature__field" }, [
          h("span", {}, "标题（≤120 码点，可留空）"),
          h("input", {
            type: "text",
            value: title.value,
            onInput: (event: Event) => {
              title.value = (event.target as HTMLInputElement).value;
              dirty.value = true;
            },
          }),
        ]),
        h("label", { class: "yuejian-feature__field" }, [
          h("span", {}, "正文（Markdown，UTF-8 ≤128 KiB；原始 HTML 会被服务端拒绝）"),
          h("textarea", {
            rows: 10,
            value: markdown.value,
            onInput: (event: Event) => {
              markdown.value = (event.target as HTMLTextAreaElement).value;
              dirty.value = true;
            },
          }),
        ]),
        h("div", { class: "yuejian-feature__actions" }, [
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button is-primary",
              disabled: busy.value,
              onClick: () => void save(),
            },
            busy.value ? "保存中…" : "保存",
          ),
          h(
            "button",
            {
              type: "button",
              class: "yuejian-feature__button",
              disabled: busy.value || !exists.value,
              onClick: () => void doExport(),
            },
            "导出 Markdown",
          ),
          h("span", { class: "yuejian-feature__hint" }, statusLine),
        ]),
        outcome.value?.kind === "saved"
          ? h("div", { class: "yuejian-feature__notice is-ok", role: "status" }, "已保存。")
          : null,
        outcome.value?.kind === "saved-stale"
          ? h(
              "div",
              { class: "yuejian-feature__notice is-conflict", role: "status" },
              `已保存服务端版本 ${outcome.value.revision ?? "?"}；你在保存期间的新改动尚未保存——编辑框里保留的是你的新内容，可再次点「保存」。`,
            )
          : null,
        renderNotice(),
        exportMessage.value
          ? h("div", { class: "yuejian-feature__notice", role: "status" }, exportMessage.value)
          : null,
        busy.value === false && dirty.value
          ? h("p", { class: "yuejian-feature__hint" }, "提示：离开页面前请先保存。")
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
