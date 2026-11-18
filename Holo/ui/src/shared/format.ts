/**
 * 展示层格式化工具（BL-04 / 决策 D2=A）。
 *
 * 只做展示层映射：
 * 1. 接口枚举 → 中文（阅读状态、条目类型）；
 * 2. 书名缺失兜底 → 「书名暂缺」；
 * 3. 时间点 → 浏览器本地时区的可读文本并**标注时区**；
 * 4. 统计周期键 → 自然语言周期（UX-05）。
 *
 * 约束：不改接口字段与枚举值、不参与任何业务判断（统计周/月/年边界仍由插件设置时区在服务端
 * 计算）、不引入国际化框架；格式化只在展示时发生，接口返回的原始值、sourceRef 与排序保持原样。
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

const STATS_PERIOD_FALLBACK_LABELS: Readonly<Record<string, string>> = Object.freeze({
  weekly: "本周",
  monthly: "本月",
  annually: "本年",
  overall: "累计阅读",
});

const UNKNOWN_STATS_PERIOD_LABEL = "阅读统计";
const DAY_MS = 86_400_000;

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

/**
 * 统计周期（`mode` + `periodKey`）→ 自然语言周期展示（UX-05）。
 *
 * - weekly（`YYYY-Www`）按 ISO 周年与周数换算该周周一至周日（如 `2026年11月2日—11月8日`；跨年写清起止年份）；
 * - monthly（`YYYY-MM`）→ `YYYY年M月`；
 * - annually（`YYYY`）→ `YYYY年`；
 * - overall → `累计阅读`；
 * - 非法/缺失 `periodKey` 或未知 `mode` 回退到中文周期名，绝不直出原始标识，也不抛异常。
 */
export function formatStatsPeriod(mode: unknown, periodKey: unknown): string {
  const normalizedMode = typeof mode === "string" ? mode.trim().toLowerCase() : "";
  const fallback = STATS_PERIOD_FALLBACK_LABELS[normalizedMode] ?? UNKNOWN_STATS_PERIOD_LABEL;
  if (normalizedMode === "overall") {
    return "累计阅读";
  }
  const key = typeof periodKey === "string" ? periodKey.trim() : "";
  if (!key) {
    return fallback;
  }

  if (normalizedMode === "weekly") {
    const match = /^(\d{4})-W(\d{2})$/.exec(key);
    if (!match) {
      return fallback;
    }
    const weekYear = Number(match[1]);
    const week = Number(match[2]);
    if (weekYear < 1000 || week < 1 || week > 53) {
      return fallback;
    }
    const jan4 = new Date(Date.UTC(weekYear, 0, 4));
    const isoDay = jan4.getUTCDay() || 7;
    const mondayMs = Date.UTC(weekYear, 0, 4 - (isoDay - 1) + (week - 1) * 7);
    const thursday = new Date(mondayMs + 3 * DAY_MS);
    if (thursday.getUTCFullYear() !== weekYear) {
      return fallback;
    }
    const monday = new Date(mondayMs);
    const sunday = new Date(mondayMs + 6 * DAY_MS);
    const y1 = monday.getUTCFullYear();
    const m1 = monday.getUTCMonth() + 1;
    const d1 = monday.getUTCDate();
    const y2 = sunday.getUTCFullYear();
    const m2 = sunday.getUTCMonth() + 1;
    const d2 = sunday.getUTCDate();
    if (y1 === y2) {
      return `${y1}年${m1}月${d1}日—${m2}月${d2}日`;
    }
    return `${y1}年${m1}月${d1}日—${y2}年${m2}月${d2}日`;
  }

  if (normalizedMode === "monthly") {
    const match = /^(\d{4})-(\d{2})$/.exec(key);
    if (!match) {
      return fallback;
    }
    const year = Number(match[1]);
    const month = Number(match[2]);
    if (year < 1000 || month < 1 || month > 12) {
      return fallback;
    }
    return `${year}年${month}月`;
  }

  if (normalizedMode === "annually") {
    const match = /^(\d{4})$/.exec(key);
    if (!match) {
      return fallback;
    }
    const year = Number(match[1]);
    if (year < 1000) {
      return fallback;
    }
    return `${year}年`;
  }

  return fallback;
}

