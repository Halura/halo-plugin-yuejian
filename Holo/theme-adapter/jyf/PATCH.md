# Jyf 主题最小适配补丁清单（theme-adapter/jyf）

> 状态：**已在本地 18090 实装并通过 R1 验证**（仅应用 `patches/layout.html`；`patches/nav-entry.html` 未应用，见 §2 与 §6.1）。
> 材料：历史离线核对依据 `theme-jyf-main.zip`（版本 `2.0.10`，历史记录 SHA-256 `02f5dc7ad251f81ac360e55b901e30255bb146b69180b12254eff1afbd376038`）；2026-11-16 本地 18090 实装因本机无原始 zip，由解压目录合入 `patches/layout.html` 后重打包为 `Holo/.local/evidence/ui-r1/theme-jyf-2.0.10-ui-r1.zip` 安装（详细哈希与不可比说明见 §6.1）。
> 实测结论：
> （a）**主题包结构级**核对（§0/§1/§2），`PASS`；
> （b）**本地预览夹具浏览器级**测量（§3，Chromium 三视口与深色），`PASS`；
> （c）**本地 18090 站内 R1 实测**（§6.1）：Theme API `pageLayout.state=SUPPORTED`，`/reading`（1440/768/375 三视口稳定态均 `scrollWidth = innerWidth`、`navOpacity = 1`、5 项导航可见、`hasErrorText = false`；5 个 tab 中书架/私人笔记/划线与想法/发现有内容、阅读足迹呈正常空态，书籍详情显示完整目录与私人笔记区正常空态）及首页/文章页均保留 Jyf 顶栏与页脚，Earth 真实 `ConfigMap` 配置经 `grid_2` 标记往返验证保留并已恢复基线（`restoredEqual = true`），`PASS`；
> 仍 **未验证 / 风险**：站内深色模式未单独实测（`NOT_RUN`）；`nav-entry.html` 未应用，插件禁用/卸载后主菜单「阅间」数据不会自动隐藏而会成死链（`NOT_RUN`）；上游主题升级会覆盖补丁，重放验证 `NOT_RUN`。

## 0. 目标主题与物料信息

- 目标主题：Jyf（`theme-jyf`，版本 `2.0.10`，要求的 Halo 版本 `>=2.22.8`）。
- 主题元数据核对：`theme.yaml` SHA-256 `7b1fd423338cf008f91cf1e98056610322534c9d1cc6cb8eb412562f811f9352`（`version: 2.0.10` / `requires: >=2.22.8`）。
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

## 2. 导航入口适配（插件保护与实际未应用说明）

核对真实 `templates/modules/header.html`（第 42-74 行）：
- 导航居中容器为 `<div class="nav-center" th:with="menu = ${menuFinder.getPrimary()}">`；
- 普通菜单项直接为 `<a class="nav-link" th:href="@{${menuItem.status.href}}" th:text="${menuItem.status.displayName}"></a>`，无 `<ul>/<li>` 标签包裹。

### `patches/nav-entry.html` 的预期片段与边界
将 `patches/nav-entry.html` 中的推荐片段插入到 `templates/modules/header.html` 的 `.nav-center` 末尾时：
```html
<a th:if="${pluginFinder != null and pluginFinder.available('plugin-yuejian')}"
   th:href="@{/reading}"
   class="nav-link">
  阅读
</a>
```
- 适用边界：**仅适用 Jyf `.nav-center` 结构**，不适用于 `theme-earth` 等其他主题；
- 守卫语义：`pluginFinder.available('plugin-yuejian')` 仅在该硬编码 `<a>` 链接上生效（插件处于 `STARTED` 才渲染，禁用/卸载时不输出），**不保护** Halo Console 主菜单中配置的菜单数据。

### 2026-11-16 本地 18090 实装情况：**`nav-entry.html` 未应用**
- **原因**：18090 站点主菜单（Primary Menu）已在 Console 中配置「阅间」→ `/reading`（全站共 5 项菜单），若再应用 `nav-entry.html` 会在导航栏产生两个重复入口。
- **影响与风险**：因采用 Console 主菜单配置且未应用 `nav-entry.html`，当 `plugin-yuejian` 被禁用或卸载时，主菜单中的「阅间」不会自动消失，会成为指向 `/reading` 的死链。

## 3. 真实浏览器与视口验证结果（本地预览夹具实测）

> 本节实测对象是**本地预览夹具** `ui/.local/reading-preview/index.html`（DOM 契约与 `templates/yuejian.html` 一致、模拟 Jyf 变量），用于验证插件页面壳与作用域样式本身；站内 Halo + Jyf 实测见 §6.1。
> 原始数据：`.local/screenshots/measurement-report.json`（位于仓库根 `.local/`，不入库）。

