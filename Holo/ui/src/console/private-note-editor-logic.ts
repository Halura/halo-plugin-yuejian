import { ref, type Ref } from "vue";
import {
  getOwnerSession,
  getPrivateNote,
  listPrivateNotes,
  listShelf,
  savePrivateNote,
  type OwnerContext,
} from "../shared/api";
import type { NoteDetail, PrivateNotePatch } from "../shared/contract";
import { isYuejianApiError } from "../shared/http";

export interface EntryItem {
  entryId: string;
  title: string;
  author?: string | null;
}

export function detectImageInFiles(files: FileList | File[] | null | undefined): boolean {
  if (!files || files.length === 0) {
    return false;
  }
  for (let i = 0; i < files.length; i++) {
    const file = files[i];
    if (file && (file.type.startsWith("image/") || /\.(png|jpe?g|gif|webp|svg|bmp|ico)$/i.test(file.name))) {
      return true;
    }
  }
  return false;
}

export function detectImageInHtml(text: string): boolean {
  if (!text) {
    return false;
  }
  return /<img[\s>]/i.test(text) || /data:image\//i.test(text);
}

/**
 * Q7 与 Schema 自洽规则中明确禁止启用的富文本扩展列表。
 * - image / video / audio: Q7 规定不支持媒体内容；
 * - gallery: 相册包含图片；
 * - upload: 不支持媒体上传；
 * - iframe: 不支持外部嵌入；
 * - figure: content 表达式 `(image|video|audio)? figureCaption?` 强制引用媒体节点；
 *   当媒体节点被禁用时，ProseMirror 编译 schema 将抛出 SyntaxError 导致编辑器崩溃降级。
 */
export const BANNED_RICHTEXT_EXTENSIONS = [
  "image",
  "video",
  "audio",
  "gallery",
  "upload",
  "iframe",
  "figure",
] as const;

export type BannedRichTextExtension = (typeof BANNED_RICHTEXT_EXTENSIONS)[number];

export interface ExtensionsKitConfigOptions {
  placeholderText?: string;
  customOptions?: Record<string, unknown>;
}

/**
 * 为 PrivateNoteEditor 构建自洽的 ExtensionsKit 配置。
 * 显式排除/禁用所有媒体、上传、外嵌与 figure 扩展，保留段落、标题、列表、表格、代码块等文本富文本扩展。
 */
export function buildExtensionsKitOptions(options?: ExtensionsKitConfigOptions): Record<string, unknown> {
  const config: Record<string, unknown> = {};

  // 显式将所有禁用项置为 false
  for (const ext of BANNED_RICHTEXT_EXTENSIONS) {
    config[ext] = false;
  }

  // placeholder 配置
  config.placeholder = {
    placeholder: options?.placeholderText ?? "在此输入富文本正文（本批次不支持插入图片）...",
  };

  // 允许合法的自定义选项，但禁止传入/开启已被禁用的扩展
  if (options?.customOptions) {
    for (const [key, value] of Object.entries(options.customOptions)) {
      if (!BANNED_RICHTEXT_EXTENSIONS.includes(key as BannedRichTextExtension)) {
        config[key] = value;
      }
    }
  }

  return config;
}

/**
 * 校验 ExtensionsKit 配置是否自洽且满足 Q7 规范：
 * - 只要 image/video/audio 被禁用，figure 必须同时被禁用（防止 ProseMirror 抛 SyntaxError 导致降级）；
 * - 所有 BANNED_RICHTEXT_EXTENSIONS 必须显式为 false。
 */
export function validateExtensionsOptions(options: Record<string, unknown>): {
  valid: boolean;
  errors: string[];
} {
  const errors: string[] = [];
  for (const banned of BANNED_RICHTEXT_EXTENSIONS) {
    if (options[banned] !== false) {
      errors.push(`禁止项 ${banned} 未被禁用`);
    }
  }
  const mediaDisabled = options.image === false || options.video === false || options.audio === false;
  if (mediaDisabled && options.figure !== false) {
    errors.push("当 image/video/audio 被禁用时，figure 必须同时被禁用，否则将触发 ProseMirror SyntaxError 导致降级");
  }
  return { valid: errors.length === 0, errors };
}

