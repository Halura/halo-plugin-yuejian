import { ref, type Ref } from "vue";
import {
  getEntry,
  getOwnerSession,
  getPrivateNote,
  listPrivateNotes,
  listShelf,
  savePrivateNote,
  uploadPrivateNoteImage,
  type OwnerContext,
} from "../shared/api";
import type { NoteDetail, PrivateNoteImage, PrivateNotePatch } from "../shared/contract";
import { RequestSequencer, isRequestAbortedError, isYuejianApiError } from "../shared/http";

export interface EntryItem {
  entryId: string;
  /** **书名**（ShelfItem.title 或 NoteSummary.bookTitle）；未知为空串，绝不填 entryId。 */
  title: string;
  author?: string | null;
}

/* ----------------------------------------------------- BL-03 条目栏书名/作者（三种名称严格区分）
 * 1) 书名：ShelfItem.title 或 NoteSummary.bookTitle
 * 2) 笔记标题：NoteSummary.title / NoteDetail.title（私人笔记自己的标题，不是书名）
 * 3) 内部 ID：entryId（`e-<sha256>`），只作次要标识，永不充当主标题
 */

/** 书名读不到时的诚实占位（绝不回退到 entryId）。 */
export const ENTRY_BOOK_TITLE_PLACEHOLDER = "书名暂缺";
/** 书名补取进行中的提示（避免先闪「书名暂缺」）。 */
export const ENTRY_BOOK_TITLE_LOADING = "正在读取书名…";

/** 条目栏主标题：未知时给占位，永不返回 entryId。 */
export function entryBookTitleDisplay(bookTitle: string, loading = false): string {
  const trimmed = (bookTitle ?? "").trim();
  if (trimmed) {
    return trimmed;
  }
  return loading ? ENTRY_BOOK_TITLE_LOADING : ENTRY_BOOK_TITLE_PLACEHOLDER;
}

/** 私人笔记摘要只能提供书名候选 bookTitle；其 `title` 是笔记标题，禁止当书名。 */
export function noteBookTitleCandidate(note: { bookTitle?: string | null } | null | undefined): string {
  return (note?.bookTitle ?? "").trim();
}

/**
 * 从主人单条详情（`GET O/entries/{entryId}` 的 `data.entry`）里只取书名/作者两个字符串字段。
 *
 * 实测该端点的 `data.entry` 是**完整扩展对象**（`{apiVersion,kind,metadata,spec}`），书名在
 * `entry.spec.title`、作者在 `entry.spec.author`；这里同时兼容被摊平的形状，但**只读这两个键**，
 * 不整份渲染 entry/spec，也不拿 entryId 凑数。
 */
