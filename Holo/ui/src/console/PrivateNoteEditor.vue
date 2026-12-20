<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ExtensionsKit, RichTextEditor, useEditor } from "@halo-dev/richtext-editor";
import {
  CONFLICT_PANEL_TITLE,
  ENTRY_BOOK_TITLE_PLACEHOLDER,
  buildExtensionsKitOptions,
  conflictSafeHint,
  entryBookTitleDisplay,
  usePrivateNoteEditor,
  type EntryItem,
} from "./private-note-editor-logic";
import { createPrivateImageNode } from "./private-note-image-node";

const controller = usePrivateNoteEditor();

const editorLoaded = ref(false);

// 配置 Halo 原生富文本编辑器：宿主图片、相册、视频、音频、上传与 figure 仍全部禁用；
// 通过 customExtensions 注入自建受限图片节点 yuejianImage（只输出安全 <img>，无附件库入口）。
let editor: any = null;
try {
  editor = useEditor({
    content: controller.bodyHtml.value,
    extensions: [
      ExtensionsKit.configure(buildExtensionsKitOptions({ customExtensions: [createPrivateImageNode()] })),
    ],
    editorProps: {
      handleDrop(_view: unknown, event: DragEvent) {
        return controller.handleDrop(event);
      },
      handlePaste(_view: unknown, event: ClipboardEvent) {
        return controller.handlePaste(event);
      },
    },
    onUpdate({ editor: ed }: { editor: { getHTML: () => string } }) {
      controller.onEditorContentChange(ed.getHTML());
    },
  });
  editorLoaded.value = true;
} catch {
  // 无富文本编辑器运行环境（降级支持）
  editorLoaded.value = false;
}

/** 将一段安全 <img> HTML 插入当前光标位置（失败时返回 false，由 controller 兜底追加）。 */
function insertImageHtml(html: string): boolean {
  const instance = editor?.value;
  if (!instance || typeof instance.chain !== "function") {
    return false;
  }
  try {
    if (typeof instance.isDestroyed === "boolean" && instance.isDestroyed) {
      return false;
    }
    return instance.chain().focus().insertContent(html).run();
  } catch {
    return false;
  }
}

controller.setImageInserter(insertImageHtml);

// 当外部加载新笔记或重载时，同步更新富文本编辑器内容（D-1 保护：同步过程绝不标记 dirty）
watch(
  () => controller.bodyHtml.value,
  async (newHtml) => {
    if (editor?.value && typeof editor.value.getHTML === "function") {
      const current = editor.value.getHTML();
      if (current !== newHtml) {
        controller.isSyncing.value = true;
        try {
          editor.value.commands?.setContent?.(newHtml || "", { emitUpdate: false });
        } finally {
          controller.dirty.value = false;
          await nextTick();
          controller.dirty.value = false;
          controller.isSyncing.value = false;
        }
      }
    }
  },
);

const hasSelected = computed(() => !!controller.selectedEntryId.value);
const showImageUrlInput = ref(false);
const imageUrlInput = ref("");
const imageAltInput = ref("");
const imageFileInput = ref<HTMLInputElement | null>(null);

function onInsertImageUrl(): void {
  const ok = controller.insertImage({ src: imageUrlInput.value.trim(), alt: imageAltInput.value.trim() || null });
  if (ok) {
    imageUrlInput.value = "";
    imageAltInput.value = "";
    showImageUrlInput.value = false;
  }
}

function triggerImageFilePicker(): void {
  controller.clearImageBlocked();
  const input = imageFileInput.value;
  if (input) {
    input.value = "";
    input.click();
  }
}

function onPickImageFiles(event: Event): void {
  const input = event.target as HTMLInputElement | null;
  const files = input?.files;
  if (!files || files.length === 0) {
    return;
  }
  void controller.uploadImageFiles(files);
  if (input) {
    input.value = "";
  }
}

onMounted(async () => {
  controller.isSyncing.value = true;
  try {
    await controller.initSession();
    await controller.searchEntries();
    await controller.initFromQuery();
    await nextTick();
  } finally {
    controller.dirty.value = false;
    controller.isSyncing.value = false;
  }
});

// 离开页面：取消在途图片上传并解除注入函数，迟到的上传结果不会写回正文。
onBeforeUnmount(() => {
  controller.cancelImageUploads();
  controller.setImageInserter(null);
});
</script>

