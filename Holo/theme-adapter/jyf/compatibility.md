# Jyf 主题适配兼容性记录（theme-adapter/jyf）

> 结论：**Jyf 2.0.10 真实包已核对，布局契约命中分支 B，最小补丁（`patches/layout.html`）已于 2026-11-16 在本地 18090 实例实装并通过 R1 验证**；
> **本地 18090 实测确认**：Theme API `pageLayout.state=SUPPORTED`，`/reading`（1440/768/375 三视口稳定态、5 个 tab 与书籍详情页）及首页/文章页均保留 Jyf 顶栏与页脚且无横向溢出，Earth 真实 `ConfigMap` 配置经 `grid_2` 标记往返切换验证完整保留并已恢复基线（`restoredEqual=true`）；`patches/nav-entry.html` **未应用**（站点主菜单已有「阅间」→ `/reading`）。
> 仍 **未验证 / 待跟踪**：插件禁用/卸载后主菜单「阅间」数据不会自动隐藏（会成死链，因未应用 `nav-entry.html` 且守卫不保护菜单数据）、站内深色模式单独实测、上游 Jyf 升级后补丁重放。
> 证据分档沿用 §4/§6：`PASS` = 本次实际执行；`NOT_RUN` = 未执行；`BLOCKED` = 缺条件无法执行。

## 1. 运行环境与物料信息

| 项 | 值 | 来源 / 证据 |
| --- | --- | --- |
| Halo | 2.26.1（`plugin.yaml` 要求 `>=2.26.1`） | `src/main/resources/plugin.yaml` |
| 本机运行包 | `.local/halo-2.26.1/downloads/halo-2.26.1.jar` | 本地文件 |
| 模板引擎 | Thymeleaf 3.1.3 + thymeleaf-spring6 | Halo `HaloTemplateEngine` |
| Jyf 主题包 | 历史离线核对：`theme-jyf-main.zip`（版本 `2.0.10`，要求 Halo `>=2.22.8`，历史记录 SHA-256 `02f5dc7ad251f81ac360e55b901e30255bb146b69180b12254eff1afbd376038`；本机现已无原始 zip，2026-11-16 由解压目录重打包为 `Holo/.local/evidence/ui-r1/theme-jyf-2.0.10-ui-r1.zip`，见「本地实例实装记录」不可比说明） | 解包核对；`theme.yaml` 版本行 |
| 浏览器实测环境 | ego-browser（Chromium 内核）驱动真实视口测量与截屏 | `.local/screenshots/measurement-report.json`；2026-11-16 18090 站内实测见 `Holo/.local/evidence/ui-r1/` |
| 前端产物（修复后） | `static/reading/yuejian-reading.js` **96.48 kB** / `.css` 7.89 kB | `ui/build/dist-reading/`；本次实测中修复了浏览器加载缺陷（见 §4 末条） |

## 2. Halo 2.26.1 布局契约核对

| 结论 | 证据 |
| --- | --- |
| 布局契约模板名 = `layout`／`layout.html`，片段名 `html`，参数 `(head, content)` | `run/halo/app/theme/PageLayoutContract.class` 的 `isContractTemplate` 比较 `layout`/`layout.html`；核心兜底模板 `BOOT-INF/classes/templates/layout.html` 上 `th:fragment="html (head, content)"`（本机解包核对） |
| 插件模板请求布局时，Halo 解析到主题 `templates/layout.html`；主题不支持时回退核心兜底 | `PageLayoutTemplateResolver#computeTemplateResource`：仅当调用方是插件模板且请求契约模板名时生效；`themeLayoutSupported == true` 走主题 `templates/layout.html`，否则走 classpath 核心兜底 |
| 导航状态保护 | `@Finder("pluginFinder")`（`DefaultFinderRegistry` 注入模板上下文）+ `PluginFinderImpl.available(name)` = pf4j 插件存在 && `PluginState.STARTED` |

## 3. Jyf 2.0.10 真实主题模板核对结论（PASS）

解包 `theme-jyf-main.zip` 逐项核对：

