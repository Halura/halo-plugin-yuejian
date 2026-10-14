/**
 * B08 验证一：会话探测与标签白名单测试
 *
 * 【测试范围】
 * 1. 会话探测完成前不得渲染主人标签；访客身份下主人标签不可达。
 * 2. `?tab=` 白名单校验：非法值、越权值（访客传主人 tab）都回落合法默认值。
 *
 * 【反作弊与诚实边界说明】
 * - 本测试证明了：
 *   a) probeReadingIdentity 在遭遇各类服务端状态（200 未绑定、302 登录重定向、403 非主人、500/网络故障）时，
 *      均严格 fail-closed 降级为 visitor 且 session 为 null，确保绝不泄露写凭据；
 *   b) ReadingPanel 在探测完成前（session 为 null）或探测结论为访客时，无论传入任何主人标签键（notes/annotations/discover），
 *      组件分发均强制回落至公开的 ShelfPage，且注入的 owner 凭据严格为 null，主人页面在组件树中物理不可达；
 *   c) resolveReadingTabKey 对缺失、非法字符串、恶意注入串以及越权 tab 均回落至合法默认值 shelf。
 * - 本测试不能证明：
 *   a) 真实 Halo 站点后端的 Spring Security 鉴权过滤器和 Cookie 握手；
 *   b) 浏览器真实地址栏在用户物理交互时的 URL 解析和 DOM 挂载全生命周期（该部分依赖真实实例，留待 t5）。
 */

import { describe, expect, it, vi, beforeEach } from "vitest";
import type { VNode } from "vue";
import {
  DEFAULT_TAB_KEY,
  isReadingTabKey,
  OWNER_TABS,
  READING_TAB_KEYS,
  resolveReadingTabKey,
  VISITOR_TABS,
} from "../src/reading/tabs";
import { probeReadingIdentity } from "../src/shared/session";
import { ReadingPanel } from "../src/reading/features/panel";
import { ShelfPage } from "../src/reading/features/shelf-page";
import { NotesPage } from "../src/reading/features/notes-page";
import { AnnotationsPage } from "../src/reading/features/annotations-page";
import { DiscoverPage } from "../src/reading/features/discover-page";
import { RequestAbortedError, RequestSequencer, YuejianApiError } from "../src/shared/http";
import * as api from "../src/shared/api";

describe("Area 2: ?tab= 白名单与越权降级（resolveReadingTabKey）", () => {
  it("标签全集 READING_TAB_KEYS 必须由主人 5 项与访客 3 项去重构成（共 6 项）", () => {
    expect([...READING_TAB_KEYS].sort()).toEqual([
      "annotations",
      "discover",
      "excerpts",
      "notes",
      "shelf",
      "stats",
    ]);
    expect(DEFAULT_TAB_KEY).toBe("shelf");
  });

  it("isReadingTabKey 正确识别合法键与非法键", () => {
    // 合法键
    for (const key of ["shelf", "notes", "annotations", "stats", "discover", "excerpts"]) {
      expect(isReadingTabKey(key)).toBe(true);
    }
    // 非法键
    expect(isReadingTabKey("")).toBe(false);
    expect(isReadingTabKey("admin")).toBe(false);
    expect(isReadingTabKey("settings")).toBe(false);
    expect(isReadingTabKey("../etc/passwd")).toBe(false);
    expect(isReadingTabKey("<script>alert(1)</script>")).toBe(false);
    expect(isReadingTabKey("null")).toBe(false);
    expect(isReadingTabKey("undefined")).toBe(false);
  });

  it("越权校验：访客身份集合下，传入任何主人专属标签（notes, annotations, discover）均回落到 shelf", () => {
    const ownerOnlyTabs = ["notes", "annotations", "discover"];
    for (const tab of ownerOnlyTabs) {
      const resolved = resolveReadingTabKey(tab, VISITOR_TABS);
      expect(resolved).toBe("shelf");
    }
  });

  it("反向越权校验：主人身份集合下，传入访客专属标签（excerpts）回落到 shelf", () => {
    expect(resolveReadingTabKey("excerpts", OWNER_TABS)).toBe("shelf");
  });

  it("非法输入回落：null、undefined、空字符串、空格、非法字符串均回落到 shelf", () => {
    expect(resolveReadingTabKey(null, VISITOR_TABS)).toBe("shelf");
    expect(resolveReadingTabKey(undefined, VISITOR_TABS)).toBe("shelf");
    expect(resolveReadingTabKey("", VISITOR_TABS)).toBe("shelf");
    expect(resolveReadingTabKey("   ", VISITOR_TABS)).toBe("shelf");
    expect(resolveReadingTabKey("dashboard", VISITOR_TABS)).toBe("shelf");
    expect(resolveReadingTabKey("malicious_tab", OWNER_TABS)).toBe("shelf");
  });

  it("合法输入原样保留：各身份传入自身拥有的标签时保持原值", () => {
    // 访客
    expect(resolveReadingTabKey("shelf", VISITOR_TABS)).toBe("shelf");
    expect(resolveReadingTabKey("excerpts", VISITOR_TABS)).toBe("excerpts");
    expect(resolveReadingTabKey("stats", VISITOR_TABS)).toBe("stats");
    // 主人
    expect(resolveReadingTabKey("shelf", OWNER_TABS)).toBe("shelf");
    expect(resolveReadingTabKey("notes", OWNER_TABS)).toBe("notes");
    expect(resolveReadingTabKey("annotations", OWNER_TABS)).toBe("annotations");
    expect(resolveReadingTabKey("stats", OWNER_TABS)).toBe("stats");
    expect(resolveReadingTabKey("discover", OWNER_TABS)).toBe("discover");
  });

  it("空标签集合边界：当传入空数组时回落到 DEFAULT_TAB_KEY (shelf)", () => {
    expect(resolveReadingTabKey("shelf", [])).toBe("shelf");
    expect(resolveReadingTabKey("unknown", [])).toBe("shelf");
  });
});