<template>
  <div class="yuejian-note-editor">
    <header class="yuejian-note-editor__header">
      <h2>私人笔记编辑</h2>
      <p class="yuejian-note-editor__lead">
        微信读书条目富文本笔记（唯一正文存储为 HTML）。支持插入 http/https 图片外链，或上传本地 PNG/JPEG（单张 ≤5 MiB、每边 ≤4096 像素）。本地上传的图片只保存在本站私有空间，只有站长本人登录后可看；外链图片打开时由浏览器直接向原网站加载。
      </p>
    </header>

    <!-- 条目选择与搜索区 -->
    <section class="yuejian-note-editor__selector">
      <div class="yuejian-note-editor__search-bar">
        <input
          v-model="controller.searchQuery.value"
          type="text"
          placeholder="搜索书架书籍或已有笔记..."
          @keydown.enter.prevent="controller.searchEntries()"
        />
        <button
          type="button"
          :disabled="controller.searching.value"
          @click="controller.searchEntries()"
        >
          {{ controller.searching.value ? "搜索中…" : "搜索" }}
        </button>
      </div>

      <div v-if="controller.searchResults.value.length > 0" class="yuejian-note-editor__results">
        <span class="yuejian-note-editor__results-title">快捷选择条目：</span>
        <div class="yuejian-note-editor__results-tags">
          <button
            v-for="item in controller.searchResults.value"
            :key="item.entryId"
            type="button"
            class="yuejian-note-editor__tag"
            :class="{ active: controller.selectedEntryId.value === item.entryId }"
            @click="controller.selectEntry(item.entryId, item)"
          >
            {{ item.title || ENTRY_BOOK_TITLE_PLACEHOLDER }}
            <small v-if="item.author">({{ item.author }})</small>
          </button>
        </div>
      </div>
    </section>

    <!-- 提示与状态区域 -->
    <div
      v-if="controller.imageBlockedMessage.value"
      class="yuejian-note-editor__banner yuejian-note-editor__banner--warning"
      role="alert"
    >
      <span>{{ controller.imageBlockedMessage.value }}</span>
      <button
        type="button"
        class="yuejian-note-editor__close-btn"
        @click="controller.clearImageBlocked"
      >
        ✕
      </button>
    </div>

    <div
      v-if="controller.statusMessage.value"
      class="yuejian-note-editor__banner yuejian-note-editor__banner--success"
      role="status"
    >
      {{ controller.statusMessage.value }}
    </div>

    <div
      v-if="controller.errorMessage.value"
      class="yuejian-note-editor__banner yuejian-note-editor__banner--error"
      role="alert"
    >
      {{ controller.errorMessage.value }}
    </div>

    <!-- 409 冲突解决面板（F-3：中性标题「保存未完成」，无错误码；笔记删除中仅有重试，普通冲突两步确认覆盖）
         BL-02：删除中只显示服务端核心说明一次 + 一句保留输入提示，不再重复删除中说明、不出现内部术语。 -->
    <div
      v-if="controller.conflict.value"
      class="yuejian-note-editor__conflict-panel"
      role="alert"
    >
      <div class="yuejian-note-editor__conflict-header">
        <strong>{{ CONFLICT_PANEL_TITLE }}</strong>
        <p class="yuejian-note-editor__conflict-desc">
          {{ controller.conflictMessage.value }}
        </p>
        <p class="yuejian-note-editor__conflict-safe">
          {{ conflictSafeHint(controller.isTombstone.value) }}
        </p>
      </div>

      <!-- 二次确认覆盖步骤 -->
      <div
        v-if="!controller.isTombstone.value && controller.confirmingOverwrite.value"
        class="yuejian-note-editor__overwrite-confirm"
      >
        <p class="yuejian-note-editor__confirm-warning">
          ⚠️ 确定要覆盖服务端版本吗？此操作将以当前编辑器的内容强制替换服务端所有修改，不可撤销。
        </p>
        <div class="yuejian-note-editor__conflict-actions">
          <button
            type="button"
            class="yuejian-note-editor__btn yuejian-note-editor__btn--secondary"
            :disabled="controller.saving.value"
            @click="controller.cancelOverwrite"
          >
            取消
          </button>
          <button
            type="button"
            class="yuejian-note-editor__btn yuejian-note-editor__btn--danger"
            :disabled="controller.saving.value || controller.loading.value"
            @click="controller.overwriteServerVersion"
          >
            {{ controller.saving.value ? "正在覆盖…" : "确认覆盖服务端" }}
          </button>
        </div>
      </div>

      <!-- 普通冲突两出口，笔记删除中仅重试 -->
      <div v-else class="yuejian-note-editor__conflict-actions">
        <!-- 笔记删除中 409：仅有重试，绝不显示覆盖服务端 -->
        <template v-if="controller.isTombstone.value">
          <button
            type="button"
            class="yuejian-note-editor__btn yuejian-note-editor__btn--primary"
            :disabled="controller.saving.value || controller.loading.value"
            @click="controller.retrySave"
          >
            {{ controller.saving.value ? "重试中…" : "稍后重试" }}
          </button>
        </template>
        <!-- 普通 409：显示两出口 -->
        <template v-else>
          <button
            type="button"
            class="yuejian-note-editor__btn yuejian-note-editor__btn--secondary"
            :disabled="controller.saving.value || controller.loading.value"
            @click="controller.reloadServerVersion"
          >
            重新加载服务端版本（丢弃本地编辑）
          </button>
          <button
            type="button"
            class="yuejian-note-editor__btn yuejian-note-editor__btn--danger"
            :disabled="controller.saving.value || controller.loading.value"
            @click="controller.requestOverwriteConfirmation"
          >
            保留我的输入并覆盖服务端
          </button>
        </template>
      </div>
    </div>

    <!-- 笔记编辑主区域 -->
    <section v-if="hasSelected" class="yuejian-note-editor__main">
      <div class="yuejian-note-editor__meta-bar">
        <div class="yuejian-note-editor__entry-info">
          <!-- BL-03：主标题是**书名**（读不到时给「书名暂缺」占位），entryId 只作次要标识。 -->
          <span>当前条目：</span>
          <strong>{{ entryBookTitleDisplay(controller.entryTitle.value, controller.entryMetaLoading.value) }}</strong>
          <span v-if="controller.entryAuthor.value" class="yuejian-note-editor__entry-author">
            {{ controller.entryAuthor.value }}
          </span>
          <code class="yuejian-note-editor__entry-id">{{ controller.selectedEntryId.value }}</code>
        </div>
        <div class="yuejian-note-editor__revision-info">
          <span>状态：</span>
          <span :class="controller.noteExists.value ? 'text-ok' : 'text-muted'">
            {{ controller.noteExists.value ? `已创建（修订版本：${controller.revision.value ?? "0"}）` : "未创建（新笔记）" }}
          </span>
          <span v-if="controller.dirty.value" class="yuejian-note-editor__dirty-badge">未保存修改</span>
        </div>
      </div>

      <div class="yuejian-note-editor__field">
        <label for="yuejian-note-title">标题（选填，≤120 字）</label>
        <input
          id="yuejian-note-title"
          v-model="controller.title.value"
          type="text"
          maxlength="120"
          placeholder="请输入笔记标题..."
          @input="controller.dirty.value = true"
        />
      </div>

      <div class="yuejian-note-editor__image-tools">
        <button
          type="button"
          class="yuejian-note-editor__btn"
          :disabled="controller.loading.value || controller.uploadingImageCount.value > 0"
          @click="showImageUrlInput = !showImageUrlInput"
        >
          {{ showImageUrlInput ? "收起外链输入" : "插入图片外链" }}
        </button>
        <button
          type="button"
          class="yuejian-note-editor__btn"
          :disabled="controller.loading.value || controller.uploadingImageCount.value > 0"
          @click="triggerImageFilePicker"
        >
          {{ controller.uploadingImageCount.value > 0 ? "图片上传中…" : "上传本地图片（PNG/JPEG）" }}
        </button>
        <input
          ref="imageFileInput"
          type="file"
          class="yuejian-note-editor__file-input"
          accept="image/png,image/jpeg"
          multiple
          @change="onPickImageFiles"
        />
        <span v-if="controller.uploadingImageCount.value > 0" class="yuejian-note-editor__upload-hint" role="status">
          图片上传中，完成前暂不能保存…
        </span>
      </div>
      <div v-if="showImageUrlInput" class="yuejian-note-editor__image-url-panel">
        <label for="yuejian-note-image-url">图片外链地址（http:// 或 https:// 开头）</label>
        <div class="yuejian-note-editor__image-url-row">
          <input
            id="yuejian-note-image-url"
            v-model="imageUrlInput"
            type="text"
            placeholder="https://example.com/photo.png"
            @keydown.enter.prevent="onInsertImageUrl"
          />
          <button type="button" class="yuejian-note-editor__btn yuejian-note-editor__btn--primary" @click="onInsertImageUrl">
            插入图片
          </button>
        </div>
        <div class="yuejian-note-editor__image-url-row">
          <input v-model="imageAltInput" type="text" maxlength="200" placeholder="图片说明（选填，alt 文字）" />
          <button type="button" class="yuejian-note-editor__btn" @click="showImageUrlInput = false">取消</button>
        </div>
        <p class="yuejian-note-editor__image-tip">
          外链只保存地址，不会抓取或转存原图片；打开笔记时浏览器会直接访问原网站。请勿填写含账号密码的地址。
        </p>
      </div>
      <div
        class="yuejian-note-editor__editor-container"
      >
        <label>正文内容（HTML 富文本）</label>
        <!-- 原生 Halo 富文本编辑器挂载 -->
        <div v-if="editor" class="yuejian-note-editor__richtext-wrap">
          <RichTextEditor :editor="editor" locale="zh-CN" />
        </div>
        <!-- 降级/兜底编辑器（无富文本组件环境） -->
        <textarea
          v-else
          v-model="controller.bodyHtml.value"
          class="yuejian-note-editor__textarea"
          placeholder="请输入笔记正文..."
          @input="controller.dirty.value = true"
        ></textarea>
      </div>

      <div class="yuejian-note-editor__footer-actions">
        <button
          type="button"
          class="yuejian-note-editor__btn yuejian-note-editor__btn--primary"
          :disabled="controller.saving.value || controller.loading.value || controller.uploadingImageCount.value > 0"
          @click="controller.save"
        >
          {{ controller.saving.value ? "保存中…" : "保存笔记" }}
        </button>
        <button
          type="button"
          class="yuejian-note-editor__btn"
          :disabled="controller.loading.value || controller.saving.value"
          @click="controller.selectEntry(controller.selectedEntryId.value, { title: controller.entryTitle.value, author: controller.entryAuthor.value })"
        >
          重载当前条目
        </button>
      </div>
    </section>

    <div v-else class="yuejian-note-editor__empty">
      <p>请在上方搜索或选择书籍/条目以开始编辑私人笔记。</p>
    </div>
  </div>
