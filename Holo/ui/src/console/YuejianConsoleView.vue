<!--
  阅间 Console 页面（T16）：微信读书凭据区块。

  设计约束：
  * 唯一用途是「代建/轮换凭据 Secret」——因为 Halo Console 的密钥选择器只能生成
    `secret-xxxx` 名称，无法满足插件的 `yuejian-` 前缀规则，普通用户自己建不出来。
  * Key 只存在于本地输入框（`apiKey` ref）与一次 POST 的请求体里：
    提交成功后立刻清空输入框，**不写 localStorage/sessionStorage、不进 URL、不进日志**。
  * 页面只显示「是否已配置」与 Secret 名称（服务端返回），**从不回显 Key**。
-->
<script setup lang="ts">
import { onMounted, ref } from "vue";
import PrivateNoteEditor from "./PrivateNoteEditor.vue";
import {
  resolveUpgradeWarning,
  type ConsoleStatusEnvelope,
  type ConsoleStatusOutcome,
} from "./console-status";

const SESSION_URL = "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/session";
const CREDENTIAL_URL = "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/credential-secret";
const STATUS_URL = "/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/status";
/** 本端点代建/轮换的固定 Secret 名（与后端 CredentialEndpoint.CREDENTIAL_SECRET_NAME 一致）。 */
const MANAGED_SECRET_NAME = "yuejian-weread";

const currentTab = ref<"credential" | "notes">("credential");
const loading = ref(true);
const configured = ref(false);
const secretName = ref<string>(MANAGED_SECRET_NAME);
const upgradeWarning = ref<string | null>(null);
const apiKey = ref("");
const busy = ref(false);
const message = ref("");
const error = ref("");
let csrfToken = "";
let statusRequestSeq = 0;

function describe(error: unknown): string {
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return "请求失败，请稍后重试";
}

async function loadStatus(): Promise<void> {
  const seq = ++statusRequestSeq;
  let outcome: ConsoleStatusOutcome;
  try {
    const response = await fetch(STATUS_URL, { credentials: "same-origin" });
    if (!response.ok) {
      outcome = { ok: false, reason: "http", status: response.status };
    } else {
      const payload = (await response.json().catch(() => null)) as ConsoleStatusEnvelope | null;
      outcome = { ok: true, payload };
    }
  } catch {
    outcome = { ok: false, reason: "network" };
  }
  if (seq !== statusRequestSeq) {
    return;
  }
  upgradeWarning.value = resolveUpgradeWarning(outcome);
}

async function loadSession(): Promise<void> {
  loading.value = true;
  error.value = "";
  try {
    const response = await fetch(SESSION_URL, { credentials: "same-origin" });
    if (!response.ok) {
      throw new Error(`读取会话失败（HTTP ${response.status}）`);
    }
    const envelope = (await response.json()) as {
      data?: { secretConfigured?: boolean; csrfToken?: string };
    };
    configured.value = envelope.data?.secretConfigured === true;
    csrfToken = envelope.data?.csrfToken ?? "";
  } catch (cause) {
    error.value = describe(cause);
  } finally {
    loading.value = false;
  }
}

function refreshState(): void {
  void loadSession();
  void loadStatus();
}

async function save(): Promise<void> {
  if (busy.value) {
    return;
  }
  message.value = "";
  error.value = "";
  const value = apiKey.value.trim();
  if (!value) {
    error.value = "请先填写微信读书 API Key";
    return;
  }
  busy.value = true;
  try {
    const response = await fetch(CREDENTIAL_URL, {
      method: "POST",
      credentials: "same-origin",
      headers: {
        "Content-Type": "application/json",
        "X-Yuejian-CSRF": csrfToken,
      },
      body: JSON.stringify({ apiKey: value }),
    });
    if (!response.ok) {
      const detail = (await response.json().catch(() => null)) as
        | { error?: { message?: string; code?: string } }
        | null;
      const suffix = detail?.error?.code ? `（${detail.error.code}）` : "";
      throw new Error(`${detail?.error?.message ?? `保存失败（HTTP ${response.status}）`}${suffix}`);
    }
    const envelope = (await response.json()) as { data?: { name?: string; configured?: boolean } };
    secretName.value = envelope.data?.name ?? MANAGED_SECRET_NAME;
    configured.value = envelope.data?.configured === true;
    message.value = `已保存：Secret ${secretName.value} 已由插件写入并指向当前配置。`;
  } catch (cause) {
    error.value = describe(cause);
  } finally {
    // 无论成败都清空输入框：Key 不留在这份组件状态里。
    apiKey.value = "";
    busy.value = false;
  }
}

onMounted(() => {
  refreshState();
});
</script>