1. **布局契约命中间接分支 B**：
   - 根 `templates/` 下**无** `layout.html`（契约模板缺失）；
   - `templates/modules/layout.html` 签名仅为 `html (title, content)`（不接收插件 `head` 片段）；
   - `templates/gateway_fragments/layout.html` 签名仅为 `layout (title, head, body)`；
   - 结论：按 `PATCH.md` §1 走**分支 B**——新增最小 `templates/layout.html`（成品见 `patches/layout.html`），复用主题既有 `modules/header`、`modules/footer` 与样式/变量体系，**不改动主题任何既有模板**。
2. **导航入口结构与插入点（边界说明）**：
   - `templates/modules/header.html` 的导航容器为 `<div class="nav-center" th:with="menu = ${menuFinder.getPrimary()}">`，普通菜单项直接是 `<a class="nav-link" ...>`（无 `<ul>/<li>` 包裹）；
   - `patches/nav-entry.html` 的推荐片段（形式 A）按该结构对齐并带 `pluginFinder.available('plugin-yuejian')` 守卫，**仅适用 Jyf `.nav-center`**，`pluginFinder.available` 守卫也只保护该硬编码链接，不保护 Console 主菜单数据；
   - 在 2026-11-16 本地 18090 实装中因主菜单已有「阅间」→ `/reading`，**未应用** `patches/nav-entry.html`（避免产生重复入口）。
3. **补丁引用的主题配置键真实存在**：`settings.yaml` 分组 `style`（`color_scheme`/`primary_color`/`text_color`/`background_color`/`firefly_color_light`/`firefly_color_dark`/`inline_code_color`）与分组 `cursor`（`cursor_style`/`cursor_enabled`）均存在，`patches/layout.html` 中的 `theme.config.style.*`、`theme.config.cursor.*` 取值路径成立。

## 4. 真实浏览器视口与样式隔离实测（PASS，实测对象为本地预览夹具）

**实测对象与其边界（务必按此理解）**：打开的是**本地预览夹具** `ui/.local/reading-preview/index.html`——它与 `src/main/resources/templates/yuejian.html` 渲染出的 DOM 契约一致（`.yuejian-root` 容器 + `[data-yuejian-root]` 挂载点），并模拟 Jyf 的主题变量与既有页面段落；**它不是在 Halo 实例内、也不是经 `patches/layout.html` 渲染出的 Jyf 页面**。因此本节证据支撑的是「插件页面壳与作用域样式在真实浏览器中不溢出、不外泄、随深浅色切换」，**不**等于「Jyf 主题内渲染已验收」（真实 Halo + Jyf 站内实测见下文「本地实例实装记录（2026-11-16）」）。

测量方式：本地 `python3 -m http.server` 提供夹具，`ego-browser`（Chromium）设置视口后读取 `innerWidth`/`scrollWidth` 与根容器盒模型并截屏；原始数据见 `.local/screenshots/measurement-report.json`。

| 视口 | innerWidth | 文档 scrollWidth | 横向溢出 | `.yuejian-root` 盒模型 | 布局特征 | 截屏 |
| --- | --- | --- | --- | --- | --- | --- |
| 375×667（手机） | 375px | 375px | **false** | client 343 / scroll 343 | 单列，右栏下移 | `.local/screenshots/mobile-375.png` |
| 768×1024（平板） | 768px | 768px | **false** | client 736 / scroll 736 | 单列 | `.local/screenshots/tablet-768.png` |
| 1440×900（桌面） | 1440px | 1440px | **false** | client 1000 / scroll 1000 | 双列流体：主区 664px + 右栏 320px | `.local/screenshots/desktop-1440.png` |

- **样式隔离**：主题侧对照元素 `#outside-probe` 的计算样式保持 `fontSize: 15px`、`fontFamily: system-ui, -apple-system, sans-serif`、`letterSpacing: 0.2px`，未被 `.yuejian-root` 内样式改写（三视口实测值一致）。
- **深色模式**：注入 `data-theme="dark"` 与模拟 `prefers-color-scheme: dark` 后，`.yuejian-root` 作用域变量切换为深色后备值（背景 `#16181d` / 文字 `#e8eaed`），截屏 `.local/screenshots/viewport-dark.png`。
- **本次实测发现并修复的真实缺陷**：真实浏览器动态加载产物时报 `ReferenceError: process is not defined`（Vue 的 `process.env.NODE_ENV` 分支未被替换）。修复：`ui/vite.reading.config.ts` 增加 `define: { "process.env.NODE_ENV": JSON.stringify("production") }`；修复后产物由 140.67 kB 降至 **96.48 kB**，产物内 `process.env.NODE_ENV` 残留计数为 0，页面正常挂载。

