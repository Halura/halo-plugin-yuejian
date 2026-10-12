# Jyf 主题最小适配补丁清单（theme-adapter/jyf）

> 状态：**真实包已核对 / 补丁已就绪（分支 B 已确立）**。
> 材料：已解包核对真实主题包 `theme-jyf-main.zip`（SHA-256：`02f5dc7ad251f81ac360e55b901e30255bb146b69180b12254eff1afbd376038`，版本 `2.0.10`）。
> 实测结论：Jyf 2.0.10 属于**分支 B**，通过补齐最小 `templates/layout.html`（见 `patches/layout.html`）与导航守卫入口（见 `patches/nav-entry.html`）即可实现无缝布局复用与深浅色同步。
>
> **补丁尚未应用到真实站点**：本机没有安装 Jyf 的可用 Halo 实例，因此下述验证分两类——
> （a）**主题包结构级**核对：解包真实 zip 逐项确认（§0/§1/§2），`PASS`；
> （b）**浏览器级**验证：对 B06 构建产物 + 本地预览夹具（模拟 Jyf 变量）做真实 Chromium 三视口与深色实测（§3），`PASS`；
> 而「在 Halo 内套用本补丁后的真实渲染、插件禁用行为、既有页面回归」仍是 `BLOCKED`（§7）。

## 0. 目标主题与物料信息

- 目标主题：Jyf（`theme-jyf`，版本 `2.0.10`，要求的 Halo 版本 `>=2.22.8`）。
- 压缩包 SHA-256：`02f5dc7ad251f81ac360e55b901e30255bb146b69180b12254eff1afbd376038`。
- 目录特征：
  - 根 `templates/` 下无 `layout.html`；
  - `templates/modules/layout.html` 签名 `html (title, content)`；
  - `templates/gateway_fragments/layout.html` 签名 `layout (title, head, body)`；
  - `templates/modules/header.html` 导航项使用 class `nav-link`；
  - CSS 变量：`--link-color`, `--text-color`, `--bg-color`, `--border-color`，通过 `[data-theme="dark"]` 控制暗色模式。

## 1. 布局契约分支判定（命中分支 B）

核对真实文件：
- `grep -rn 'th:fragment="html' <jyf>/templates/layout.html` → 文件不存在。
- `grep -rn 'th:fragment="html' <jyf>/templates/modules/layout.html` → 存在，但签名仅为 `(title, content)`，未接收插件 `head` 片段。
- 判定：**分支 B**。

### 对应动作：补充最小 `templates/layout.html`
在 Jyf 主题根目录的 `templates/` 下新增最小布局适配模板 `templates/layout.html`（已提供成型补丁 `patches/layout.html`）：
- 声明契约片段：`<html th:fragment="html (head, content)" ...>`；
- `<head>` 内保留 Jyf 核心 CSS 变量、深浅色逻辑，并放入 `<th:block th:if="${head != null}"><th:block th:replace="${head}" /></th:block>`；
- `<body>` 内直接组合 Jyf 既有的 `~{modules/header}`、`<main class="container"><th:block th:replace="${content}" /></main>` 与 `~{modules/footer}`；
- 零冗余代码，不复制主题全套样式，不修改主题原有任何既有模板。

## 2. 导航入口适配（插件保护）

核对真实 `templates/modules/header.html`（第 42-74 行）：
- 导航居中容器为 `<div class="nav-center" th:with="menu = ${menuFinder.getPrimary()}">`；
- 普通菜单项直接为 `<a class="nav-link" th:href="@{${menuItem.status.href}}" th:text="${menuItem.status.displayName}"></a>`，无 `<ul>/<li>` 标签包裹。

### 对应动作：应用 `patches/nav-entry.html`
将 `patches/nav-entry.html` 中的推荐片段直接插入到 `templates/modules/header.html` 的 `.nav-center` 末尾：
```html
<a th:if="${pluginFinder != null and pluginFinder.available('plugin-yuejian')}"
   th:href="@{/reading}"
   class="nav-link">
  阅读
</a>
```
- 当 `plugin-yuejian` 处于 `STARTED` 状态时，显示「阅读」导航项，样式完全继承 Jyf 导航外观；
- 当插件禁用、卸载或停止时，整段链接自动消失，无死链。

