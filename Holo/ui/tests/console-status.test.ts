import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as vue from "vue";
import { createRenderer, defineComponent, nextTick, type Component } from "vue";
import ts from "typescript";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import * as consoleStatus from "../src/console/console-status";
import { resolveUpgradeWarning } from "../src/console/console-status";

const require = createRequire(import.meta.url);
const { compileScript, parse } = require("vue/compiler-sfc") as typeof import("vue/compiler-sfc");

const SESSION_URL = "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/session";
const STATUS_URL = "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/status";
const VIEW_PATH = fileURLToPath(new URL("../src/console/YuejianConsoleView.vue", import.meta.url));

function loadYuejianConsoleView(): Component {
  const source = readFileSync(VIEW_PATH, "utf8");
  const { descriptor, errors } = parse(source, { filename: VIEW_PATH });
  if (errors.length > 0) {
    throw new Error(`SFC parse failed: ${errors.map((e) => e.message).join("; ")}`);
  }
  const compiled = compileScript(descriptor, {
    id: "yuejian-console-view-test",
    inlineTemplate: true,
    templateOptions: {
      ssr: false,
    },
  });
  const transpiled = ts.transpileModule(compiled.content, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2022,
      esModuleInterop: true,
    },
  });

  const PrivateNoteEditorStub = defineComponent({
    name: "PrivateNoteEditor",
    setup() {
      return () => null;
    },
  });

  const mod: { exports: { default?: Component } } = { exports: {} };
  const customRequire = (id: string): unknown => {
    if (id === "vue") {
      return vue;
    }
    if (id === "./PrivateNoteEditor.vue") {
      return { default: PrivateNoteEditorStub };
    }
    if (id === "./console-status") {
      return consoleStatus;
    }
    throw new Error(`Unexpected import in YuejianConsoleView.vue: ${id}`);
  };

  const factory = new Function("require", "exports", "module", transpiled.outputText);
  factory(customRequire, mod.exports, mod);
  if (!mod.exports.default) {
    throw new Error("Compiled YuejianConsoleView.vue did not export default component");
  }
  return mod.exports.default;
}

interface TestNode {
  kind: "element" | "text" | "comment";
  tag?: string;
  props: Record<string, unknown>;
  text: string;
  value?: string;
  children: TestNode[];
  parent: TestNode | null;
  addEventListener?: () => void;
  removeEventListener?: () => void;
}

function createMemoryHost(component: Component) {
  const detach = (node: TestNode): void => {
    if (!node.parent) {
      return;
    }
    const idx = node.parent.children.indexOf(node);
    if (idx >= 0) {
      node.parent.children.splice(idx, 1);
    }
    node.parent = null;
  };

  const renderer = createRenderer<TestNode, TestNode>({
    patchProp(el, key, _prevValue, nextValue) {
      el.props[key] = nextValue;
    },
    insert(child, parent, anchor) {
      detach(child);
      child.parent = parent;
      if (anchor) {
        const idx = parent.children.indexOf(anchor);
        if (idx >= 0) {
          parent.children.splice(idx, 0, child);
          return;
        }
      }
      parent.children.push(child);
    },
    remove(child) {
      detach(child);
    },
    createElement(tag) {
      return {
        kind: "element",
        tag,
        props: {},
        text: "",
        value: "",
        children: [],
        parent: null,
        addEventListener() {},
        removeEventListener() {},
      };
    },
    createText(text) {
      return { kind: "text", props: {}, text, children: [], parent: null };
    },
    createComment(text) {
      return { kind: "comment", props: {}, text, children: [], parent: null };
    },
    setText(node, text) {
      node.text = text;
    },
    setElementText(el, text) {
      el.children.forEach((child) => {
        child.parent = null;
      });
      el.children = text
        ? [{ kind: "text", props: {}, text, children: [], parent: el }]
        : [];
    },
    parentNode(node) {
      return node.parent;
    },
    nextSibling(node) {
      if (!node.parent) {
        return null;
      }
      const idx = node.parent.children.indexOf(node);
      return idx >= 0 && idx + 1 < node.parent.children.length
        ? node.parent.children[idx + 1]
        : null;
    },
    setScopeId() {},
  });

  const root: TestNode = {
    kind: "element",
    tag: "root",
    props: {},
    text: "",
    children: [],
    parent: null,
  };
  const app = renderer.createApp(component);
  app.mount(root);
  return {
    root,
    unmount: () => app.unmount(),
  };
}