<template>
  <div class="yuejian-console">
    <h1>阅间</h1>
    <p class="yuejian-console__lead">
      微信读书个人阅读档案：默认私密、逐项主动公开。支持凭据管理与私人富文本笔记。
    </p>

    <!-- Console 顶层 Tab 导航 -->
    <div class="yuejian-console__tabs" role="tablist">
      <button
        type="button"
        role="tab"
        :aria-selected="currentTab === 'credential'"
        class="yuejian-console__tab-btn"
        :class="{ active: currentTab === 'credential' }"
        @click="currentTab = 'credential'"
      >
        微信读书凭据
      </button>
      <button
        type="button"
        role="tab"
        :aria-selected="currentTab === 'notes'"
        class="yuejian-console__tab-btn"
        :class="{ active: currentTab === 'notes' }"
        @click="currentTab = 'notes'"
      >
        私人笔记
      </button>
    </div>

    <!-- 微信读书凭据区块 -->
    <section v-if="currentTab === 'credential'" class="yuejian-console__card">
      <h2>微信读书凭据</h2>

      <p v-if="upgradeWarning" class="yuejian-console__warning" role="alert">
        微信读书提示升级技能协议（不影响当前使用）：{{ upgradeWarning }}（重启插件后该提示会消失）
      </p>

      <p v-if="loading">正在读取当前状态…</p>
      <p v-else>
        当前状态：
        <strong>{{ configured ? "已配置" : "未配置" }}</strong>
        <span> · 插件管理的 Secret 名称：<code>{{ secretName }}</code></span>
      </p>

      <p class="yuejian-console__hint">
        为什么要在这里填：Halo Console 的密钥选择器只能生成 <code>secret-xxxx</code> 名字，
        无法满足插件要求的 <code>yuejian-</code> 前缀。保存后由插件代建（或轮换）
        <code>{{ secretName }}</code> 并自动指向它，凭据内容只存在 Halo 的 Secret 里。
      </p>

      <label class="yuejian-console__field">
        <span>微信读书 API Key</span>
        <input v-model="apiKey" type="password" autocomplete="off" placeholder="wrk-..." />
      </label>

      <div class="yuejian-console__actions">
        <button type="button" :disabled="busy" @click="save">
          {{ busy ? "保存中…" : "保存凭据" }}
        </button>
        <button type="button" :disabled="busy || loading" @click="refreshState">刷新状态</button>
      </div>

      <p v-if="message" class="yuejian-console__ok" role="status">{{ message }}</p>
      <p v-if="error" class="yuejian-console__error" role="alert">{{ error }}</p>
      <p class="yuejian-console__hint">
        提示：本页只保存凭据内容到 Secret，不显示也不回传 Key；提交后输入框会立即清空。
      </p>
    </section>

    <!-- 私人笔记富文本编辑页区块 -->
    <section v-else-if="currentTab === 'notes'">
      <PrivateNoteEditor />
    </section>
  </div>
</template>

<style scoped>
.yuejian-console {
  padding: 16px;
}
.yuejian-console__lead {
  color: var(--halo-secondary-color, #6b7280);
}
.yuejian-console__tabs {
  display: flex;
  gap: 8px;
  margin-top: 16px;
  margin-bottom: 8px;
  border-bottom: 1px solid #e5e7eb;
  padding-bottom: 8px;
}
.yuejian-console__tab-btn {
  padding: 6px 14px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  background-color: #f9fafb;
  color: #4b5563;
  font-size: 13px;
  cursor: pointer;
}
.yuejian-console__tab-btn.active {
  background-color: #2563eb;
  color: #fff;
  border-color: #1d4ed8;
  font-weight: 500;
}
.yuejian-console__card {
  margin-top: 16px;
  max-width: 560px;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 16px;
}
.yuejian-console__field {
  display: block;
  margin: 12px 0;
}
.yuejian-console__field span {
  display: block;
  margin-bottom: 4px;
  font-size: 13px;
}
.yuejian-console__field input {
  width: 100%;
  height: 34px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  padding: 0 8px;
}
.yuejian-console__actions {
  display: flex;
  gap: 8px;
}
.yuejian-console__actions button {
  height: 32px;
  padding: 0 12px;
  border: 1px solid #d1d5db;
  border-radius: 6px;
  cursor: pointer;
}
.yuejian-console__hint {
  margin-top: 8px;
  font-size: 12px;
  color: var(--halo-secondary-color, #6b7280);
}
.yuejian-console__ok {
  color: #047857;
}
.yuejian-console__error {
  color: #b91c1c;
}
.yuejian-console__warning {
  margin: 12px 0;
  padding: 10px 12px;
  border: 1px solid #f59e0b;
  border-radius: 6px;
  background-color: #fffbeb;
  color: #92400e;
  font-size: 13px;
  line-height: 1.5;
}
</style>