在 127.0.0.1 本地服务与真实 Chromium 浏览器自动化实测下（当时使用本地浏览器工具驱动）：
1. **375px 手机视口**：`scrollWidth` = 375px，`innerWidth` = 375px，水平溢出 = **false**；
2. **768px 平板视口**：`scrollWidth` = 768px，`innerWidth` = 768px，水平溢出 = **false**；
3. **1440px 桌面视口**：`scrollWidth` = 1440px，`innerWidth` = 1440px，水平溢出 = **false**（主区 664px，右栏 320px，总宽 1000px 流体对齐）；
4. **深色模式**：设置 `data-theme="dark"` 后，背景与文字色平滑切换，作用域外测试元素（`#outside-probe`）字体字号（15px）与样式完全不受影响。

## 4. 补丁文件清单（位于 theme-adapter/jyf/patches/）

1. `patches/layout.html`：Jyf 分支 B 最小契约模板（落地到 Jyf `templates/layout.html`，**已于 2026-11-16 实装到 18090**）。
2. `patches/nav-entry.html`：Jyf 导航阅读入口片段（仅适用 Jyf `templates/modules/header.html` 的 `.nav-center`，**2026-11-16 实装未应用**）。

## 5. 明确禁止

- 不使用 iframe，不把原型单文件贴进文章或页面。
- 不加载第二套全站 CSS，不做 `body`/`button`/`h1` 等级别的全站 reset。
- 不修改 Jyf 核心模板中的既有逻辑，仅做最小补齐。

## 6. 记录、回滚与升级

- **应用记录**：每个补丁在 `patches/` 单独成文件；应用到真实主题时必须登记：目标主题版本（本目录以 `2.0.10` 为准）、改动文件、改动前哈希或目录指纹。
- **理论回滚**：主题侧仅做新增（`templates/layout.html`）或可选单点插入（`templates/modules/header.html`），因此回滚 = 删除新增文件（及撤销可选插入）；不需要动数据库与主题设置。建议先备份原主题 ZIP 与设置导出。
- **升级**：上游 Jyf 升级后本补丁**不会自动保留**（自定义 `templates/layout.html` 会被覆盖丢失），必须回到 §1 重新判定布局契约分支，再决定是否重放本目录补丁并复跑验证。
- **不得**：把本目录补丁当作「上游已内置」；不得超出实际执行范围宣称未测试项已通过（见 §7）。

### 6.1 本地 18090 实装记录与回滚说明（2026-11-16）
- **安装方式与哈希（SHA-256）**：
  - 本机无原始 `theme-jyf-main.zip`，由解压目录合入 `patches/layout.html`（未应用 `nav-entry.html`）后重打包安装：
    - 源目录哈希：`b436f48298c4e1d7533f6ab7c817f3a9f158f8ce0e39c8705831af04449f045b`
    - 含补丁暂存目录哈希：`707d75a402b0c44d46ba72c3eb3cc4982bf578ebf9423c827d126badb6a8e6f1`
    - `theme.yaml`：`7b1fd423338cf008f91cf1e98056610322534c9d1cc6cb8eb412562f811f9352`（`version: 2.0.10` / `requires: >=2.22.8`）
    - `templates/layout.html`：`61c9753bcd4d902c9df1d5669523ebdd9a93e00acf7205a8ddd1bf5eb0e12512`
    - 新打包 zip（`Holo/.local/evidence/ui-r1/theme-jyf-2.0.10-ui-r1.zip`）：`d04633eabef2fae8cb5761415f2b2eef1d76545bd73c9ea49b6ca8b946d41b5d`
    - 历史 `02f5dc7a...` 不可比说明：本机已无原始 zip，且重打包 zip 的归档生成方式与元数据不同，历史值不可复算比对。
- **Theme API 与主题切换真实配置保留（`ConfigMap` 标记往返验证）**：
  - 安装后 `theme-jyf` 的 `pageLayout.state = SUPPORTED`，`message = 'templates/layout.html declares html(head, content).'`；`theme-earth` 仍为 `MISSING`。站点仅安装 Earth 与 Jyf 两套主题，最终激活 `theme-jyf`（`activated-final.json`）。
  - 边界说明：`earth-setting-before.json` 与 `earth-setting-after.json` 仅为 `Setting` 表单 schema（`spec` 8 forms），不能代表实际 `ConfigMap` 配置值；真实配置保留由 `Holo/.local/evidence/ui-r1/` 下 json-config 快照与受控标记往返测试证明：基线 `earth-config-baseline.json`（`layout.post_list_layout = "grid_3"`）→ 写入标记 `earth-config-marker.json`（`"grid_2"`）→ 回读 `earth-config-marker-after.json` 与 Earth 激活态 `earth-config-active-earth.json`（均为 `"grid_2"`）→ 经 `Earth → Jyf → Earth → Jyf` 切换周期后 `earth-config-after-cycle.json` 仍保持 `"grid_2"` → 通过 `PUT` 204（空响应体 `put-resp.json`）恢复基线并读取 `earth-config-restored.json` 验证 `restoredEqual = true`（恢复为 `"grid_3"`）；切回 Earth 时首页导航仍含「阅间」。