/**
 * 从 URL search 或 hash 中提取 entryId 参数（用于 /console/yuejian/notes?entryId=... 自动选定条目）。
 */
export function getEntryIdFromQuery(locationSearch?: string, locationHash?: string): string | null {
  const searchStr = locationSearch ?? (typeof window !== "undefined" ? window.location.search : "");
  if (searchStr) {
    const val = new URLSearchParams(searchStr).get("entryId");
    if (val?.trim()) {
      return val.trim();
    }
  }
  const hashStr = locationHash ?? (typeof window !== "undefined" ? window.location.hash : "");
  if (hashStr) {
    const qIndex = hashStr.indexOf("?");
    if (qIndex !== -1) {
      const val = new URLSearchParams(hashStr.slice(qIndex)).get("entryId");
      if (val?.trim()) {
        return val.trim();
      }
    }
  }
  return null;
}

export interface PrivateNoteEditorController {
  owner: Ref<OwnerContext | null>;
  loading: Ref<boolean>;
  saving: Ref<boolean>;
  selectedEntryId: Ref<string>;
  entryTitle: Ref<string>;
  entryAuthor: Ref<string>;
  title: Ref<string>;
  bodyHtml: Ref<string>;
  revision: Ref<string | null>;
  noteExists: Ref<boolean>;
  dirty: Ref<boolean>;
  conflict: Ref<boolean>;
  conflictMessage: Ref<string>;
  isTombstone: Ref<boolean>;
  errorMessage: Ref<string>;
  statusMessage: Ref<string>;
  imageBlockedMessage: Ref<string>;
  searchQuery: Ref<string>;
  searchResults: Ref<EntryItem[]>;
  searching: Ref<boolean>;
  initSession: () => Promise<void>;
  searchEntries: (q?: string) => Promise<void>;
  selectEntry: (entryId: string, meta?: { title?: string; author?: string | null }) => Promise<void>;
  save: () => Promise<boolean>;
  reloadServerVersion: () => Promise<void>;
  overwriteServerVersion: () => Promise<boolean>;
  handlePaste: (event: ClipboardEvent) => boolean;
  handleDrop: (event: DragEvent) => boolean;
  clearImageBlocked: () => void;
  initFromQuery: (search?: string, hash?: string) => Promise<string | null>;
}

