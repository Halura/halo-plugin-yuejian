# 阅间（Yuejian）已知限制账本（Known Limitations）

> 状态：**现行**；最后更新：2026-11-04。
> 本文件记录经用户明确裁定、以**已知限制（KNOWN LIMITATION）**收口且不再投入修改的技术事项。
> 维护原则：依据 `BACKLOG_EXECUTION_PLAN.md` §5 及技术决策 `DECISIONS.md` D3 原则。完整原始调查日志、自动化脚本与高分辨率截图存放于本地证据目录 `.local/evidence/backlog-closeout/`（该目录已配置 `.gitignore` 排除，不随版本库推送）；因此必须在仓库现役文档区完整归档可追溯的结论事实与技术凭证。

---

## 限制清单索引

| 编号 | 来源待办 / 任务 | 事项简述 | 判定状态 | 决议日期 |
|---|---|---|---|---|
| **KL-001** | BACKLOG P2-5 / 任务 BL-06 / 风险 R-1 | Console 私人笔记宿主富文本编辑器气泡菜单出现「高亮」「字体颜色」死按钮 | **已关闭（KNOWN LIMITATION，不再投入）** | 2026-11-04 |

---

## KL-001：Console 宿主编辑器气泡菜单「高亮 / 字体颜色」死按钮

### 1. 事项概述与当前状态
- **来源与原编号**：BACKLOG P2-5、收尾执行计划任务 BL-06、原风险评估 R-1。
- **当前状态**：**已关闭（CLOSED - KNOWN LIMITATION，不再追加技术投入）**。
- **一句话决议**：宿主气泡菜单中的「高亮」和「字体颜色」按钮系硬编码在 Halo 宿主 `ExtensionText` 默认组件数组中，官方未提供按项过滤 API；阅间坚持零信任安全白名单与非侵入性原则，经用户明确批准按 D3 准则以已知限制收口，**不改宿主源码、不 patch `node_modules`、不用无官方依据的 CSS 硬隐藏、不放宽 `HtmlSafety` 白名单、不开启对应扩展**。

---

### 2. 五项核心事实记录（依据 D3 归档规范）

#### ① 实际调查过的官方配置、API 与扩展点
针对 Halo 2.26.1 宿主（JAR 包 `halo-2.26.1.jar`，130,622,311 字节，SHA-256 为 `7a1d6ea0800e8940672aab99a7328b7bd9520e297677169594328004a41991bc`）及 Console 编辑器 bundle（`BOOT-INF/classes/ui/ui-assets/editor/editor.b32c22f8.js`，1,452,825 字节）进行了彻底排查：
1. **官方扩展点规范**：查阅官方文档 `developer-guide/plugin/extension-points/ui/default-editor-extension-create`，官方 `ExtensionOptions` 提供 5 个扩展钩子（`getToolbarItems`、`getCommandMenuItems`、`getBubbleMenu`、`getToolboxItems`、`getDraggableMenuItems`）。其中仅 `getDraggableMenuItems` 支持 `extendsKey` 机制（可按 key 覆盖已有项的 `visible/disabled/action`）；而 `getBubbleMenu` 仅能返回整份 `NodeBubbleMenuType`，**官方未提供针对气泡菜单单项过滤的配置项或函数**。
2. **`ExtensionsKit` 选项分析**：bundle 内 `ExtensionsKit`（`halo-extensions-kit`）在初始化时按选项遍历。逐项扫描共枚举出 **54 个选项键**（`align`, `audio`, `blockquote`, `bold`, `bulletList`, `code`, `codeBlock`, `color`, `columns`, `details`, `dropcursor`, `figure`, `floatingMenu`, `fontFamily`, `fontSize`, `formatBrush`, `fullscreen`, `gallery`, `gapcursor`, `hardBreak`, `heading`, `highlight`, `history`, `horizontalRule`, `iframe`, `image`, `indent`, `italic`, `keymap`, `lineHeight`, `link`, `listItem`, `orderedList`, `paragraph`, `placeholder`, `preview`, `record`, `selection`, `strike`, `subscript`, `superscript`, `table`, `taskList`, `text`, `textAlign`, `textBubbleMenu`, `textStyle`, `trailingNode`, `underline`, `undoRedo`, `upload`, `video` 等）。其中菜单相关仅 `commandsMenu`（Slash 菜单）、`paragraph`、`text`，**完全不存在“隐藏/过滤某个气泡菜单项”的官方配置键**。
3. **`ExtensionText` 内部实现**：导出对象 `ExtensionText` 的 `addOptions()` 包含 `getBubbleMenu()` 实现，其 `items` 数组硬编码包含了 `{ priority: 70, component: Y2, title: '高亮' }` 与 `{ priority: 80, component: W2, title: '字体颜色' }`。内部渲染组件 `Y2` 与 `W2` 均属于 bundle 私有闭包变量，**宿主未对外导出**。
4. **`RichTextEditor` 顶层组件**：导出组件 `RichTextEditor` 的 props 仅包含 `editor`（必须）、`contentStyles`、`locale`，**没有暴露任何菜单配置或过滤相关的 props**。
5. **气泡菜单 Key 与扩展句柄**：宿主对外导出的常量仅包含 `AUDIO_BUBBLE_MENU_KEY`、`CODE_BLOCK_BUBBLE_MENU_KEY`、`COLUMNS_BUBBLE_MENU_KEY`、`DETAILS_BUBBLE_MENU_KEY`、`GALLERY_BUBBLE_MENU_KEY`、`IFRAME_BUBBLE_MENU_KEY`、`IMAGE_BUBBLE_MENU_KEY` 等，**未导出 `TEXT_BUBBLE_MENU_KEY`**；文本气泡菜单所使用的内部插件 Key 在 bundle 编译后仅为私有局部变量 `s4`，外部插件无法获取句柄进行定向覆盖。