function nodeText(node: TestNode): string {
  if (node.kind === "text") {
    return node.text;
  }
  if (node.kind === "comment") {
    return "";
  }
  return node.children.map(nodeText).join("");
}

function findElements(root: TestNode, predicate: (el: TestNode) => boolean): TestNode[] {
  const result: TestNode[] = [];
  const visit = (node: TestNode): void => {
    if (node.kind === "element" && predicate(node)) {
      result.push(node);
    }
    node.children.forEach(visit);
  };
  visit(root);
  return result;
}

function hasClass(el: TestNode, target: string): boolean {
  const raw = el.props.class;
  if (typeof raw === "string") {
    return raw.split(/\s+/).includes(target);
  }
  if (Array.isArray(raw)) {
    return raw.some((item) => typeof item === "string" && item.split(/\s+/).includes(target));
  }
  return false;
}

async function flushAsync(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await Promise.resolve();
  await nextTick();
}

function okJsonResponse(body: unknown): Response {
  return {
    ok: true,
    status: 200,
    json: async () => body,
  } as Response;
}

function httpErrorResponse(status: number): Response {
  return {
    ok: false,
    status,
    json: async () => ({}),
  } as Response;
}

function createDeferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

const YuejianConsoleView = loadYuejianConsoleView();

describe("Console 状态升级告警纯判定函数（resolveUpgradeWarning）", () => {
  it("有文本时返回裁剪首尾空白后的告警消息", () => {
    expect(
      resolveUpgradeWarning({
        ok: true,
        payload: { data: { upgradeWarning: "微信读书网关返回版本过旧提示（errCode=-12013）" } },
      }),
    ).toBe("微信读书网关返回版本过旧提示（errCode=-12013）");

    expect(
      resolveUpgradeWarning({
        ok: true,
        payload: { data: { upgradeWarning: "  请留意插件更新 \t\n " } },
      }),
    ).toBe("请留意插件更新");
  });

  it("upgradeWarning 为 null、缺键或非字符串时返回 null", () => {
    expect(resolveUpgradeWarning({ ok: true, payload: { data: { upgradeWarning: null } } })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: { data: {} } })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: { data: null } })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: {} })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: null })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: undefined })).toBeNull();
    expect(
      resolveUpgradeWarning({
        ok: true,
        payload: { data: { upgradeWarning: 123 as unknown as string } },
      }),
    ).toBeNull();
  });

  it("upgradeWarning 为空串或纯空白时返回 null", () => {
    expect(resolveUpgradeWarning({ ok: true, payload: { data: { upgradeWarning: "" } } })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: { data: { upgradeWarning: "   " } } })).toBeNull();
    expect(resolveUpgradeWarning({ ok: true, payload: { data: { upgradeWarning: "\t\n " } } })).toBeNull();
  });

  it("HTTP 非 2xx 或网络异常时不伪造告警，返回 null", () => {
    expect(resolveUpgradeWarning({ ok: false, reason: "http", status: 500 })).toBeNull();
    expect(resolveUpgradeWarning({ ok: false, reason: "http", status: 404 })).toBeNull();
    expect(resolveUpgradeWarning({ ok: false, reason: "network" })).toBeNull();
  });
});