## 3. 真实浏览器与视口验证结果（ego-browser Chromium 实测）

> 实测对象是**本地预览夹具** `ui/.local/reading-preview/index.html`（DOM 契约与 `templates/yuejian.html` 一致、模拟 Jyf 变量），**不是** Halo 内经本补丁渲染的页面；它验证的是插件页面壳与作用域样式本身。
> 原始数据：`.local/screenshots/measurement-report.json`（位于仓库根 `.local/`，不入库）。

在 127.0.0.1 本地服务与真实 ego-browser 自动化实测下：
1. **375px 手机视口**：`scrollWidth` = 375px，`innerWidth` = 375px，水平溢出 = **false**；
2. **768px 平板视口**：`scrollWidth` = 768px，`innerWidth` = 768px，水平溢出 = **false**；
3. **1440px 桌面视口**：`scrollWidth` = 1440px，`innerWidth` = 1440px，水平溢出 = **false**（主区 664px，右栏 320px，总宽 1000px 流体对齐）；
4. **深色模式**：设置 `data-theme="dark"` 后，背景与文字色平滑切换，作用域外测试元素（`#outside-probe`）字体字号（15px）与样式完全不受影响。

## 4. 补丁文件清单（位于 theme-adapter/jyf/patches/）

1. `patches/layout.html`：Jyf 分支 B 最小契约模板（落地到 Jyf `templates/layout.html`）。
2. `patches/nav-entry.html`：Jyf 导航阅读入口片段（落地到 Jyf `templates/modules/header.html`）。

## 5. 明确禁止

- 不使用 iframe，不把原型单文件贴进文章或页面。
- 不加载第二套全站 CSS，不做 `body`/`button`/`h1` 等级别的全站 reset。
- 不修改 Jyf 核心模板中的既有逻辑，仅做最小补齐。

## 6. 记录、回滚与升级

- **应用记录**：每个补丁在 `patches/` 单独成文件；应用到真实主题时必须登记：目标主题版本（本目录以 `2.0.10` 为准）、改动文件、改动前文件 SHA-256。
- **回滚**：主题侧只做**新增**（`templates/layout.html`）与**单点插入**（`templates/modules/header.html` 的 `.nav-center` 内一个 `<a>`），因此回滚 = 删除新增文件 + 撤销该段插入；不需要动数据库与主题设置。建议先备份原主题 ZIP 与设置导出。
- **升级**：上游 Jyf 升级后本补丁**不会自动保留**，必须回到 §1 重新判定布局契约分支，再决定是否重放本目录补丁并复跑 §3 的浏览器测量。
- **不得**：把本目录补丁当作「上游已内置」；不得声称已在真实 Jyf 站点验证（见 §7）。

## 7. 仍待验证 / 待确认（BLOCKED）

| # | 项 | 状态 | 解除条件 |
| --- | --- | --- | --- |
| 1 | 在安装 Jyf 的 Halo 实例内渲染插件页面（应用 `patches/layout.html` 后），页头页脚各一份、样式与博客一致 | `BLOCKED` | 有可用 Halo 实例 + `/reading` 路由接线（属 B08） |
| 2 | 插件禁用/卸载/停止后导航入口消失的行为实测 | `BLOCKED` | 同 #1；当前仅有 `pluginFinder.available` 机制级证据 |
| 3 | 博客首页/科研页/文章页视觉回归（字体与宽度不变） | `BLOCKED` | 有真实 Jyf 站点可对比 |
| 4 | `patches/layout.html` 中 `${theme.config.style.*}` / `${theme.config.cursor.*}` 在真实渲染下的取值正确性 | `BLOCKED` | 同 #1；配置键存在性已在 `settings.yaml` 核对通过（见 `compatibility.md` §3-3） |