> 截屏与测量报告的实际位置在**仓库根**的 `.local/screenshots/`（即主工作树根，已被 `.gitignore` 排除）。在 B06 worktree 内的相对路径为 `../../.local/screenshots/`。

## 5. 交付补丁物料清单

1. `theme-adapter/jyf/patches/layout.html`：Jyf 分支 B 最小布局契约模板 → 落地到 Jyf `templates/layout.html`（已于 2026-11-16 实装至本地 18090）；
2. `theme-adapter/jyf/patches/nav-entry.html`：导航「阅读」入口片段（形式 A 对齐 Jyf 真实结构，仅适用 Jyf `.nav-center`）→ 2026-11-16 本地 18090 实装**未应用**（主菜单已有「阅间」→ `/reading`，避免重复入口）；
3. `theme-adapter/jyf/PATCH.md`：判定过程、应用步骤、记录/回滚/升级与验证清单；
4. 离线夹具测量证据：`.local/screenshots/{mobile-375,tablet-768,desktop-1440,viewport-dark}.png` 与 `.local/screenshots/measurement-report.json`（本地，不入库）；
5. 本地 18090 站内实测证据：`Holo/.local/evidence/ui-r1/`（见下节）。

## 本地实例实装记录（2026-11-16）

以下事实均由主会话于 2026-11-16 在本地隔离 Halo 2.26.1 实例（`http://127.0.0.1:18090`）实测取得：

### 1) 安装方式、包哈希与不可比说明
- **安装方式**：本机已无原始 `theme-jyf-main.zip`，本次由本机 Jyf 2.0.10 解压目录合入 `patches/layout.html` 后重打包为 zip 并安装到 18090。
- **文件与目录哈希（SHA-256）**：
  - 源目录哈希：`b436f48298c4e1d7533f6ab7c817f3a9f158f8ce0e39c8705831af04449f045b`
  - 含补丁的暂存目录哈希：`707d75a402b0c44d46ba72c3eb3cc4982bf578ebf9423c827d126badb6a8e6f1`
  - `theme.yaml`：`7b1fd423338cf008f91cf1e98056610322534c9d1cc6cb8eb412562f811f9352`（`version: 2.0.10` / `requires: >=2.22.8`）
  - `templates/layout.html`：`61c9753bcd4d902c9df1d5669523ebdd9a93e00acf7205a8ddd1bf5eb0e12512`
  - 重打包安装 zip（`Holo/.local/evidence/ui-r1/theme-jyf-2.0.10-ui-r1.zip`）：`d04633eabef2fae8cb5761415f2b2eef1d76545bd73c9ea49b6ca8b946d41b5d`
  - **与历史哈希 `02f5dc7a...` 不可比原因**：本机已无历史离线核对时的原始压缩包，且重打包 zip 的归档生成方式与文件时间戳等归档元数据与上游原包不同，因此 `02f5dc7ad251f81ac360e55b901e30255bb146b69180b12254eff1afbd376038` 不可复算，两者无法直接做 zip 级哈希比对。

### 2) Theme API 状态与激活结果
- 安装后 Halo Theme API 返回：
  - `theme-jyf`：`pageLayout.state = SUPPORTED`，`message = 'templates/layout.html declares html(head, content).'`
  - `theme-earth`：`pageLayout.state = MISSING`（未改动）
- 站点仅安装 Earth 与 Jyf 两套主题，当前已激活 `theme-jyf`（最终激活态见 `activated-final.json`）。

### 3) `nav-entry.html` 未应用与边界
- 本次实装**未应用** `theme-adapter/jyf/patches/nav-entry.html`：站点主菜单（Primary Menu）中已通过 Console 配置「阅间」→ `/reading`（共 5 项），若再插入 `nav-entry.html` 会产生重复导航入口。
- 边界确认：`nav-entry.html` 仅适用于 Jyf `.nav-center`，且 `pluginFinder.available('plugin-yuejian')` 守卫只保护该硬编码链接，**不保护** Halo 主菜单中的配置数据。