#### ② 为何无法安全隐藏
1. **来源解耦缺失**：气泡菜单中的「高亮」与「字体颜色」两项由宿主 `ExtensionText` 默认生成的 items 引入，与阅间是否关闭 `highlight` / `color` / `textStyle` 扩展无联动机制。
2. **无法非侵入式替换**：由于官方缺少单项过滤 API，若要拦截必须重写整份 `getBubbleMenu()` 并重构全部 `items`。但这要求引入私有未导出组件（`Y2`、`W2` 等）并硬编码优先级逻辑，属于对宿主私有实现的侵入式 patch；一旦 Halo 小版本升级内部变量结构，该实现将立即失效甚至引发编辑器崩溃。
3. **缺少定向 Key**：文本气泡菜单无导出的 `TEXT_BUBBLE_MENU_KEY`，无法通过官方 `addExtensions` 扩展链定向隐藏。
4. **CSS 硬隐藏具有强脆弱性且违反规范**：通过无官方依据的 DOM/CSS 选择器（如 `.bubble-menu button:nth-child(...)`）强行隐藏，极易因宿主版本升级或语言环境变化导致错位，且容易全局污染影响 Halo 系统自带的文章富文本编辑器；技术决策 D3 明确禁止此类暴力隐藏做法。

#### ③ 当前实际用户影响
- **表现范围**：仅在 Console 端私人笔记编辑器中**选中文本唤出浮动气泡菜单（`.bubble-menu`）时**，可见「高亮」和「字体颜色」两个图标；
- **点击表现**：用户点击这两个按钮后，正文无任何反应，不会触发样式应用，也不会报错；经实测 ProseMirror 容器内 `innerHTML` 保持完全一致（见证据 `logs/25-dead-button-click.log`）；
- **正常功能完好**：顶部工具栏中**不存在**这两个按钮；富文本编辑器的加粗、斜体、下划线、删除线、行内代码、上角标、下角标、撤销/重做等核心功能均完全正常可用；
- **数据安全保障**：用户输入的文字与结构完整保存在内存，未保存状态提示正常工作，不会产生垃圾 HTML 标签，不会丢稿；
- **影响定性**：属于局部 UI 交互发现性层面的已知冗余，**不存在任何数据丢失、破坏、越权或系统安全风险**。

#### ④ 净化仍正常工作的证据（零信任白名单依然稳固）
阅间坚持严密的服务端 HTML 净化安全基线，无论前端如何操作，非法富文本均被坚决过滤：
1. **静态规则白名单**：后端 `HtmlSafety.buildSafelist()` 明确限定标签集，**标签白名单中绝不包含 `mark` 标签**；属性白名单严格限制为 `a[href,title]`、`th/td[colspan,rowspan,align]`、`ol[start,type]`、`code[class]`，**全局彻底禁止 `style` 属性**。
2. **保存往返真实过滤实测**：
   - 测试条目：合成条目 `bl06-sanity`（取证完毕后已即时彻底清理并对账，见 `logs/27-cleanup-and-verify.log`）。
   - 提交污染载荷：
     ```html
     <p>普通段落<b>粗体</b><mark>高亮内容</mark></p>
     <p style="color:red">带 style 的段落</p>
     <p onclick="alert(1)">带事件属性的段落</p>
     <p><a href="javascript:alert(1)">坏链接</a> 与 <a href="https://ok.example/x">好链接</a></p>
     <img src="x" onerror="alert(1)">
     ```
   - 落库后读回结果（见 `logs/26-sanitize-roundtrip.log`）：
     ```html
     <p>普通段落<b>粗体</b>高亮内容</p>
     <p>带 style 的段落</p>
     <p>带事件属性的段落</p>
     <p><a rel="nofollow noopener">坏链接</a> 与 <a href="https://ok.example/x" rel="nofollow noopener">好链接</a></p>
     ```
   - 验证结论：`<mark>` 标签、`style` 属性、`onerror` / `onclick` 事件属性、`javascript:` 伪协议、`<img>` 标签**全部被后端自动剥离清除**；合法粗体 `<b>` 与有效外链完好保留，外链自动补齐 `rel="nofollow noopener"`。