describe("YuejianConsoleView.vue 挂载、刷新与解耦行为测试", () => {
  let unmountCurrent: (() => void) | null = null;

  beforeEach(() => {
    vi.restoreAllMocks();
  });

  afterEach(() => {
    unmountCurrent?.();
    unmountCurrent = null;
    vi.unstubAllGlobals();
  });

  it("挂载时调用 STATUS_URL 并渲染告警条；刷新后服务端清空告警则隐藏告警条", async () => {
    let statusRound = 0;
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url === SESSION_URL) {
        return okJsonResponse({ data: { secretConfigured: true, csrfToken: "csrf-1" } });
      }
      if (url === STATUS_URL) {
        statusRound += 1;
        return okJsonResponse({
          data: {
            upgradeWarning: statusRound === 1 ? "  请升级技能协议  " : null,
          },
        });
      }
      throw new Error(`unexpected fetch url: ${url}`);
    });
    vi.stubGlobal("fetch", fetchMock);

    const mounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = mounted.unmount;
    await flushAsync();

    const calledUrls = fetchMock.mock.calls.map((call) => String(call[0]));
    expect(calledUrls).toContain(SESSION_URL);
    expect(calledUrls).toContain(STATUS_URL);

    const warnings = findElements(mounted.root, (el) => hasClass(el, "yuejian-console__warning"));
    expect(warnings).toHaveLength(1);
    expect(warnings[0].props.role).toBe("alert");
    expect(nodeText(warnings[0]).trim()).toBe(
      "微信读书提示升级技能协议（不影响当前使用）：请升级技能协议（重启插件后该提示会消失）",
    );

    const refreshBtn = findElements(
      mounted.root,
      (el) => el.tag === "button" && nodeText(el).trim() === "刷新状态",
    )[0];
    expect(refreshBtn).toBeDefined();
    expect(Boolean(refreshBtn.props.disabled)).toBe(false);

    (refreshBtn.props.onClick as () => void)();
    await flushAsync();

    expect(statusRound).toBe(2);
    expect(findElements(mounted.root, (el) => hasClass(el, "yuejian-console__warning"))).toHaveLength(0);
  });

  it("STATUS_URL 返回 HTTP 非 2xx 或网络异常时不渲染假告警也不污染页面错误提示", async () => {
    const fetchHttpFail = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url === SESSION_URL) {
        return okJsonResponse({ data: { secretConfigured: false, csrfToken: "csrf-2" } });
      }
      if (url === STATUS_URL) {
        return httpErrorResponse(503);
      }
      throw new Error(`unexpected fetch url: ${url}`);
    });
    vi.stubGlobal("fetch", fetchHttpFail);

    const httpMounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = httpMounted.unmount;
    await flushAsync();

    expect(findElements(httpMounted.root, (el) => hasClass(el, "yuejian-console__warning"))).toHaveLength(0);
    expect(findElements(httpMounted.root, (el) => hasClass(el, "yuejian-console__error"))).toHaveLength(0);

    httpMounted.unmount();
    unmountCurrent = null;

    const fetchNetworkFail = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url === SESSION_URL) {
        return okJsonResponse({ data: { secretConfigured: true, csrfToken: "csrf-3" } });
      }
      if (url === STATUS_URL) {
        throw new Error("network down");
      }
      throw new Error(`unexpected fetch url: ${url}`);
    });
    vi.stubGlobal("fetch", fetchNetworkFail);

    const netMounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = netMounted.unmount;
    await flushAsync();

    expect(findElements(netMounted.root, (el) => hasClass(el, "yuejian-console__warning"))).toHaveLength(0);
    expect(findElements(netMounted.root, (el) => hasClass(el, "yuejian-console__error"))).toHaveLength(0);
  });

  it("状态请求挂起时不拖住会话 loading，刷新按钮立即可用，告警随后独立渲染", async () => {
    const pendingStatus = createDeferred<Response>();

    const fetchMock = vi.fn((input: RequestInfo | URL) => {
      const url = String(input);
      if (url === SESSION_URL) {
        return Promise.resolve(okJsonResponse({ data: { secretConfigured: true, csrfToken: "csrf-4" } }));
      }
      if (url === STATUS_URL) {
        return pendingStatus.promise;
      }
      return Promise.reject(new Error(`unexpected fetch url: ${url}`));
    });
    vi.stubGlobal("fetch", fetchMock);

    const mounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = mounted.unmount;
    await flushAsync();

    const fullTextBeforeStatus = nodeText(mounted.root);
    expect(fullTextBeforeStatus).not.toContain("正在读取当前状态…");
    expect(fullTextBeforeStatus).toContain("已配置");

    const refreshBtn = findElements(
      mounted.root,
      (el) => el.tag === "button" && nodeText(el).trim() === "刷新状态",
    )[0];
    expect(Boolean(refreshBtn.props.disabled)).toBe(false);
    expect(findElements(mounted.root, (el) => hasClass(el, "yuejian-console__warning"))).toHaveLength(0);

    pendingStatus.resolve(okJsonResponse({ data: { upgradeWarning: "异步到达的告警" } }));
    await flushAsync();

    const warnings = findElements(mounted.root, (el) => hasClass(el, "yuejian-console__warning"));
    expect(warnings).toHaveLength(1);
    expect(nodeText(warnings[0])).toContain("异步到达的告警");
  });

  it("乱序成功：慢的旧状态请求晚于新的快请求返回时，旧告警文本不得覆盖新文本", async () => {
    const reqA = createDeferred<Response>();
    const reqB = createDeferred<Response>();
    let statusCalls = 0;

    const fetchMock = vi.fn((input: RequestInfo | URL) => {
      const url = String(input);
      if (url === SESSION_URL) {
        return Promise.resolve(okJsonResponse({ data: { secretConfigured: true, csrfToken: "csrf-5" } }));
      }
      if (url === STATUS_URL) {
        statusCalls += 1;
        return statusCalls === 1 ? reqA.promise : reqB.promise;
      }
      return Promise.reject(new Error(`unexpected fetch url: ${url}`));
    });
    vi.stubGlobal("fetch", fetchMock);

    const mounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = mounted.unmount;
    await flushAsync();

    const refreshBtn = findElements(
      mounted.root,
      (el) => el.tag === "button" && nodeText(el).trim() === "刷新状态",
    )[0];
    expect(Boolean(refreshBtn.props.disabled)).toBe(false);

    // 用户点击刷新触发更新请求 B，并让 B 先返回新告警
    (refreshBtn.props.onClick as () => void)();
    reqB.resolve(okJsonResponse({ data: { upgradeWarning: "新告警 B" } }));
    await flushAsync();

    expect(statusCalls).toBe(2);
    let warnings = findElements(mounted.root, (el) => hasClass(el, "yuejian-console__warning"));
    expect(warnings).toHaveLength(1);
    expect(nodeText(warnings[0])).toContain("新告警 B");

    // 随后慢的旧请求 A 携带旧告警返回，必须被丢弃，不得覆盖 B
    reqA.resolve(okJsonResponse({ data: { upgradeWarning: "旧告警 A" } }));
    await flushAsync();

    warnings = findElements(mounted.root, (el) => hasClass(el, "yuejian-console__warning"));
    expect(warnings).toHaveLength(1);
    expect(nodeText(warnings[0])).toContain("新告警 B");
    expect(nodeText(warnings[0])).not.toContain("旧告警 A");
  });

  it("乱序失败：旧状态请求晚到以网络异常或 HTTP 非 2xx 收场时，不得清掉新请求已显示的告警", async () => {
    // 子场景 1：旧请求 A 晚到抛出网络异常
    const netReqA = createDeferred<Response>();
    const netReqB = createDeferred<Response>();
    let netStatusCalls = 0;

    vi.stubGlobal(
      "fetch",
      vi.fn((input: RequestInfo | URL) => {
        const url = String(input);
        if (url === SESSION_URL) {
          return Promise.resolve(okJsonResponse({ data: { secretConfigured: true, csrfToken: "csrf-6" } }));
        }
        if (url === STATUS_URL) {
          netStatusCalls += 1;
          return netStatusCalls === 1 ? netReqA.promise : netReqB.promise;
        }
        return Promise.reject(new Error(`unexpected fetch url: ${url}`));
      }),
    );

    const netMounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = netMounted.unmount;
    await flushAsync();

    const netRefreshBtn = findElements(
      netMounted.root,
      (el) => el.tag === "button" && nodeText(el).trim() === "刷新状态",
    )[0];
    (netRefreshBtn.props.onClick as () => void)();
    netReqB.resolve(okJsonResponse({ data: { upgradeWarning: "新告警 B（网络失败乱序场景）" } }));
    await flushAsync();

    netReqA.reject(new Error("late network timeout"));
    await flushAsync();

    let warnings = findElements(netMounted.root, (el) => hasClass(el, "yuejian-console__warning"));
    expect(warnings).toHaveLength(1);
    expect(nodeText(warnings[0])).toContain("新告警 B（网络失败乱序场景）");
    expect(findElements(netMounted.root, (el) => hasClass(el, "yuejian-console__error"))).toHaveLength(0);

    netMounted.unmount();
    unmountCurrent = null;

    // 子场景 2：旧请求 A 晚到返回 HTTP 503
    const httpReqA = createDeferred<Response>();
    const httpReqB = createDeferred<Response>();
    let httpStatusCalls = 0;

    vi.stubGlobal(
      "fetch",
      vi.fn((input: RequestInfo | URL) => {
        const url = String(input);
        if (url === SESSION_URL) {
          return Promise.resolve(okJsonResponse({ data: { secretConfigured: true, csrfToken: "csrf-7" } }));
        }
        if (url === STATUS_URL) {
          httpStatusCalls += 1;
          return httpStatusCalls === 1 ? httpReqA.promise : httpReqB.promise;
        }
        return Promise.reject(new Error(`unexpected fetch url: ${url}`));
      }),
    );

    const httpMounted = createMemoryHost(YuejianConsoleView);
    unmountCurrent = httpMounted.unmount;
    await flushAsync();

    const httpRefreshBtn = findElements(
      httpMounted.root,
      (el) => el.tag === "button" && nodeText(el).trim() === "刷新状态",
    )[0];
    (httpRefreshBtn.props.onClick as () => void)();
    httpReqB.resolve(okJsonResponse({ data: { upgradeWarning: "新告警 B（HTTP 失败乱序场景）" } }));
    await flushAsync();

    httpReqA.resolve(httpErrorResponse(503));
    await flushAsync();

    warnings = findElements(httpMounted.root, (el) => hasClass(el, "yuejian-console__warning"));
    expect(warnings).toHaveLength(1);
    expect(nodeText(warnings[0])).toContain("新告警 B（HTTP 失败乱序场景）");
    expect(findElements(httpMounted.root, (el) => hasClass(el, "yuejian-console__error"))).toHaveLength(0);
  });

  it("YuejianConsoleView.vue 源码将 fetch 结果交给 resolveUpgradeWarning 且 loading 收尾不等待 status", () => {
    const vue = readFileSync(VIEW_PATH, "utf8");

    expect(vue).toContain('const STATUS_URL = "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/status"');
    expect(vue).toContain("resolveUpgradeWarning");
    expect(vue).toMatch(/upgradeWarning\.value\s*=\s*resolveUpgradeWarning\(/);
    expect(vue).toMatch(/<p\s+v-if="upgradeWarning"\s+class="yuejian-console__warning"\s+role="(alert|status)">/);
    expect(vue).toContain("#fffbeb");
    expect(vue).toContain("#f59e0b");

    const loadSessionMatch = vue.match(/async function loadSession\(\)[\s\S]*?\n\}/);
    expect(loadSessionMatch).not.toBeNull();
    const loadSessionBody = loadSessionMatch?.[0] ?? "";
    expect(loadSessionBody).toContain("loading.value = false");
    expect(loadSessionBody).not.toContain("loadStatus");
    expect(loadSessionBody).not.toContain("statusPromise");
  });
});
