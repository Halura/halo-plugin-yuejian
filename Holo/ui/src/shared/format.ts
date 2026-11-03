/**
 * 展示层格式化工具（BL-04 / 决策 D2=A）。
 *
 * 只做两件事：
 * 1. 接口枚举 → 中文（阅读状态、条目类型）；
 * 2. 时间点 → 浏览器本地时区的可读文本并**标注时区**。
 *
 * 约束：不改接口字段与枚举值、不参与任何业务判断（统计周/月/年边界仍由插件设置时区在服务端
 * 计算）、不引入国际化框架；时间格式化只在展示时发生，接口返回的 ISO 值与排序保持原样。
 */

/** 书名缺失时的诚实占位：不显示空白，也不回退到 entryId。 */
export const BOOK_TITLE_PLACEHOLDER = "书名暂缺";

/** 条目类型（`BOOK`/`ALBUM`/`MP`）→ 中文。 */
export const ENTRY_TYPE_LABELS: Readonly<Record<string, string>> = Object.freeze({
  BOOK: "电子书",
  ALBUM: "有声书",
  MP: "公众号",
});

/** 阅读状态（`READING`/`FINISHED`/`NOT_STARTED`/`UNKNOWN`）→ 中文。 */
export const READING_STATE_LABELS: Readonly<Record<string, string>> = Object.freeze({
  READING: "阅读中",
  FINISHED: "已读完",
  NOT_STARTED: "未开始",
  UNKNOWN: "未知",
});

/** 未知枚举的中性回退（与 `UNKNOWN` 同文，便于统一断言）。 */
export const UNKNOWN_STATE_LABEL = "未知";

function normalizeEnum(value: unknown): string {
  return typeof value === "string" ? value.trim().toUpperCase() : "";
}

/**
 * 条目类型 → 中文；未知/空值返回空串。
 *
 * 返回空串而不是回显原值：卡片/详情把类型当标签前缀，回显会漏出 `BOOK` 这类英文常量。
 */
export function entryTypeLabel(value: unknown): string {
  const key = normalizeEnum(value);
  return key ? ENTRY_TYPE_LABELS[key] ?? "" : "";
}

/**
 * 阅读状态 → 中文。
 *
 * - 空值 → 空串（调用方决定是否省略整行，避免把「没有该字段」渲染成「未知」）；
 * - 未知的非空值（含大小写差异）→ `未知`，不崩溃、不回显英文常量。
 */
export function readingStateLabel(value: unknown): string {
  const key = normalizeEnum(value);
  if (!key) {
    return "";
  }
  return READING_STATE_LABELS[key] ?? UNKNOWN_STATE_LABEL;
}

/** 书名 → 展示文本；空书名给占位，永不回退到 entryId。 */
export function displayBookTitle(title: unknown): string {
  const text = typeof title === "string" ? title.trim() : "";
  return text || BOOK_TITLE_PLACEHOLDER;
}

export interface LocalDateTimeOptions {
  /** 显式指定时区（如 `Asia/Shanghai`/`UTC`）；缺省用浏览器本地时区。 */
  timeZone?: string;
}

/**
 * 时间点 → 「YYYY-MM-DD HH:mm（时区）」。
 *
 * 时区按 D2=A：默认浏览器本地时区，并在文本里标注实际时区偏移（如 `GMT+8`）。
 * 缺失/非法时间返回 `—`；`Intl` 不支持时区名时退化为不带偏移的本地文本。
 */
export function formatLocalDateTime(
  iso: string | null | undefined,
  options: LocalDateTimeOptions = {},
): string {
  if (typeof iso !== "string" || !iso.trim()) {
    return "—";
  }
  const date = new Date(iso.trim());
  if (Number.isNaN(date.getTime())) {
    return "—";
  }
  const timeZone = options.timeZone;
  try {
    const parts = new Intl.DateTimeFormat("zh-CN", {
      timeZone,
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      hourCycle: "h23",
      timeZoneName: "shortOffset",
    }).formatToParts(date);
    const pick = (type: string): string => parts.find((part) => part.type === type)?.value ?? "";
    const day = `${pick("year")}-${pick("month")}-${pick("day")}`;
    const time = `${pick("hour")}:${pick("minute")}`;
    const zone = pick("timeZoneName") || timeZone || "本地时区";
    return `${day} ${time}（${zone}）`;
  } catch {
    // 极少数运行环境不支持 timeZoneName/timeZone：退化为不带偏移的本地文本，仍不直出 ISO。
    const fallback = new Intl.DateTimeFormat("zh-CN", {
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      hourCycle: "h23",
    }).format(date);
    return `${fallback}（${timeZone ?? "本地时区"}）`;
  }
}