### 4) Earth 主题真实配置保留实测（`ConfigMap` 受控标记往返）
- **事实边界澄清**：此前保留的 `earth-setting-before.json` 与 `earth-setting-after.json` 为 `Setting` 表单 schema 定义（`spec` 8 个 forms，`metadata.version = 0`），**不等于**主题真实配置值（`ConfigMap`，`theme-earth-configMap`），因此不能仅凭 schema 比对证明实际配置保留。
- **实际 json-config 快照与受控标记往返验证（`Holo/.local/evidence/ui-r1/`）**：
  1. 基线快照 `earth-config-baseline.json`：`layout.post_list_layout = "grid_3"`；
  2. 写入受控标记 `earth-config-marker.json`（将 `layout.post_list_layout` 设为 `"grid_2"`），回读 `earth-config-marker-after.json` 与 Earth 激活态 `earth-config-active-earth.json` 均确认 `"grid_2"`；
  3. 执行 `Earth → Jyf → Earth → Jyf` 往返切换后读取 `earth-config-after-cycle.json`，标记 `layout.post_list_layout = "grid_2"` 完整存活、其余配置键保持一致；
  4. 通过 `PUT`（HTTP 204，空响应体见 `put-resp.json`）恢复基线配置后读取 `earth-config-restored.json`，验证 `restoredEqual = true`（`layout.post_list_layout` 恢复为 `"grid_3"`）；最终激活主题保持 `theme-jyf`（`activated-final.json`）；
  5. 切回 Earth 时，首页顶部导航栏仍包含「阅间」菜单项。

### 5) 浏览器与六页实测（Jyf 激活态，证据目录：`Holo/.local/evidence/ui-r1/`）
- **三视口 `/reading` 稳定态测量（`browser-evidence-viewports.json`）**：
  - **桌面 1440**：`innerWidth = 1440`、`scrollWidth = 1440`（`overflow = false`），`headerCount = 1`、`footerCount = 1`，5 项导航（「首页」「文章」「默认分类」「关于」「阅间」）`visible = true`，`hasErrorText = false`（访客态整页见 `reading-jyf-1440-full.png`，登录态见 `reading-jyf.png`、`reading-jyf-1440.png`）。
  - **手机 375 与平板 768**：稳定态展开菜单截屏与断言（`reading-jyf-375-menu-stable.png`、`reading-jyf-768-menu-stable.png`）实测 `scrollWidth = innerWidth`（`overflow = false`），`headerCount = 1`、`footerCount = 1`，`hasErrorText = false`；展开后 `navClass = "nav-center active"`、`navOpacity = "1"`，全部 5 项导航（含「阅间」）`visible = true` 且 `w > 0, h > 0`（`h = 35`，`w = 38` 或 `77`）。
- **六页实测（逐页区分已填充内容与正常空态）**：
  - **书架**（`tab-shelf-jyf.png`）：显示已同步书目卡片网格；
  - **私人笔记**（`tab-notes-jyf.png`）：显示 3 条笔记列表；
  - **划线与想法**（`tab-annotations-jyf.png`）：显示书目及划线/想法计数列表；
  - **阅读足迹**（`tab-stats-jyf.png`）：页面壳、页头页脚与周期筛选栏正常渲染，数据区处于**正常空态**（「该周期还没有同步数据」/「先在书架页执行「同步书架」，再回来查看。」），本次未观测到已填充统计数据（不作统计数据已验证宣称）；
  - **发现**（`tab-discover-jyf.png`）：显示「为你推荐」书目列表；
  - **书籍详情**（`book-detail-top-jyf.png`、`book-detail-full-jyf.png`、`book-detail-toc-jyf.png`、`book-detail-notes-jyf.png`、`browser-evidence-detail.json`）：显示《三体1》元信息与完整章节目录（`hasToc = true`，TOC 滚动位置 `scrollY = 410`，`scrollHeight = 2543`），私人笔记区可见（`hasPrivateNotes = true`，`scrollY = 1805`）并呈现正常空态提示「当前书籍尚未创建私人笔记。如需记录，请前往 Console 编辑。」／「尚未创建笔记」（`hasEmptyNote = true`）。