export function extractEntryBookMeta(
  entry: Record<string, unknown> | null | undefined,
): { bookTitle: string; author: string } {
  const rawSpec = entry && typeof entry === "object" ? entry.spec : undefined;
  const spec =
    rawSpec && typeof rawSpec === "object" ? (rawSpec as Record<string, unknown>) : entry;
  const pick = (key: string): string => {
    const raw = spec?.[key];
    return typeof raw === "string" ? raw.trim() : "";
  };
  return { bookTitle: pick("title"), author: pick("author") };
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

/* ------------------------------------------------------------ 私人笔记图片（私有媒体 / 安全外链） */

/** 与后端 YuejianConstants.NOTE_IMAGE_MAX_BYTES / DIMENSION 保持一致。 */
export const PRIVATE_IMAGE_MAX_BYTES = 5 * 1024 * 1024;
export const PRIVATE_IMAGE_MAX_DIMENSION = 4096;
export const NOTE_IMAGE_ACCEPT = "image/png,image/jpeg";

/** 本站私有媒体相对地址：与后端 HtmlSafety.PRIVATE_MEDIA_SRC 逐字一致的形状。 */
export const PRIVATE_MEDIA_SRC_PATTERN =
  /^\/apis\/uc\.api\.yuejian\.tuchuan\.xyz\/v1alpha1\/private-notes\/e-[0-9a-f]{64}\/images\/med_[0-9a-f]{32}$/;

/**
 * 图片地址白名单（与后端 HtmlSafety.isAllowedImageSrc 同一规则）：
 * - 只接受本站私有媒体相对路径（需主人登录）或 http/https 外链；
 * - data:、blob:、file:、javascript:、协议相对地址、带账号密码的外链、反斜杠/引号/尖括号一律拒绝；
 * - 外链只是引用，编辑与保存都不会抓取第三方内容；浏览器打开笔记时由浏览器向第三方请求。
 */
export function isAllowedImageSrc(raw: unknown): boolean {
  if (typeof raw !== "string") {
    return false;
  }
  const value = raw;
  if (value.length === 0) {
    return false;
  }
  for (let i = 0; i < value.length; i++) {
    const code = value.charCodeAt(i);
    if (code <= 0x20 || code === 0x7f) {
      return false;
    }
  }
  if (value !== value.trim()) {
    return false;
  }
  if (PRIVATE_MEDIA_SRC_PATTERN.test(value)) {
    return true;
  }
  if (value.startsWith("/") || value.startsWith("\\")) {
    return false;
  }
  if (/[\\"<>]/.test(value)) {
    return false;
  }
  if (!/^https?:\/\/[^/?#\\]/i.test(value)) {
    return false;
  }
  try {
    const url = new URL(value);
    if (url.protocol !== "http:" && url.protocol !== "https:") {
      return false;
    }
    if (!url.hostname || url.username || url.password) {
      return false;
    }
    return true;
  } catch {
    return false;
  }
}

/** 可上传的本地图片：仅 PNG/JPEG；浏览器给出的类型缺失或笼统时再看扩展名，最终以服务端实际内容为准。 */
export function isSupportedImageFile(file: { type?: string; name?: string } | null | undefined): boolean {
  if (!file) {
    return false;
  }
  const type = (file.type ?? "").toLowerCase();
  const name = (file.name ?? "").toLowerCase();
  if (type === "image/png" || type === "image/jpeg" || type === "image/jpg") {
    return true;
  }
  if (!type || type === "application/octet-stream") {
    return /\.(png|jpe?g)$/.test(name);
  }
  return false;
}

/** 图片宽/高属性：1..4096 的十进制正整数（后端同样校验）。 */
export function isValidImageDimension(value: unknown): value is number {
  return typeof value === "number" && Number.isInteger(value) && value >= 1 && value <= PRIVATE_IMAGE_MAX_DIMENSION;
}

export interface PrivateImageAttrs {
  src: string;
  alt?: string | null;
  title?: string | null;
  width?: number | null;
  height?: number | null;
}

/** 只保留后端 HtmlSafety 允许的图片属性；不安全 src 直接返回 null（不插入）。 */
export function normalizePrivateImageAttrs(input: PrivateImageAttrs | null | undefined): PrivateImageAttrs | null {
  if (!input || !isAllowedImageSrc(input.src)) {
    return null;
  }
  const attrs: PrivateImageAttrs = { src: input.src };
  if (typeof input.alt === "string" && input.alt !== "") {
    attrs.alt = input.alt;
  }
  if (typeof input.title === "string" && input.title !== "") {
    attrs.title = input.title;
  }
  if (isValidImageDimension(input.width)) {
    attrs.width = input.width;
  }
  if (isValidImageDimension(input.height)) {
    attrs.height = input.height;
  }
  return attrs;
}

function escapeHtmlAttr(value: string): string {
  return value
    .replace(/&/g, "&amp;")
    .replace(/"/g, "&quot;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

/** 降级编辑器或粘贴/上传直接插入时使用的安全 img 标签（无 style/事件属性）。 */
export function privateImageMarkup(input: PrivateImageAttrs): string {
  const attrs = normalizePrivateImageAttrs(input);
  if (!attrs) {
    return "";
  }
  let html = `<img src="${escapeHtmlAttr(attrs.src)}"`;
  if (attrs.alt) {
    html += ` alt="${escapeHtmlAttr(attrs.alt)}"`;
  }
  if (attrs.title) {
    html += ` title="${escapeHtmlAttr(attrs.title)}"`;
  }
  if (attrs.width) {
    html += ` width="${attrs.width}"`;
  }
  if (attrs.height) {
    html += ` height="${attrs.height}"`;
  }
  return `${html}>`;
}

export interface ImageHtmlVerdict {
  hasImage: boolean;
  blocked: boolean;
  message: string;
}

function decodeBasicEntities(value: string): string {
  return value
    .replace(/&amp;/g, "&")
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&#x27;/gi, "'")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">");
}

/**
 * 判断粘贴/拖入的 HTML 是否含图片、能否交给自建图片节点解析。
 * 安全的 http/https 外链与本站私有地址放行；data: 内嵌图、javascript:、公开附件 /upload/** 等一律拦截并提示，
 * 不自动抓取远程图片，也不把不安全的地址放进正文。
 */
export function classifyImageHtml(text: string): ImageHtmlVerdict {
  if (!text || !detectImageInHtml(text)) {
    return { hasImage: false, blocked: false, message: "" };
  }
  if (/data:image\//i.test(text)) {
    return {
      hasImage: true,
      blocked: true,
      message: "不支持 data: 内嵌图片。请用「上传本地图片」添加 PNG/JPEG，或插入 http/https 图片外链",
    };
  }
  const tags = text.match(/<img\b[^>]*>/gi) ?? [];
  if (tags.length === 0) {
    return {
      hasImage: true,
      blocked: true,
      message: "粘贴的内容包含无法识别的图片，请用上传按钮添加本地 PNG/JPEG，或插入 http/https 图片外链",
    };
  }
  for (const tag of tags) {
    const match = /\bsrc\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i.exec(tag);
    const raw = match ? (match[1] ?? match[2] ?? match[3] ?? "") : "";
    if (!isAllowedImageSrc(decodeBasicEntities(raw))) {
      return {
        hasImage: true,
        blocked: true,
        message: "粘贴的内容包含不安全的图片地址（只支持 http/https 外链或本站私有图片）；请改用图片外链或上传本地 PNG/JPEG",
      };
    }
  }
  return { hasImage: true, blocked: false, message: "" };
}

/** 图片上传失败时的用户提示（不暴露内部路径/堆栈）。 */
export function imageUploadErrorMessage(error: unknown): string {
  if (isRequestAbortedError(error)) {
    return "";
  }
  if (isYuejianApiError(error)) {
    if (error.code === "CONTENT_TOO_LARGE") {
      return error.message || "单张图片不能超过 5 MiB，请压缩后再上传";
    }
    if (error.code === "VALIDATION_FAILED") {
      return error.message || "图片格式不受支持或文件已损坏，仅支持有效的 PNG/JPEG";
    }
    if (error.code === "LOGIN_REQUIRED") {
      return "登录已失效，请重新登录后再上传图片";
    }
    if (error.code === "CSRF_REJECTED") {
      return "安全校验未通过，请刷新页面后重试";
    }
    if (error.code === "OWNER_REQUIRED") {
      return "只有主人可以上传图片";
    }
    return error.message || `图片上传失败（${error.code}）`;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return "图片上传失败，请稍后重试";
}

/**
 * Q7 与 Schema 自洽规则中明确禁止启用的富文本扩展列表。
 * - image / video / audio: Q7 规定不支持媒体内容；
 * - gallery: 相册包含图片；
 * - upload: 不支持媒体上传；
 * - iframe: 不支持外部嵌入；
 * - figure: content 表达式 `(image|video|audio)? figureCaption?` 强制引用媒体节点；
 *   当媒体节点被禁用时，ProseMirror 编译 schema 将抛出 SyntaxError 导致编辑器崩溃降级。
 *
 * F-2 格式约束：
 * 编辑器产出的 HTML 必须全部落在服务端 HtmlSafety 白名单内，严禁设置格式后保存静默丢失。
 * 以下扩展会产生 style 属性、或者产生未被服务端 HtmlSafety 白名单收录的标签/属性，本批全部显式禁用：
 * - color: 文字颜色（产生 style="color:..."）；
 * - fontSize: 字号 Aa（产生 style="font-size:..."）；
 * - highlight: 高亮（产生 <mark> 或 style="background-color:..."）；
 * - textAlign / align: 文本对齐与对齐菜单（产生 style="text-align:..."）；
 * - formatBrush: 格式刷（复制 style 属性）；
 * - textStyle: 行内样式 span 与 textStyleKit（携带 color/fontFamily/fontSize/lineHeight 等）；
 * - blockPosition: 块级对齐/定位（产生 alignItems/style）；
 * - indent: 缩进（产生 text-indent / marginLeft style）；
 * - details: 折叠内容（<details>/<summary> 标签不在白名单）；
 * - columns: 分栏（<div class="columns"> 布局不在白名单）；
 * - taskList: 任务列表（<input type="checkbox"> 显式在 HtmlSafety.removeTags 中）。
 */
export const BANNED_RICHTEXT_EXTENSIONS = [
  // Q7 媒体类
  "image",
  "video",
  "audio",
  "gallery",
  "upload",
  "iframe",
  "figure",
  // F-2 样式与非白名单扩展
  "color",
  "fontSize",
  "highlight",
  "textAlign",
  "align",
  "formatBrush",
  "textStyle",
  "blockPosition",
  "indent",
  "details",
  "columns",
  "taskList",
] as const;

/**
 * KNOWN LIMITATION（BL-06 / BACKLOG P2-5，判定见 `.local/evidence/backlog-closeout/BL-06/BL-06-report.md`）：
 * 即使上面把 `highlight` / `color` / `textStyle` 都置为 false，宿主气泡菜单里仍会显示「高亮」「字体颜色」
 * 两个**点了没反应**的按钮。
 *
 * 原因是它们不来自这两个扩展的 `getToolbarItems`，而是写死在宿主 `ExtensionText`（`@halo-dev/richtext-editor`）
 * 默认 `getBubbleMenu()` 返回的 `items` 数组里（priority 70 / 80）；`ExtensionsKit` 只有“整扩展开/关”与
 * “整份替换 getBubbleMenu”，没有“按菜单项过滤”的官方能力，`RichTextEditor` 组件也只有 editor/contentStyles/locale
 * 三个 props。要隐藏只能重写整份 items（其中组件未对外导出）＝patch 宿主内部实现，会在宿主升级时失效，
 * 因此按 D3 收口为已知限制：**不放宽 HtmlSafety 白名单、不打开这两个扩展、也不改宿主**。
 */

export type BannedRichTextExtension = (typeof BANNED_RICHTEXT_EXTENSIONS)[number];

/**
 * 服务端 HtmlSafety (xyz.tuchuan.yuejian.note.HtmlSafety) 声明的合法 HTML 标签集合。
 */
export const BACKEND_HTML_SAFETY_TAGS = [
  "p", "br", "hr", "div",
  "h1", "h2", "h3", "h4", "h5", "h6",
  "ul", "ol", "li", "blockquote", "pre", "code",
  "strong", "em", "b", "i", "s", "del", "u", "sup", "sub", "span",
  "a",
  "img",
  "table", "caption", "colgroup", "col", "thead", "tbody", "tfoot",
  "tr", "th", "td",
] as const;

export interface WhitelistedFormat {
  name: string;
  extension: string;
  tags: readonly string[];
  attributes?: readonly string[];
  description: string;
}

/**
 * 编辑器保留启用的白名单格式及其产出 HTML 标签/属性映射。
 * 所有产出的标签均属于 BACKEND_HTML_SAFETY_TAGS，且不依赖任何 style 属性。
 */
export const WHITELISTED_RICHTEXT_FORMATS: readonly WhitelistedFormat[] = [
  { name: "段落", extension: "paragraph", tags: ["p"], description: "普通段落" },
  { name: "标题", extension: "heading", tags: ["h1", "h2", "h3", "h4", "h5", "h6"], description: "1-6 级结构标题" },
  { name: "粗体", extension: "bold", tags: ["strong", "b"], description: "加粗强调" },
  { name: "斜体", extension: "italic", tags: ["em", "i"], description: "斜体强调" },
  { name: "下划线", extension: "underline", tags: ["u"], description: "下划线" },
  { name: "删除线", extension: "strike", tags: ["s", "del"], description: "删除线" },
  { name: "行内代码", extension: "code", tags: ["code"], description: "行内等宽代码" },
  { name: "代码块", extension: "codeBlock", tags: ["pre", "code"], attributes: ["code.class"], description: "多行语法高亮代码块" },
  { name: "引用", extension: "blockquote", tags: ["blockquote"], description: "块级引用" },
  { name: "无序列表", extension: "bulletList", tags: ["ul", "li", "p"], description: "项目符号列表" },
  { name: "有序列表", extension: "orderedList", tags: ["ol", "li", "p"], attributes: ["ol.start", "ol.type"], description: "数字排序列表" },
  { name: "上角标", extension: "superscript", tags: ["sup"], description: "上标" },
  { name: "下角标", extension: "subscript", tags: ["sub"], description: "下标" },
  { name: "表格", extension: "table", tags: ["table", "thead", "tbody", "tr", "th", "td"], attributes: ["th.colspan", "th.rowspan", "th.align", "td.colspan", "td.rowspan", "td.align"], description: "结构化数据表格" },
  { name: "链接", extension: "link", tags: ["a"], attributes: ["a.href", "a.title"], description: "超链接" },
  { name: "图片", extension: "yuejianImage", tags: ["img"], attributes: ["img.src", "img.alt", "img.title", "img.width", "img.height"], description: "安全外链图片或本站私有上传图片（不使用公开附件库）" },
  { name: "换行", extension: "hardBreak", tags: ["br"], description: "强制换行" },
  { name: "水平分割线", extension: "horizontalRule", tags: ["hr"], description: "分割线" },
  { name: "清除格式", extension: "clearFormat", tags: [], description: "清除所选文字格式" },
  { name: "撤销/重做", extension: "history", tags: [], description: "编辑历史记录" },
  { name: "查找替换", extension: "searchAndReplace", tags: [], description: "文档内文本检索与替换" },
  { name: "快捷键帮助", extension: "keyboardShortcuts", tags: [], description: "按键说明弹窗" },
] as const;

export interface ExtensionsKitConfigOptions {
  placeholderText?: string;
  customOptions?: Record<string, unknown>;
  /** 本插件自建的受限扩展（例如安全图片节点），不通过 customOptions 开启任何宿主媒体扩展。 */
  customExtensions?: readonly unknown[];
}

/**
 * 为 PrivateNoteEditor 构建自洽且受限在白名单内的 ExtensionsKit 配置。
 * 显式排除/禁用所有媒体、上传、外嵌、figure 以及产生 style/非白名单标记的扩展，
 * 仅保留落在服务端 HtmlSafety 允许范围内的纯净富文本格式。
 */
export function buildExtensionsKitOptions(options?: ExtensionsKitConfigOptions): Record<string, unknown> {
  const config: Record<string, unknown> = {};

  // 显式将所有禁用项置为 false
  for (const ext of BANNED_RICHTEXT_EXTENSIONS) {
    config[ext] = false;
  }

  // paragraph 扩展禁用工具栏上的 lineHeight 下拉（避免用户设置行高 style）
  config.paragraph = {
    getToolbarItems: () => [],
  };

  // placeholder 配置
  config.placeholder = {
    placeholder: options?.placeholderText ?? "在此输入富文本正文（支持安全外链与私有上传图片）...",
  };
  // 自建扩展只能经独立参数传入；customOptions 里的同名字段一律忽略，避免绕过白名单。
  if (options?.customExtensions && options.customExtensions.length > 0) {
    config.customExtensions = [...options.customExtensions];
  }

  // 允许合法的自定义选项，但禁止传入/开启已被禁用的扩展
  if (options?.customOptions) {
    for (const [key, value] of Object.entries(options.customOptions)) {
      if (key === "customExtensions") {
        continue;
      }
      if (!BANNED_RICHTEXT_EXTENSIONS.includes(key as BannedRichTextExtension)) {
        if (key === "paragraph" && typeof value === "object" && value !== null) {
          config.paragraph = {
            ...value,
            getToolbarItems: () => [],
          };
        } else {
          config[key] = value;
        }
      }
    }
  }

  return config;
}

/**
 * 校验 ExtensionsKit 配置是否自洽且满足 Q7 与 F-2 格式白名单规范：
 * - 只要 image/video/audio 被禁用，figure 必须同时被禁用（防止 ProseMirror 抛 SyntaxError 导致降级）；
 * - 所有 BANNED_RICHTEXT_EXTENSIONS 必须显式为 false；
 * - paragraph.getToolbarItems 必须返回空以移除行高设置按钮。
 */
export function validateExtensionsOptions(options: Record<string, unknown>): {
  valid: boolean;
  errors: string[];
} {
  const errors: string[] = [];
  for (const banned of BANNED_RICHTEXT_EXTENSIONS) {
    if (options[banned] !== false) {
      errors.push(`禁止项 ${banned} 未被禁用（值为 ${options[banned]}）`);
    }
  }
  const mediaDisabled = options.image === false || options.video === false || options.audio === false;
  if (mediaDisabled && options.figure !== false) {
    errors.push("当 image/video/audio 被禁用时，figure 必须同时被禁用，否则将触发 ProseMirror SyntaxError 导致降级");
  }
  const paragraphConfig = options.paragraph as { getToolbarItems?: () => unknown[] } | undefined;
  if (!paragraphConfig || typeof paragraphConfig.getToolbarItems !== "function" || paragraphConfig.getToolbarItems().length > 0) {
    errors.push("paragraph.getToolbarItems 必须返回空数组以彻底禁用行高下拉工具栏项");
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

export const CONFLICT_PANEL_TITLE = "保存未完成";

/**
 * 笔记墓碑未释放时的 409 VERSION_CONFLICT 响应文案契约。
 * 与后端 NoteMessages.TOMBSTONE_MESSAGE / NoteRepository.TOMBSTONE_MESSAGE 保持逐字完全一致。
 * 前端依据此常量进行精确相等匹配（===）以判定墓碑冲突态（不再使用 includes 模糊匹配，亦不依赖 retryable 区分）。
 */
export const NOTE_TOMBSTONE_MESSAGE = "笔记正在删除，请稍后重试";

/** 图片仍在上传时阻止保存/覆盖的提示（此时保存会把没插入的图片漏掉）。 */
export const IMAGE_UPLOAD_BLOCKING_SAVE_MESSAGE = "图片仍在上传，请稍候再保存";

/**
 * 409 冲突面板「保留输入」提示的单一出口（BL-02）。
 *
 * <p>删除中（保护态）只保留服务端核心说明一次 + 下面这一句，不再追加第二段删除中说明，
 * 也不使用「墓碑」等内部术语；普通冲突仍给出原有的完整提示与操作引导。
 * 文案只在这里定义，组件直接渲染，避免模板里再拼出重复段落。
 */
export const CONFLICT_SAFE_HINT_TOMBSTONE = "已保留您的输入，不会自动丢弃。";
export const CONFLICT_SAFE_HINT_CONFLICT =
  "已完整保留您在编辑器中输入的所有修改，不会自动丢弃。请选择处理方式：";

export function conflictSafeHint(isTombstone: boolean): string {
  return isTombstone ? CONFLICT_SAFE_HINT_TOMBSTONE : CONFLICT_SAFE_HINT_CONFLICT;
}

export interface PrivateNoteEditorController {
  owner: Ref<OwnerContext | null>;
  loading: Ref<boolean>;
  saving: Ref<boolean>;
  selectedEntryId: Ref<string>;
  /** 条目栏**书名**（未知为空串；组件用 entryBookTitleDisplay 给占位，绝不显示 entryId）。 */
  entryTitle: Ref<string>;
  entryAuthor: Ref<string>;
  /** 书名/作者补取进行中（只影响条目栏占位文案）。 */
  entryMetaLoading: Ref<boolean>;
  title: Ref<string>;
  bodyHtml: Ref<string>;
  revision: Ref<string | null>;
  noteExists: Ref<boolean>;
  dirty: Ref<boolean>;
  isSyncing: Ref<boolean>;
  conflict: Ref<boolean>;
  conflictMessage: Ref<string>;
  isTombstone: Ref<boolean>;
  confirmingOverwrite: Ref<boolean>;
  errorMessage: Ref<string>;
  statusMessage: Ref<string>;
  imageBlockedMessage: Ref<string>;
  searchQuery: Ref<string>;
  searchResults: Ref<EntryItem[]>;
  searching: Ref<boolean>;
  /** 当前仍在进行的图片上传数量（0 或 1；上传期间禁止保存/覆盖并在界面提示等待）。 */
  uploadingImageCount: Ref<number>;
  initSession: () => Promise<void>;
  searchEntries: (q?: string) => Promise<void>;
  selectEntry: (entryId: string, meta?: { title?: string; author?: string | null }) => Promise<void>;
  save: () => Promise<boolean>;
  retrySave: () => Promise<boolean>;
  requestOverwriteConfirmation: () => void;
  cancelOverwrite: () => void;
  reloadServerVersion: () => Promise<void>;
  overwriteServerVersion: () => Promise<boolean>;
  onEditorContentChange: (html: string) => void;
  handlePaste: (event: ClipboardEvent) => boolean;
  handleDrop: (event: DragEvent) => boolean;
  clearImageBlocked: () => void;
  /** 富文本编辑器注入的插图函数（html 片段 → 是否已插入）；降级 textarea 不设置，直接追加到 bodyHtml。 */
  setImageInserter: (inserter: ((html: string) => boolean) | null) => void;
  /** 把一张已验证地址的图片（外链或刚上传返回的私有地址）插入当前笔记，并标记未保存。 */
  insertImage: (attrs: PrivateImageAttrs) => boolean;
  /** 上传若干本地图片（顺序处理，仅 PNG/JPEG），成功后插入当前笔记；切换条目前返回也不会插错位置。 */
  uploadImageFiles: (files: FileList | File[] | null | undefined) => Promise<void>;
  /** 取消在途图片上传（切换条目/重载/卸载时调用），迟到的结果一律丢弃。 */
  cancelImageUploads: () => void;
  initFromQuery: (search?: string, hash?: string) => Promise<string | null>;
}

export function usePrivateNoteEditor(initialOwner?: OwnerContext): PrivateNoteEditorController {
  const owner = ref<OwnerContext | null>(initialOwner ?? null);
  const loading = ref(false);
  const saving = ref(false);
  const selectedEntryId = ref("");
  const entryTitle = ref("");
  const entryAuthor = ref("");
  const entryMetaLoading = ref(false);
  const title = ref("");
  const bodyHtml = ref("");
  const revision = ref<string | null>(null);
  const noteExists = ref(false);
  const dirty = ref(false);
  const isSyncing = ref(false);
  const conflict = ref(false);
  const conflictMessage = ref("");
  const isTombstone = ref(false);
  const confirmingOverwrite = ref(false);
  const errorMessage = ref("");
  const statusMessage = ref("");
  const imageBlockedMessage = ref("");
  const searchQuery = ref("");
  const searchResults = ref<EntryItem[]>([]);
  const searching = ref(false);
  const uploadingImageCount = ref(0);
  let imageInserter: ((html: string) => boolean) | null = null;
  /** 图片上传序号器（与笔记加载、书名补取相互独立）。 */
  const imageUploadSequencer = new RequestSequencer();
  const IMAGE_UPLOAD_KEY = "console-note-image-upload";

  /** 条目栏书名/作者补取用的序号器（既有机制，不新建请求框架）。 */
  const entryMetaSequencer = new RequestSequencer();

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

      // BL-03：候选列表的 title 一律是**书名**——书架 title 或笔记摘要的 bookTitle；
      // 笔记自己的 title 是「笔记标题」，不冒充书名；两者都没有就留空串由 UI 给占位。
      const itemsMap = new Map<string, EntryItem>();
      if (shelfRes?.data?.items) {
        for (const item of shelfRes.data.items) {
          if (item.entryId) {
            itemsMap.set(item.entryId, {
              entryId: item.entryId,
              title: (item.title ?? "").trim(),
              author: item.author ?? "",
            });
          }
        }
      }
      if (notesRes?.data?.items) {
        for (const item of notesRes.data.items) {
          if (!item.entryId) {
            continue;
          }
          const bookTitle = noteBookTitleCandidate(item);
          const existing = itemsMap.get(item.entryId);
          if (!existing) {
            itemsMap.set(item.entryId, {
              entryId: item.entryId,
              title: bookTitle,
              author: item.author ?? "",
            });
            continue;
          }
          // 已存在时：书名按「有 bookTitle 用 bookTitle」补齐；作者只在缺省时补。
          if (bookTitle) {
            existing.title = bookTitle;
          }
          if (!existing.author && item.author) {
            existing.author = item.author;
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

  /**
   * 书名/作者补取（BL-03）：复用既有 `GET O/entries/{entryId}` 主人单条详情。
   *
   * 约束：
   * - 只取 `entry.title` / `entry.author` 两个字符串字段，不整份渲染 spec；
   * - 复用 `RequestSequencer`：同一 key 只认最新一次，A→B 切换时 A 的迟到结果直接丢弃；
   * - 失败**静默**：不写 errorMessage（不弹错盖住编辑区），条目栏继续显示诚实占位；
   * - 只写 entryTitle / entryAuthor，绝不碰正在编辑的 title / bodyHtml / dirty / revision。
   */
  const ENTRY_META_SEQUENCE_KEY = "console-entry-book-meta";

  const fillEntryBookMeta = async (entryId: string): Promise<void> => {
    const token = entryMetaSequencer.begin(ENTRY_META_SEQUENCE_KEY);
    try {
      const o = owner.value ?? { csrfToken: "" };
      const res = await getEntry(entryId, o, token);
      if (!entryMetaSequencer.isCurrent(ENTRY_META_SEQUENCE_KEY, token)) {
        return; // 慢响应 / 已切到别的条目：丢弃
      }
      if (selectedEntryId.value !== entryId) {
        return; // 双保险：迟到的 A 不得写进 B
      }
      const meta = extractEntryBookMeta(res.data?.entry);
      if (meta.bookTitle) {
        entryTitle.value = meta.bookTitle;
      }
      if (meta.author) {
        entryAuthor.value = meta.author;
      }
    } catch {
      // 补取失败/条目不存在：保持占位，不打断编辑，不弹错误横幅
    } finally {
      if (entryMetaSequencer.isCurrent(ENTRY_META_SEQUENCE_KEY, token)) {
        entryMetaLoading.value = false;
        entryMetaSequencer.finish(ENTRY_META_SEQUENCE_KEY, token);
      }
    }
  };

  const selectEntry = async (
    entryId: string,
    meta?: { title?: string; author?: string | null },
  ): Promise<void> => {
    if (!entryId) {
      return;
    }
    cancelImageUploads();
    selectedEntryId.value = entryId;
    // BL-03：meta 缺失时**不**回填 entryId，而是留空由条目栏显示占位；能补则下面再补。
    const knownBookTitle = (meta?.title ?? "").trim();
    entryTitle.value = knownBookTitle;
    entryAuthor.value = meta?.author ?? "";
    entryMetaLoading.value = !knownBookTitle;
    loading.value = true;
    isSyncing.value = true;
    errorMessage.value = "";
    statusMessage.value = "";
    conflict.value = false;
    conflictMessage.value = "";
    isTombstone.value = false;
    confirmingOverwrite.value = false;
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
      isSyncing.value = false;
    }

    // 附属显示请求：书名/作者补取。放在笔记加载之后、编辑区已可用时进行，
    // 只可能写 entryTitle/entryAuthor，绝不触碰 title/bodyHtml/dirty/revision。
    if (!knownBookTitle) {
      await fillEntryBookMeta(entryId);
    }
  };

  const save = async (): Promise<boolean> => {
    if (!selectedEntryId.value || saving.value) {
      return false;
    }
    if (uploadingImageCount.value > 0) {
      errorMessage.value = IMAGE_UPLOAD_BLOCKING_SAVE_MESSAGE;
      return false;
    }
    saving.value = true;
    errorMessage.value = "";
    statusMessage.value = "";
    conflict.value = false;
    conflictMessage.value = "";
    isTombstone.value = false;
    confirmingOverwrite.value = false;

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
          // 409 保存未完成：继续显示服务端正文文案（v4.2 统一规则）
          conflictMessage.value = err.message || "服务端版本已变更，请重新读取或重试";
          isTombstone.value = err.message === NOTE_TOMBSTONE_MESSAGE;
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

  const retrySave = async (): Promise<boolean> => {
    conflict.value = false;
    conflictMessage.value = "";
    isTombstone.value = false;
    confirmingOverwrite.value = false;
    return save();
  };

  const requestOverwriteConfirmation = (): void => {
    if (isTombstone.value) {
      return;
    }
    confirmingOverwrite.value = true;
  };

  const cancelOverwrite = (): void => {
    confirmingOverwrite.value = false;
  };

  const reloadServerVersion = async (): Promise<void> => {
    if (!selectedEntryId.value) {
      return;
    }
    cancelImageUploads();
    loading.value = true;
    isSyncing.value = true;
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
      confirmingOverwrite.value = false;
      statusMessage.value = "已重新加载服务端版本（本地未保存内容已覆盖）";
    } catch (err) {
      errorMessage.value = err instanceof Error ? err.message : "重新加载失败";
    } finally {
      loading.value = false;
      isSyncing.value = false;
    }
  };

  const onEditorContentChange = (html: string): void => {
    if (loading.value || isSyncing.value) {
      return;
    }
    if (bodyHtml.value !== html) {
      bodyHtml.value = html;
      dirty.value = true;
    }
  };

  const overwriteServerVersion = async (): Promise<boolean> => {
    if (!selectedEntryId.value || saving.value) {
      return false;
    }
    if (uploadingImageCount.value > 0) {
      errorMessage.value = IMAGE_UPLOAD_BLOCKING_SAVE_MESSAGE;
      return false;
    }
    // 墓碑冲突安全防御：禁止执行覆盖服务端
    if (isTombstone.value) {
      conflict.value = true;
      conflictMessage.value = NOTE_TOMBSTONE_MESSAGE;
      confirmingOverwrite.value = false;
      return false;
    }

    saving.value = true;
    errorMessage.value = "";
    statusMessage.value = "";

    try {
      const o = owner.value ?? { csrfToken: "" };
      // 1. 获取最新 revision
      const getRes = await getPrivateNote(selectedEntryId.value, o);
      const detail = getRes.data;

      // 核心墓碑保护（F-3）：如果服务端笔记已删除或已成墓碑，覆盖必须失败并返回墓碑文案，不得把笔记复活/重建！
      if (!detail.exists || !detail.revision) {
        conflict.value = true;
        conflictMessage.value = NOTE_TOMBSTONE_MESSAGE;
        isTombstone.value = true;
        confirmingOverwrite.value = false;
        return false;
      }

      const latestRevision = detail.revision;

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
      confirmingOverwrite.value = false;
      statusMessage.value = `已保留当前输入并成功覆盖服务端版本（最新版本号：${revision.value ?? "0"}）`;
      return true;
    } catch (err) {
      if (isYuejianApiError(err)) {
        if (err.code === "VERSION_CONFLICT") {
          conflict.value = true;
          conflictMessage.value = err.message || "再次发生版本冲突，已保留当前输入，请重试";
          isTombstone.value = err.message === NOTE_TOMBSTONE_MESSAGE;
          confirmingOverwrite.value = false;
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

  function cancelImageUploads(): void {
    imageUploadSequencer.cancel(IMAGE_UPLOAD_KEY);
    uploadingImageCount.value = 0;
  }

  const setImageInserter = (inserter: ((html: string) => boolean) | null): void => {
    imageInserter = inserter;
  };

  const insertImage = (attrs: PrivateImageAttrs): boolean => {
    if (!selectedEntryId.value) {
      imageBlockedMessage.value = "请先选择书籍条目，再插入图片";
      return false;
    }
    if (!attrs || typeof attrs.src !== "string" || attrs.src.trim() === "") {
      imageBlockedMessage.value = "请填写图片地址（http:// 或 https:// 开头）";
      return false;
    }
    const normalized = normalizePrivateImageAttrs(attrs);
    if (!normalized) {
      imageBlockedMessage.value =
        "图片地址不安全或不支持：只接受 http/https 外链，或本站已上传的私有图片；不支持 data:、本地文件路径等";
      return false;
    }
    const html = privateImageMarkup(normalized);
    let inserted = false;
    if (imageInserter) {
      try {
        inserted = imageInserter(html) !== false;
      } catch {
        inserted = false;
      }
    }
    if (!inserted) {
      // 降级/兜底：直接追加到 HTML 正文（同时也会被 watch 同步回富文本编辑器）。
      bodyHtml.value = `${bodyHtml.value}${html}`;
    }
    dirty.value = true;
    statusMessage.value = "已插入图片，保存笔记后生效";
    return true;
  };

  async function uploadOneImage(file: File, entryId: string): Promise<void> {
    if (file.size > PRIVATE_IMAGE_MAX_BYTES) {
      imageBlockedMessage.value = "单张图片不能超过 5 MiB，请压缩后再上传";
      return;
    }
    const token = imageUploadSequencer.begin(IMAGE_UPLOAD_KEY);
    uploadingImageCount.value = 1;
    let handled = false;
    try {
      const o = owner.value ?? { csrfToken: "" };
      const res = await uploadPrivateNoteImage(entryId, file, o, token);
      if (!imageUploadSequencer.isCurrent(IMAGE_UPLOAD_KEY, token) || selectedEntryId.value !== entryId) {
        return; // 已切换条目/重载/卸载：迟到的结果绝不插入别的笔记
      }
      handled = true;
      const data: PrivateNoteImage = res.data;
      if (!data || !isAllowedImageSrc(data.relativeUrl)) {
        imageBlockedMessage.value = "图片上传返回的地址无法识别，未插入正文";
        return;
      }
      const basename = (file.name ?? "").replace(/\.[^.]+$/, "").slice(0, 120);
      if (insertImage({ src: data.relativeUrl, alt: basename || null, width: data.width, height: data.height })) {
        imageUploadSequencer.finish(IMAGE_UPLOAD_KEY, token);
      }
    } catch (err) {
      if (!imageUploadSequencer.isCurrent(IMAGE_UPLOAD_KEY, token) || selectedEntryId.value !== entryId) {
        return;
      }
      handled = true;
      const message = imageUploadErrorMessage(err);
      if (message) {
        imageBlockedMessage.value = message;
      }
    } finally {
      if (handled || imageUploadSequencer.isCurrent(IMAGE_UPLOAD_KEY, token)) {
        uploadingImageCount.value = 0;
        imageUploadSequencer.finish(IMAGE_UPLOAD_KEY, token);
      }
    }
  }

  const uploadImageFiles = async (files: FileList | File[] | null | undefined): Promise<void> => {
    const list = files ? Array.from(files) : [];
    const images = list.filter((file) => detectImageInFiles([file]));
    if (images.length === 0) {
      return;
    }
    const entryId = selectedEntryId.value;
    if (!entryId) {
      imageBlockedMessage.value = "请先选择书籍条目，再上传图片";
      return;
    }
    if (uploadingImageCount.value > 0) {
      imageBlockedMessage.value = "上一张图片仍在上传，请稍候再添加";
      return;
    }
    imageBlockedMessage.value = "";
    const supported = images.filter((file) => isSupportedImageFile(file));
    if (supported.length < images.length) {
      imageBlockedMessage.value = "仅支持 PNG 或 JPEG 图片，其他格式（如 GIF、WebP、SVG、BMP）未上传";
    }
    if (supported.length === 0) {
      return;
    }
    for (const file of supported) {
      if (selectedEntryId.value !== entryId) {
        return;
      }
      await uploadOneImage(file, entryId);
    }
  };

  const handlePaste = (event: ClipboardEvent): boolean => {
    const files = event.clipboardData?.files;
    if (detectImageInFiles(files)) {
      event.preventDefault();
      void uploadImageFiles(files);
      return true;
    }
    const html = event.clipboardData?.getData("text/html") ?? "";
    const plain = event.clipboardData?.getData("text/plain") ?? "";
    const verdict = classifyImageHtml(html);
    const plainVerdict = verdict.hasImage ? verdict : classifyImageHtml(plain);
    if (plainVerdict.hasImage) {
      if (plainVerdict.blocked) {
        event.preventDefault();
        imageBlockedMessage.value = plainVerdict.message;
        return true;
      }
      // 安全的外链/私有图片地址：交给编辑器按自建图片节点规则解析（只保留白名单属性）。
    }
    return false;
  };

  const handleDrop = (event: DragEvent): boolean => {
    const files = event.dataTransfer?.files;
    if (detectImageInFiles(files)) {
      event.preventDefault();
      void uploadImageFiles(files);
      return true;
    }
    const html = event.dataTransfer?.getData("text/html") ?? "";
    const plain = event.dataTransfer?.getData("text/plain") ?? "";
    const verdict = classifyImageHtml(html);
    const plainVerdict = verdict.hasImage ? verdict : classifyImageHtml(plain);
    if (plainVerdict.hasImage) {
      if (plainVerdict.blocked) {
        event.preventDefault();
        imageBlockedMessage.value = plainVerdict.message;
        return true;
      }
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
    entryMetaLoading,
    title,
    bodyHtml,
    revision,
    noteExists,
    dirty,
    isSyncing,
    conflict,
    conflictMessage,
    isTombstone,
    confirmingOverwrite,
    errorMessage,
    statusMessage,
    imageBlockedMessage,
    searchQuery,
    searchResults,
    searching,
    uploadingImageCount,
    initSession,
    searchEntries,
    selectEntry,
    save,
    retrySave,
    requestOverwriteConfirmation,
    cancelOverwrite,
    reloadServerVersion,
    overwriteServerVersion,
    onEditorContentChange,
    handlePaste,
    handleDrop,
    clearImageBlocked,
    setImageInserter,
    insertImage,
    uploadImageFiles,
    cancelImageUploads,
    initFromQuery,
  };
}