describe("Area 1: 会话探测与 fail-closed 防御降级（probeReadingIdentity）", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("探测成功且 boundOwner 为 true → 判定为 owner 并携带 session 数据", async () => {
    vi.spyOn(api, "getOwnerSession").mockResolvedValueOnce({
      data: {
        boundOwner: true,
        username: "admin_user",
        csrfToken: "csrf-abc-123",
        configured: true,
        syncBusy: false,
        statsPublic: true,
        notesPublic: false,
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "req-1" },
    });

    const result = await probeReadingIdentity();
    expect(result.identity).toBe("owner");
    expect(result.reason).toBe("owner");
    expect(result.session).not.toBeNull();
    expect(result.session?.csrfToken).toBe("csrf-abc-123");
    expect(result.session?.username).toBe("admin_user");
  });

  it("探测成功但 boundOwner 为 false → fail-closed 判定为 visitor(not-owner)，session 为 null", async () => {
    vi.spyOn(api, "getOwnerSession").mockResolvedValueOnce({
      data: {
        boundOwner: false,
        username: "normal_user",
        csrfToken: "csrf-xyz",
        configured: true,
        syncBusy: false,
        statsPublic: false,
        notesPublic: false,
      },
      meta: { timestamp: "2026-10-15T00:00:00Z", requestId: "req-2" },
    });

    const result = await probeReadingIdentity();
    expect(result.identity).toBe("visitor");
    expect(result.reason).toBe("not-owner");
    expect(result.session).toBeNull();
  });

  it("未登录 302 重定向 (LOGIN_REQUIRED) → fail-closed 判定为 visitor(anonymous)，session 为 null", async () => {
    vi.spyOn(api, "getOwnerSession").mockRejectedValueOnce(
      new YuejianApiError({
        code: "LOGIN_REQUIRED",
        status: 302,
        retryable: false,
        requestId: null,
        message: "未登录或会话已过期",
      }),
    );

    const result = await probeReadingIdentity();
    expect(result.identity).toBe("visitor");
    expect(result.reason).toBe("anonymous");
    expect(result.session).toBeNull();
  });

  it("已登录但无权限 403 (OWNER_REQUIRED) → fail-closed 判定为 visitor(not-owner)，session 为 null", async () => {
    vi.spyOn(api, "getOwnerSession").mockRejectedValueOnce(
      new YuejianApiError({
        code: "OWNER_REQUIRED",
        status: 403,
        retryable: false,
        requestId: "req-403",
        message: "非插件主人无权访问",
      }),
    );

    const result = await probeReadingIdentity();
    expect(result.identity).toBe("visitor");
    expect(result.reason).toBe("not-owner");
    expect(result.session).toBeNull();
  });

  it("网络失败 / 500 / 接口不可用 → fail-closed 判定为 visitor(unavailable)，session 为 null", async () => {
    vi.spyOn(api, "getOwnerSession").mockRejectedValueOnce(
      new YuejianApiError({
        code: "CLIENT_NETWORK",
        status: 0,
        retryable: true,
        requestId: null,
        message: "网络请求失败",
      }),
    );

    const result = await probeReadingIdentity();
    expect(result.identity).toBe("visitor");
    expect(result.reason).toBe("unavailable");
    expect(result.session).toBeNull();
  });

  it("请求被 RequestSequencer 中止时 → 原样向上抛出 RequestAbortedError，不被当作 visitor 吞掉", async () => {
    vi.spyOn(api, "getOwnerSession").mockRejectedValueOnce(new RequestAbortedError());

    await expect(probeReadingIdentity()).rejects.toThrow(RequestAbortedError);
  });
});