</template>

<style scoped>
.yuejian-note-editor {
  margin-top: 24px;
}
.yuejian-note-editor__header h2 {
  margin: 0 0 4px 0;
  font-size: 18px;
}
.yuejian-note-editor__lead {
  margin: 0 0 16px 0;
  font-size: 13px;
  color: var(--halo-secondary-color, #6b7280);
}
.yuejian-note-editor__selector {
  margin-bottom: 16px;
  padding: 12px;
  background-color: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
}
.yuejian-note-editor__search-bar {
  display: flex;
  gap: 8px;
}
.yuejian-note-editor__search-bar input {
  flex: 1;
  height: 34px;
  padding: 0 10px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
}
.yuejian-note-editor__search-bar button {
  height: 34px;
  padding: 0 16px;
  border: 1px solid #d1d5db;
  background-color: #fff;
  border-radius: 6px;
  cursor: pointer;
}
.yuejian-note-editor__results {
  margin-top: 10px;
}
.yuejian-note-editor__results-title {
  font-size: 12px;
  color: #6b7280;
  display: block;
  margin-bottom: 6px;
}
.yuejian-note-editor__results-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.yuejian-note-editor__tag {
  font-size: 12px;
  padding: 4px 8px;
  border: 1px solid #d1d5db;
  background-color: #fff;
  border-radius: 4px;
  cursor: pointer;
}
.yuejian-note-editor__tag.active {
  background-color: #3b82f6;
  color: #fff;
  border-color: #2563eb;
}
.yuejian-note-editor__banner {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 12px;
  border-radius: 6px;
  margin-bottom: 12px;
  font-size: 13px;
}
.yuejian-note-editor__banner--warning {
  background-color: #fffbeb;
  color: #b45309;
  border: 1px solid #fde68a;
}
.yuejian-note-editor__banner--success {
  background-color: #ecfdf5;
  color: #047857;
  border: 1px solid #a7f3d0;
}
.yuejian-note-editor__banner--error {
  background-color: #fef2f2;
  color: #b91c1c;
  border: 1px solid #fecaca;
}
.yuejian-note-editor__close-btn {
  background: none;
  border: none;
  cursor: pointer;
  font-size: 14px;
  color: inherit;
}
.yuejian-note-editor__conflict-panel {
  padding: 16px;
  background-color: #fff7ed;
  border: 1px solid #fdba74;
  border-radius: 8px;
  margin-bottom: 16px;
}
.yuejian-note-editor__conflict-desc {
  margin: 6px 0;
  color: #c2410c;
  font-size: 13px;
}
.yuejian-note-editor__conflict-safe {
  margin: 6px 0 12px 0;
  font-size: 12px;
  color: #4b5563;
}
.yuejian-note-editor__conflict-actions {
  display: flex;
  gap: 10px;
}
.yuejian-note-editor__overwrite-confirm {
  margin-top: 8px;
  padding: 10px 12px;
  background-color: #fef2f2;
  border: 1px dashed #f87171;
  border-radius: 6px;
}
.yuejian-note-editor__confirm-warning {
  margin: 0 0 10px 0;
  color: #b91c1c;
  font-weight: 500;
  font-size: 13px;
}
.yuejian-note-editor__main {
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 16px;
  background-color: #fff;
}
.yuejian-note-editor__meta-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: 12px;
  border-bottom: 1px solid #f3f4f6;
  margin-bottom: 12px;
  font-size: 13px;
}
.yuejian-note-editor__entry-author {
  margin-left: 6px;
  color: #6b7280;
  font-size: 12px;
}
.yuejian-note-editor__entry-id {
  background: #f3f4f6;
  padding: 2px 4px;
  border-radius: 4px;
  font-size: 11px;
  margin-left: 6px;
}
.yuejian-note-editor__dirty-badge {
  background: #fef3c7;
  color: #d97706;
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 11px;
  margin-left: 8px;
}
.yuejian-note-editor__field {
  margin-bottom: 12px;
}
.yuejian-note-editor__field label {
  display: block;
  font-size: 12px;
  font-weight: 500;
  margin-bottom: 4px;
}
.yuejian-note-editor__field input {
  width: 100%;
  height: 34px;
  padding: 0 8px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  box-sizing: border-box;
}
.yuejian-note-editor__editor-container {
  margin-bottom: 16px;
}
.yuejian-note-editor__editor-container label {
  display: block;
  font-size: 12px;
  font-weight: 500;
  margin-bottom: 6px;
}
.yuejian-note-editor__image-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}
.yuejian-note-editor__file-input {
  display: none;
}
.yuejian-note-editor__upload-hint {
  color: #b45309;
  font-size: 12px;
}
.yuejian-note-editor__image-url-panel {
  padding: 10px 12px;
  margin-bottom: 10px;
  background-color: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
}
.yuejian-note-editor__image-url-panel label {
  display: block;
  font-size: 12px;
  margin-bottom: 6px;
}
.yuejian-note-editor__image-url-row {
  display: flex;
  gap: 8px;
  margin-bottom: 6px;
}
.yuejian-note-editor__image-url-row input {
  flex: 1;
  height: 32px;
  padding: 0 8px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  box-sizing: border-box;
}
.yuejian-note-editor__image-tip {
  margin: 4px 0 0 0;
  font-size: 12px;
  color: #6b7280;
}
.yuejian-note-editor__richtext-wrap img {
  max-width: 100%;
  height: auto;
}
.yuejian-note-editor__richtext-wrap {
  border: 1px solid #d1d5db;
  border-radius: 6px;
  min-height: 240px;
  overflow: hidden;
}
.yuejian-note-editor__textarea {
  width: 100%;
  height: 240px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  padding: 8px;
  box-sizing: border-box;
  font-family: inherit;
}
.yuejian-note-editor__footer-actions {
  display: flex;
  gap: 10px;
}
.yuejian-note-editor__btn {
  height: 34px;
  padding: 0 16px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  background-color: #fff;
  cursor: pointer;
  font-size: 13px;
}
.yuejian-note-editor__btn--primary {
  background-color: #2563eb;
  color: #fff;
  border-color: #1d4ed8;
}
.yuejian-note-editor__btn--secondary {
  background-color: #f3f4f6;
  color: #374151;
}
.yuejian-note-editor__btn--danger {
  background-color: #dc2626;
  color: #fff;
  border-color: #b91c1c;
}
.yuejian-note-editor__empty {
  padding: 32px;
  text-align: center;
  color: #6b7280;
  background-color: #f9fafb;
  border: 1px dashed #d1d5db;
  border-radius: 8px;
}
.text-ok {
  color: #059669;
  font-weight: 500;
}
.text-muted {
  color: #6b7280;
}
</style>