- **站点既有页面回归**：首页与文章页均保持 header 1 个、footer 1 个、导航 5 项（含「阅间」）（`home-jyf.png`、`article-jyf.png`）。

### 6) 仍未验证项与已知风险
- **上游升级丢失补丁**：Jyf 主题后续升级后会覆盖自定义 `templates/layout.html`，导致补丁失效。
- **插件禁用后死链风险**：由于 `nav-entry.html` 未应用，「阅间」由主菜单数据驱动，`pluginFinder.available` 守卫不作用于菜单数据；插件禁用或卸载后，导航栏中的「阅间」仍会保留并指向不可用的 `/reading`（构成死链）。
- **站内深色模式未单独实测**：本轮 18090 Jyf 实测未单独切换验证深色模式下的 `/reading` 表现。
- 此前 `BLOCKED` 项中，R1 相关的 Jyf 站内页面渲染与首页/文章页回归已补齐实测，其余未实测项保持 `NOT_RUN`。

## 6. 仍 BLOCKED / 后续待办

| # | 项 | 状态 | 原因 / 实测依据 | 解除条件 / 后续动作 |
| --- | --- | --- | --- | --- |
| 1 | 在安装了 Jyf 的 Halo 实例内渲染插件页面（应用 `patches/layout.html` 后） | `PASS` | 2026-11-16 本地 18090 实测：Theme API `SUPPORTED`；`/reading` 在 1440/768/375 视口均满足 `headerCount=1`、`footerCount=1`、`scrollWidth=innerWidth`、`navOpacity=1`、5 项导航（含「阅间」）`visible=true`、`hasErrorText=false`；5 个 tab 中书架/私人笔记/划线与想法/发现有列表数据，阅读足迹为正常空态（「该周期还没有同步数据」），书籍详情显示完整目录（`hasToc=true`）与私人笔记区空态（`hasPrivateNotes=true`、`hasEmptyNote=true`）（`browser-evidence-viewports.json`、`reading-jyf-375-menu-stable.png`、`reading-jyf-768-menu-stable.png`、`reading-jyf-1440-full.png`、`tab-*-jyf.png`、`book-detail-{top,full,toc,notes}-jyf.png`、`browser-evidence-detail.json`）。注：站内深色模式未单独实测 | — |
| 2 | 插件禁用/卸载后导航入口消失的行为实测 | `NOT_RUN` | 当前 18090 未应用 `patches/nav-entry.html`，「阅间」来自 Console 主菜单配置数据；`pluginFinder.available('plugin-yuejian')` 守卫只保护硬编码链接，不保护菜单数据，插件禁用/卸载后该菜单项不会自动消失而会成死链 | 如需验证硬编码守卫须先独立测试 `nav-entry.html`；当前主菜单数据方案下须在禁用/卸载插件时同步下线菜单项 |
| 3 | 博客首页/文章页视觉回归（原列项含科研页） | `PASS` | 2026-11-16 本地 18090 实测 Jyf 首页与文章页：均保持 header/footer 各 1、导航 5 项含「阅间」（`Holo/.local/evidence/ui-r1/home-jyf.png`、`article-jyf.png`）。注：原列「科研页」未在 18090 实测，不做覆盖宣称 | — |
| 4 | 补丁在上游 Jyf 升级后的重新应用与验证 | `NOT_RUN` | 无升级包；上游升级会覆盖主题内自定义 `templates/layout.html` 导致补丁丢失 | 上游发版后按 `PATCH.md` §1 重新判定并重放补丁 |
| 5 | `/reading` 路由接线 | `PASS` | 已由 `ReadingPageEndpoint.java` 完成 `GET /reading` 接线，并在 18090 完成站内渲染实测 | — |
| 6 | 站内 Jyf 深色模式单独实测 | `NOT_RUN` | 本轮 18090 Jyf 站内实测未单独执行深色模式切换验证 | 后续在 18090 Jyf 激活态补测深色模式下的 `/reading` |