export function usePrivateNoteEditor(initialOwner?: OwnerContext): PrivateNoteEditorController {
  const owner = ref<OwnerContext | null>(initialOwner ?? null);
  const loading = ref(false);
  const saving = ref(false);
  const selectedEntryId = ref("");
  const entryTitle = ref("");
  const entryAuthor = ref("");
  const title = ref("");
  const bodyHtml = ref("");
  const revision = ref<string | null>(null);
  const noteExists = ref(false);
  const dirty = ref(false);
  const conflict = ref(false);
  const conflictMessage = ref("");
  const isTombstone = ref(false);
  const errorMessage = ref("");
  const statusMessage = ref("");
  const imageBlockedMessage = ref("");
  const searchQuery = ref("");
  const searchResults = ref<EntryItem[]>([]);
  const searching = ref(false);

  const initSession = async (): Promise<void> => {
    if (owner.value?.csrfToken) {
      return;
    }
    try {
      const res = await getOwnerSession();
      if (res.data?.csrfToken) {
        owner.value = { csrfToken: res.data.csrfToken };
      }
    } catch {
      // 降级尝试 Console 端点
      try {
        const consoleRes = await fetch("/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/session", {
          credentials: "same-origin",
        });
        if (consoleRes.ok) {
          const json = (await consoleRes.json()) as { data?: { csrfToken?: string } };
          if (json.data?.csrfToken) {
            owner.value = { csrfToken: json.data.csrfToken };
          }
        }
      } catch {
        // 无会话状态
      }
    }
  };

  const searchEntries = async (q?: string): Promise<void> => {
    const keyword = (q ?? searchQuery.value).trim();
    searching.value = true;
    errorMessage.value = "";
    try {
      const o = owner.value ?? { csrfToken: "" };
      const shelfPromise = listShelf({ q: keyword || undefined, size: 20 }, o).catch(() => null);
      const notesPromise = listPrivateNotes({ q: keyword || undefined, size: 20 }, o).catch(() => null);
      const [shelfRes, notesRes] = await Promise.all([shelfPromise, notesPromise]);

      const itemsMap = new Map<string, EntryItem>();
      if (shelfRes?.data?.items) {
        for (const item of shelfRes.data.items) {
          if (item.entryId) {
            itemsMap.set(item.entryId, {
              entryId: item.entryId,
              title: item.title || item.entryId,
              author: item.author,
            });
          }
        }
      }
      if (notesRes?.data?.items) {
        for (const item of notesRes.data.items) {
          if (item.entryId && !itemsMap.has(item.entryId)) {
            itemsMap.set(item.entryId, {
              entryId: item.entryId,
              title: item.bookTitle || item.title || item.entryId,
              author: item.author,
            });
          }
        }
      }
      searchResults.value = Array.from(itemsMap.values());
    } catch (err) {
      errorMessage.value = err instanceof Error ? err.message : "条目搜索失败";
    } finally {
      searching.value = false;
    }
  };

  const selectEntry = async (
    entryId: string,
    meta?: { title?: string; author?: string | null },
  ): Promise<void> => {
    if (!entryId) {
      return;
    }
    selectedEntryId.value = entryId;
    entryTitle.value = meta?.title ?? entryId;
    entryAuthor.value = meta?.author ?? "";
    loading.value = true;
    errorMessage.value = "";
    statusMessage.value = "";
    conflict.value = false;
    conflictMessage.value = "";
    isTombstone.value = false;
    imageBlockedMessage.value = "";

    try {
      const o = owner.value ?? { csrfToken: "" };
      const res = await getPrivateNote(entryId, o);
      const detail: NoteDetail = res.data;
      title.value = detail.title || "";
      bodyHtml.value = detail.bodyHtml ?? detail.markdown ?? "";
      revision.value = detail.revision ?? null;
      noteExists.value = detail.exists;
      dirty.value = false;
    } catch (err) {
      if (isYuejianApiError(err)) {
        errorMessage.value = err.message;
      } else {
        errorMessage.value = err instanceof Error ? err.message : "加载笔记失败";
      }
    } finally {
      loading.value = false;
    }
  };

  const save = async (): Promise<boolean> => {
    if (!selectedEntryId.value || saving.value) {
      return false;
    }
    saving.value = true;
    errorMessage.value = "";
    statusMessage.value = "";
    conflict.value = false;
    conflictMessage.value = "";
    isTombstone.value = false;

    const patch: PrivateNotePatch = {
      title: title.value,
      bodyHtml: bodyHtml.value,
      expectedRevision: revision.value,
    };

    try {
      const o = owner.value ?? { csrfToken: "" };
      const res = await savePrivateNote(selectedEntryId.value, patch, o);
      const saved: NoteDetail = res.data;
      revision.value = saved.revision ?? null;
      noteExists.value = true;
      dirty.value = false;
      statusMessage.value = `保存成功（版本号：${revision.value ?? "0"}）`;
      return true;
    } catch (err) {
      if (isYuejianApiError(err)) {
        if (err.code === "VERSION_CONFLICT") {
          conflict.value = true;
          conflictMessage.value = err.message || "服务端版本已变更（409 VERSION_CONFLICT）";
          isTombstone.value = err.message.includes("笔记正在删除");
        } else if (err.code === "CONTENT_TOO_LARGE") {
          errorMessage.value = err.message || "正文过长，超出 512 KiB 上限，已保留当前输入";
        } else {
          errorMessage.value = err.message || `保存失败（${err.code}）`;
        }
      } else {
        errorMessage.value = err instanceof Error ? err.message : "保存请求失败，请稍后重试";
      }
      return false;
    } finally {
      saving.value = false;
    }
  };

  const reloadServerVersion = async (): Promise<void> => {
    if (!selectedEntryId.value) {
      return;
    }
    loading.value = true;
    errorMessage.value = "";
    try {
      const o = owner.value ?? { csrfToken: "" };
      const res = await getPrivateNote(selectedEntryId.value, o);
      const detail: NoteDetail = res.data;
      title.value = detail.title || "";
      bodyHtml.value = detail.bodyHtml ?? detail.markdown ?? "";
      revision.value = detail.revision ?? null;
      noteExists.value = detail.exists;
      dirty.value = false;
      conflict.value = false;
      conflictMessage.value = "";
      isTombstone.value = false;
      statusMessage.value = "已重新加载服务端版本（本地未保存内容已覆盖）";
    } catch (err) {
      errorMessage.value = err instanceof Error ? err.message : "重新加载失败";
    } finally {
      loading.value = false;
    }
  };

  const overwriteServerVersion = async (): Promise<boolean> => {
    if (!selectedEntryId.value || saving.value) {
      return false;
    }
    saving.value = true;
    errorMessage.value = "";
    statusMessage.value = "";

    try {
      const o = owner.value ?? { csrfToken: "" };
      // 1. 获取最新 revision
      const getRes = await getPrivateNote(selectedEntryId.value, o);
      const latestRevision = getRes.data.revision ?? null;

      // 2. 用最新 revision 覆盖提交
      const patch: PrivateNotePatch = {
        title: title.value,
        bodyHtml: bodyHtml.value,
        expectedRevision: latestRevision,
      };
      const saveRes = await savePrivateNote(selectedEntryId.value, patch, o);
      revision.value = saveRes.data.revision ?? null;
      noteExists.value = true;
      dirty.value = false;
      conflict.value = false;
      conflictMessage.value = "";
      isTombstone.value = false;
      statusMessage.value = `已保留当前输入并成功覆盖服务端版本（最新版本号：${revision.value ?? "0"}）`;
      return true;
    } catch (err) {
      if (isYuejianApiError(err)) {
        if (err.code === "VERSION_CONFLICT") {
          conflict.value = true;
          conflictMessage.value = err.message || "再次发生版本冲突，已保留当前输入，请重试";
          isTombstone.value = err.message.includes("笔记正在删除");
        } else {
          errorMessage.value = err.message || `覆盖失败（${err.code}）`;
        }
      } else {
        errorMessage.value = err instanceof Error ? err.message : "覆盖请求失败";
      }
      return false;
    } finally {
      saving.value = false;
    }
  };

  const handlePaste = (event: ClipboardEvent): boolean => {
    const files = event.clipboardData?.files;
    if (detectImageInFiles(files)) {
      event.preventDefault();
      imageBlockedMessage.value = "本批次不支持图片";
      return true;
    }
    const html = event.clipboardData?.getData("text/html") ?? "";
    const plain = event.clipboardData?.getData("text/plain") ?? "";
    if (detectImageInHtml(html) || detectImageInHtml(plain)) {
      event.preventDefault();
      imageBlockedMessage.value = "本批次不支持图片";
      return true;
    }
    return false;
  };

  const handleDrop = (event: DragEvent): boolean => {
    const files = event.dataTransfer?.files;
    if (detectImageInFiles(files)) {
      event.preventDefault();
      imageBlockedMessage.value = "本批次不支持图片";
      return true;
    }
    const html = event.dataTransfer?.getData("text/html") ?? "";
    const plain = event.dataTransfer?.getData("text/plain") ?? "";
    if (detectImageInHtml(html) || detectImageInHtml(plain)) {
      event.preventDefault();
      imageBlockedMessage.value = "本批次不支持图片";
      return true;
    }
    return false;
  };

  const clearImageBlocked = (): void => {
    imageBlockedMessage.value = "";
  };

  const initFromQuery = async (search?: string, hash?: string): Promise<string | null> => {
    const entryId = getEntryIdFromQuery(search, hash);
    if (!entryId) {
      return null;
    }
    const matched = searchResults.value.find((item) => item.entryId === entryId);
    await selectEntry(entryId, matched ? { title: matched.title, author: matched.author } : undefined);
    return entryId;
  };

  return {
    owner,
    loading,
    saving,
    selectedEntryId,
    entryTitle,
    entryAuthor,
    title,
    bodyHtml,
    revision,
    noteExists,
    dirty,
    conflict,
    conflictMessage,
    isTombstone,
    errorMessage,
    statusMessage,
    imageBlockedMessage,
    searchQuery,
    searchResults,
    searching,
    initSession,
    searchEntries,
    selectEntry,
    save,
    reloadServerVersion,
    overwriteServerVersion,
    handlePaste,
    handleDrop,
    clearImageBlocked,
    initFromQuery,
  };
}