/**
 * 统计分桶键 → 人类可读的短标签（UX-04 评审）。
 *
 * 服务端可能返回 epoch 秒（如 1794153600）或日期键（2026-10-12 / 2026-10）；
 * 展示层统一转成「11月9日」「2026年10月」，无法识别的键原样返回，不抛异常。
 */
export function formatBucketLabel(key: unknown, mode?: unknown): string {
  const text = typeof key === "string" ? key.trim() : "";
  if (!text) {
    return "";
  }
  const normalizedMode = typeof mode === "string" ? mode.trim().toLowerCase() : "";
  const epoch = /^\d{10}$/.test(text) ? Number(text) * 1000 : /^\d{13}$/.test(text) ? Number(text) : null;
  if (epoch !== null) {
    const date = new Date(epoch);
    if (Number.isNaN(date.getTime())) {
      return text;
    }
    const year = date.getFullYear();
    const month = date.getMonth() + 1;
    const day = date.getDate();
    if (normalizedMode === "overall") {
      return `${year}年`;
    }
    return normalizedMode === "annually" ? `${year}年${month}月` : `${month}月${day}日`;
  }
  const dayMatch = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text);
  if (dayMatch) {
    if (normalizedMode === "overall") {
      return `${Number(dayMatch[1])}年`;
    }
    return `${Number(dayMatch[2])}月${Number(dayMatch[3])}日`;
  }
  const monthMatch = /^(\d{4})-(\d{2})$/.exec(text);
  if (monthMatch) {
    if (normalizedMode === "overall") {
      return `${Number(monthMatch[1])}年`;
    }
    return `${Number(monthMatch[1])}年${Number(monthMatch[2])}月`;
  }
  const yearMatch = /^(\d{4})$/.exec(text);
  if (yearMatch && normalizedMode === "overall") {
    return `${Number(yearMatch[1])}年`;
  }
  return text;
}

/**
 * ISO 时间 → 「2026年6月7日 08:12」（浏览器本地时区，不带时区后缀）。
 *
 * 只用于展示；空值/非法时间返回空串，调用方按「无时间」省略即可。
 */
export function formatChineseDateTime(iso: unknown): string {
  if (typeof iso !== "string" || !iso.trim()) {
    return "";
  }
  const date = new Date(iso.trim());
  if (Number.isNaN(date.getTime())) {
    return "";
  }
  const hour = String(date.getHours()).padStart(2, "0");
  const minute = String(date.getMinutes()).padStart(2, "0");
  return `${date.getFullYear()}年${date.getMonth() + 1}月${date.getDate()}日 ${hour}:${minute}`;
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

export const UPSTREAM_UNAVAILABLE_MESSAGE = "微信读书服务暂时不可用，请稍后重试。";

const UPSTREAM_SKILL_UPGRADE_RE =
  /SKILL_UPGRADE_REQUIRED|微信读书\s*Skill\s*有新版本|upgrade_url|upgrade_info|SKILL\.md|请升级\s*skill/i;
const TRAILING_ERROR_CODE_RE = /\s*[（(][A-Z][A-Z0-9_]{2,}[）)]\s*$/;

/**
 * 面向读者的错误文案映射（R2-04）：
 * - 隐藏上游 Skill 升级/内部提示（SKILL_UPGRADE_REQUIRED、upgrade_url、SKILL.md 等），统一提示服务暂不可用；
 * - 剥离末尾 `（ERROR_CODE）` / `(ERROR_CODE)` 原始错误码后缀，不把内部枚举直出给前台读者。
 */
export function formatUserErrorMessage(
  message: unknown,
  code?: unknown,
  fallback = "请求失败，请稍后重试",
): string {
  const normalizedCode = typeof code === "string" ? code.trim().toUpperCase() : "";
  const rawMessage = typeof message === "string" ? message.trim() : "";

  if (normalizedCode === "SKILL_UPGRADE_REQUIRED" || UPSTREAM_SKILL_UPGRADE_RE.test(rawMessage)) {
    return UPSTREAM_UNAVAILABLE_MESSAGE;
  }

  const sanitized = rawMessage.replace(TRAILING_ERROR_CODE_RE, "").trim();
  return sanitized || fallback;
}