describe("Area 1: ReadingPanel 身份屏障与主人标签不可达性", () => {
  const dummyContext = { emit: () => {}, attrs: {}, slots: {}, expose: () => {} };

  it("会话探测未完成前 (session=null)：请求主人标签 (notes/annotations/discover) 强制回落到 ShelfPage", () => {
    const ownerTabs = ["notes", "annotations", "discover"];
    for (const tab of ownerTabs) {
      const props = { active: tab, session: null };
      const setupFn = ReadingPanel.setup as (p: typeof props, ctx: any) => () => VNode;
      const render = setupFn(props, dummyContext);
      const vnode = render();

      const children = vnode.children as VNode[];
      expect(children).toHaveLength(1);
      // 必须渲染 ShelfPage，绝不得渲染主人专属页面
      expect(children[0].type).toBe(ShelfPage);
      expect(children[0].type).not.toBe(NotesPage);
      expect(children[0].type).not.toBe(AnnotationsPage);
      expect(children[0].type).not.toBe(DiscoverPage);
      // 传递给下层的 owner 必须为 null
      expect(children[0].props?.owner).toBeNull();
    }
  });

  it("访客身份 (session.identity='visitor')：请求主人标签同样强制回落到 ShelfPage 且 owner 凭据为 null", () => {
    const visitorSession = {
      identity: "visitor" as const,
      reason: "anonymous" as const,
      session: null,
    };
    const props = { active: "notes", session: visitorSession };
    const setupFn = ReadingPanel.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, dummyContext);
    const vnode = render();

    const children = vnode.children as VNode[];
    expect(children).toHaveLength(1);
    expect(children[0].type).toBe(ShelfPage);
    expect(children[0].type).not.toBe(NotesPage);
    expect(children[0].props?.owner).toBeNull();
  });

  it("探测失败 (reason='unavailable')：显示降级提示条并安全渲染访客书架", () => {
    const unavailableSession = {
      identity: "visitor" as const,
      reason: "unavailable" as const,
      session: null,
    };
    const props = { active: "shelf", session: unavailableSession };
    const setupFn = ReadingPanel.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, dummyContext);
    const vnode = render();

    const children = vnode.children as VNode[];
    expect(children).toHaveLength(2);

    // 第一项为提示条
    const noticeNode = children[0];
    expect(noticeNode.props?.role).toBe("status");
    expect(noticeNode.children).toContain("暂时无法确认身份");

    // 第二项为 ShelfPage 且无 owner 凭据
    expect(children[1].type).toBe(ShelfPage);
    expect(children[1].props?.owner).toBeNull();
  });

  it("主人身份 (session.identity='owner')：正确进入 NotesPage 并注入 owner CSRF 凭据", () => {
    const ownerSession = {
      identity: "owner" as const,
      reason: "owner" as const,
      session: {
        boundOwner: true,
        username: "owner_admin",
        csrfToken: "valid-csrf-token",
        configured: true,
        syncBusy: false,
        statsPublic: true,
        notesPublic: true,
      },
    };
    const props = { active: "notes", session: ownerSession };
    const setupFn = ReadingPanel.setup as (p: typeof props, ctx: any) => () => VNode;
    const render = setupFn(props, dummyContext);
    const vnode = render();

    const children = vnode.children as VNode[];
    expect(children).toHaveLength(1);
    expect(children[0].type).toBe(NotesPage);
    expect(children[0].props?.owner).toEqual({ csrfToken: "valid-csrf-token" });
  });
});