- **浏览器与六页实测证据（`Holo/.local/evidence/ui-r1/`）**：
  - `/reading`（1440 / 768 / 375 视口）：依据 `browser-evidence-viewports.json` 与稳定态展开菜单截屏 `reading-jyf-375-menu-stable.png`、`reading-jyf-768-menu-stable.png`、`reading-jyf-1440-full.png`（另含登录态 `reading-jyf.png`、`reading-jyf-1440.png`），三视口均满足 `headerCount = 1`、`footerCount = 1`、`scrollWidth = innerWidth`（`overflow = false`）、`hasErrorText = false`；375/768 展开后 `navOpacity = "1"`（`navClass = "nav-center active"`），全部 5 项导航（含「阅间」）`visible = true` 且 `w > 0, h > 0`。
  - 六页状态逐页区分：书架（`tab-shelf-jyf.png`）、私人笔记（`tab-notes-jyf.png`）、划线与想法（`tab-annotations-jyf.png`）、发现（`tab-discover-jyf.png`）均有列表/网格内容；**阅读足迹**（`tab-stats-jyf.png`）正常渲染并处于**正常空态**（「该周期还没有同步数据」），不作已填充统计数据宣称；**书籍详情**（`book-detail-top-jyf.png`、`book-detail-full-jyf.png`、`book-detail-toc-jyf.png`、`book-detail-notes-jyf.png`、`browser-evidence-detail.json`）显示元信息与完整章节目录（`hasToc = true`，`scrollY = 410`）及私人笔记区（`hasPrivateNotes = true`，`scrollY = 1805`，正常空态提示「当前书籍尚未创建私人笔记。如需记录，请前往 Console 编辑。」／「尚未创建笔记」，`hasEmptyNote = true`）。
  - 首页 / 文章页：header/footer 各 1、nav 5 项含「阅间」（`home-jyf.png`、`article-jyf.png`）。
- **本次实装的实际回滚操作**：
  - 仅在重打包的 Jyf 中新增了 `templates/layout.html`（未修改 Jyf 既有模板，也未应用 `nav-entry.html`）。
  - 回滚方式二选一：① 在 Halo Console 直接切换激活 `theme-earth`（已通过真实 `ConfigMap` `grid_2` 标记往返及 `PUT` 204 恢复实测证明完整保留，`restoredEqual = true`）；② 从 Jyf 删除 `templates/layout.html` 后重新打包安装（不触碰数据库与主题设置）。

## 7. 验证状态与待确认清单（R1 实装后）

| # | 项 | 状态 | 实测依据 / 未验证原因 |
| --- | --- | --- | --- |
| 1 | 在安装 Jyf 的 Halo 实例内渲染插件页面（应用 `patches/layout.html` 后），页头页脚各一份、样式与博客一致 | `PASS` | 2026-11-16 18090 实测：`pageLayout.state=SUPPORTED`；`/reading` 在 1440/768/375 均含 Jyf `headerCount=1` / `footerCount=1`、`scrollWidth=innerWidth`、`navOpacity=1`、5 项导航（含「阅间」）`visible=true`、`hasErrorText=false`；5 个 tab 中书架/私人笔记/划线与想法/发现有内容、阅读足迹为正常空态（「该周期还没有同步数据」），详情页含完整目录（`hasToc=true`）与私人笔记空态（`hasPrivateNotes=true`、`hasEmptyNote=true`）（`Holo/.local/evidence/ui-r1/browser-evidence-viewports.json`、`reading-jyf-375-menu-stable.png`、`reading-jyf-768-menu-stable.png`、`reading-jyf-1440-full.png`、`tab-*-jyf.png`、`book-detail-{top,full,toc,notes}-jyf.png`、`browser-evidence-detail.json`）。注：站内深色模式未单独实测 |
| 2 | 插件禁用/卸载/停止后导航入口消失的行为实测 | `NOT_RUN` | 当前 18090 **未应用** `patches/nav-entry.html`，「阅间」来自主菜单配置数据；`pluginFinder.available('plugin-yuejian')` 守卫不保护菜单数据，插件禁用后菜单数据会成死链；该项未实测 |
| 3 | 博客首页/文章页视觉回归（原表含科研页） | `PASS` | 2026-11-16 18090 实测 Jyf 首页与文章页 header/footer 各 1、nav 5 项含「阅间」（`Holo/.local/evidence/ui-r1/home-jyf.png`、`article-jyf.png`）。注：原列「科研页」未在 18090 实测 |
| 4 | `patches/layout.html` 中 `${theme.config.style.*}` / `${theme.config.cursor.*}` 在真实渲染下的取值正确性 | `PASS（浅色渲染正常；深色模式未单独实测）` | 18090 Jyf 站内渲染 `/reading` 正常输出页面且无模板异常（`Holo/.local/evidence/ui-r1/reading-jyf.png`）；深色模式未单独在站内实测 |
| 5 | 上游 Jyf 升级后补丁重放与复验 | `NOT_RUN` | 主题升级会覆盖自定义 `templates/layout.html` 导致补丁丢失；当前无升级包，待上游发版后按 §1 重判定与复验 |