3. **自动化测试套件全绿**：
   - 后端 `HtmlSafetyTest` 与 `MarkdownSafetyTest` 共 **20 个安全测试用例 100% 通过**（覆盖 script、onerror、onclick、javascript:、data:text/html、style=、svg、math、iframe、form、img 标签及属性过滤），见 `logs/28-backend-sanitize-tests.log`。

#### ⑤ 将来 Halo 提供正式能力后的建议处理方式
若未来 Halo 升级版本为富文本气泡菜单引入规范的扩展或过滤能力：
1. **场景 A（宿主提供 `extendsKey` 或单项隐藏能力）**：
   - 若 Halo 在气泡菜单中支持 `extendsKey` 覆盖 `visible: () => false`，或允许按 key 移除特定菜单项：
   - 仅需在 `ui/src/console/private-note-editor-logic.ts` 的 `buildExtensionsKitOptions()` 中针对 `text` 配置项注入过滤函数（剔除 priority 70 与 80 项，其余原样转调宿主父实现）；
   - 并在 `ui/tests/console-note-editor.test.ts` 中补充针对气泡菜单剔除项的确定性断言。
2. **场景 B（宿主导出 `TEXT_BUBBLE_MENU_KEY` 与官方过滤 Hook）**：
   - 通过官方注册接口注销对应项即可。
3. **演进底线约定**：
   - 在上述改造中，**必须始终保持 `BANNED_RICHTEXT_EXTENSIONS` 对 `highlight`、`color`、`textStyle` 等扩展的禁用**；
   - **绝对不得放宽后端的 `HtmlSafety` 白名单**（除非未来产品正式规划支持文字颜色与高亮存储，并配套完善服务端标签净化规则）。

---

### 3. 关闭边界与“五不”底线承诺

根据用户批准意见，本限制已永久关闭，后续开发与维护人员必须严格遵循下列原则：
1. **不修改宿主源码**：不得向 Halo 仓库注入私有变通逻辑；
2. **不 patch `node_modules`**：不得通过本地包覆写或 npm postinstall 劫持宿主包；
3. **不用无官方依据的 CSS 硬隐藏**：不得通过脆弱选择器隐藏气泡菜单内部按钮；
4. **不放宽 HTML 安全过滤**：零信任白名单必须长期生效；
5. **`<mark>` / `style` / 事件属性 / `javascript:` 必须继续被严格净化**；
6. **不再开启调查或提出侵入方案**：不得重新就此项立项或更改 `ui/src/console` 业务逻辑代码。

---

### 4. 原始取证凭证与可追溯路径索引

所有真实调查与实测凭证存放于 `.local/evidence/backlog-closeout/BL-06/` 目录：

| 凭证文件 | 证明内容与检验结论 |
|---|---|
| `BL-06-report.md` | BL-06 完整调查与判定报告全文（判定结论：KNOWN LIMITATION） |
| `logs/10-jar-scan-extensionskit.log` | 在 `halo-2.26.1.jar` 中定位 ExtensionsKit 源码与选项的扫描凭证 |
| `logs/30-investigation-facts.log` | 宿主 jar SHA-256、54 个选项键枚举、items priority 70/80 及导出 KEY 原始日志 |
| `logs/20-pre-state.log` | 期初隔离实例安装包校验（SHA `c5feac57...`）与 H2 数据库备份凭证 |
| `logs/22-bubble-menu-probe.log` ~ `24-toolbar-label-dump.log` | 真实页面气泡菜单 DOM 探查日志（证实存在高亮与字体颜色按钮） |
| `logs/25-dead-button-click.log` | 真实点击两死按钮后 ProseMirror innerHTML 保持不变的逐次比对日志 |
| `logs/26-sanitize-roundtrip.log` | 合成脏数据保存往返取证日志（证实 mark/style/on*/javascript:/img 彻底被净化） |
| `logs/27-cleanup-and-verify.log` | 合成数据即时删除、7 个实体模型条数归位（73/116/3/6/1/16/1）及笔记指纹一致核对 |
| `logs/28-backend-sanitize-tests.log` | 后端 `HtmlSafetyTest` 与 `MarkdownSafetyTest` 共 20 用例全绿测试日志 |
| `logs/31-log-check.log` | 服务端运行日志审查（0 ERROR / 0 Exception） |
| `screenshots/20-bubble-menu-final.png` | 气泡菜单高亮与字体颜色死按钮实测高分辨率截图 |
| `screenshots/13-after-click-highlight.png` | 点击「高亮」按钮后文本未变截图 |
| `screenshots/14-after-click-color.png` | 点击「字体颜色」按钮后文本未变截图 |
| `screenshots/21-console-editor-full.png` | 私人笔记 Console 完整编辑器界面截图 |
| `tools/probe-bubble-menu.mjs` | 用于气泡菜单 DOM 探查的受控自动化脚本 |
| `tools/probe-dead-buttons.mjs` | 用于点击验证与 innerHTML 采集的比对脚本 |
