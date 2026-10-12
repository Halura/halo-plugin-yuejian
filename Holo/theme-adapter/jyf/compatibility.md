# Jyf 主题适配兼容性记录（theme-adapter/jyf）

> 结论：**Jyf 2.0.10 真实包已解包核对，布局契约命中分支 B，最小补丁已就绪**；
> **真实 Chromium 浏览器对 B06 构建产物完成 375/768/1440 三视口与深色模式实测，无横向溢出、样式零外泄**。
> 仍 **未做**：在安装了 Jyf 的 Halo 实例内渲染插件页面（无可用站点）、插件禁用/卸载行为实测、既有页面视觉回归。
> 证据分档沿用 §4/§6：`PASS` = 本次实际执行；`BLOCKED` = 缺条件无法执行。

## 1. 运行环境与物料信息

| 项 | 值 | 来源 / 证据 |
| --- | --- | --- |
| Halo | 2.26.1（`plugin.yaml` 要求 `>=2.26.1`） | `src/main/resources/plugin.yaml` |
| 本机运行包 | `.local/halo-2.26.1/downloads/halo-2.26.1.jar` | 本地文件 |
| 模板引擎 | Thymeleaf 3.1.3 + thymeleaf-spring6 | Halo `HaloTemplateEngine` |
| Jyf 主题包 | `theme-jyf-main.zip`（版本 `2.0.10`，要求 Halo `>=2.22.8`，SHA-256 `02f5dc7ad251f81ac360e55b901e30255bb146b69180b12254eff1afbd376038`） | 解包核对；`theme.yaml` 版本行 |
| 浏览器实测环境 | ego-browser（Chromium 内核）驱动真实视口测量与截屏 | `.local/screenshots/measurement-report.json` |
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
2. **导航入口结构与插入点**：
   - `templates/modules/header.html` 的导航容器为 `<div class="nav-center" th:with="menu = ${menuFinder.getPrimary()}">`，普通菜单项直接是 `<a class="nav-link" ...>`（无 `<ul>/<li>` 包裹）；
   - `patches/nav-entry.html` 的推荐片段（形式 A）已按该结构对齐，并带 `pluginFinder.available('plugin-yuejian')` 守卫。
3. **补丁引用的主题配置键真实存在**：`settings.yaml` 分组 `style`（`color_scheme`/`primary_color`/`text_color`/`background_color`/`firefly_color_light`/`firefly_color_dark`/`inline_code_color`）与分组 `cursor`（`cursor_style`/`cursor_enabled`）均存在，`patches/layout.html` 中的 `theme.config.style.*`、`theme.config.cursor.*` 取值路径成立。

## 4. 真实浏览器视口与样式隔离实测（PASS，实测对象为本地预览夹具）

**实测对象与其边界（务必按此理解）**：打开的是**本地预览夹具** `ui/.local/reading-preview/index.html`——它与 `src/main/resources/templates/yuejian.html` 渲染出的 DOM 契约一致（`.yuejian-root` 容器 + `[data-yuejian-root]` 挂载点），并模拟 Jyf 的主题变量与既有页面段落；**它不是在 Halo 实例内、也不是经 `patches/layout.html` 渲染出的 Jyf 页面**。因此本节证据支撑的是「插件页面壳与作用域样式在真实浏览器中不溢出、不外泄、随深浅色切换」，**不**等于「Jyf 主题内渲染已验收」。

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

1. `theme-adapter/jyf/patches/layout.html`：Jyf 分支 B 最小布局契约模板 → 落地到 Jyf `templates/layout.html`；
2. `theme-adapter/jyf/patches/nav-entry.html`：导航「阅读」入口片段（形式 A 对齐 Jyf 真实结构）→ 落地到 Jyf `templates/modules/header.html` 的 `.nav-center` 内；
3. `theme-adapter/jyf/PATCH.md`：判定过程、应用步骤、记录/回滚/升级与待验证清单；
4. 实测证据：`.local/screenshots/{mobile-375,tablet-768,desktop-1440,viewport-dark}.png` 与 `.local/screenshots/measurement-report.json`（本地，不入库）。

## 6. 仍 BLOCKED / 后续待办

| # | 项 | 状态 | 原因 | 解除条件 |
| --- | --- | --- | --- | --- |
| 1 | 在安装了 Jyf 的 Halo 实例内渲染插件页面（应用 `patches/layout.html` 后） | `BLOCKED` | 无可用站点；隔离实例中未安装真实 Jyf 主题；`/reading` 路由属 B08 | 有可用实例后安装主题并接线，复测页头页脚各一份 |
| 2 | 插件禁用/卸载后导航入口消失的行为实测 | `BLOCKED` | 需要运行中的 Halo + 已应用导航补丁的主题 | 同上；当前仅有机制级证据（§2） |
| 3 | 博客首页/科研页/文章页的视觉回归（字体与宽度不变） | `BLOCKED` | 无真实 Jyf 站点可对比 | 同上 |
| 4 | 补丁在上游 Jyf 升级后的重新应用与验证 | `NOT_RUN` | 无升级包 | 上游发版后按 `PATCH.md` §1 重新判定 |
| 5 | `/reading` 路由接线 | `BLOCKED`（属 B08） | 插件内无模板路由；B06 范围内不改 `endpoint/` | B08 完成接线 |
