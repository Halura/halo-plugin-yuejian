# Jyf 主题适配兼容性记录（theme-adapter/jyf）

> 结论先行：**Jyf 侧适配未验证**（本机无真实 Jyf 安装包、模板与定制记录）。
> 已完成的是**插件侧**页面模板与 Halo 2.26.1 布局契约的核对；主题侧结论必须等真实主题到位后重做。
> 本文件区分三档：已验证（附命令/文件行）／未验证（说明缺什么）／不适用。

## 1. 运行环境

| 项 | 值 | 来源 |
| --- | --- | --- |
| Halo | 2.26.1（`plugin.yaml` 要求 `>=2.26.1`） | `src/main/resources/plugin.yaml` |
| 本机运行包 | `.local/halo-2.26.1/downloads/halo-2.26.1.jar`（隔离测试实例） | 本地文件 |
| 模板引擎 | Thymeleaf 3.1.3 + thymeleaf-spring6（Halo `HaloTemplateEngine extends SpringWebFluxTemplateEngine`） | JAR 内 `BOOT-INF/lib/`、`BOOT-INF/classes/run/halo/app/theme/engine/HaloTemplateEngine.class` |
| 模板模式 | HTML（未配置 `spring.thymeleaf.mode`，取 Spring Boot 默认 HTML） | JAR 内 `BOOT-INF/classes/application.yaml` |
| Jyf | **未取得**（版本参数 `2.0.10`；T00 未产出） | `DEVELOPMENT_PLAN.md` §2 F02、§13.2 |

## 2. 已验证：Halo 2.26.1 布局契约（插件页面复用主题布局）

| 结论 | 证据 |
| --- | --- |
| 布局契约模板名 = `layout`／`layout.html`，片段名 `html`，参数 `(head, content)` | `BOOT-INF/classes/run/halo/app/theme/PageLayoutContract.class` 中 `isContractTemplate` 比较 `layout`/`layout.html`；核心兜底模板 `BOOT-INF/classes/templates/layout.html` 上 `th:fragment="html (head, content)"`（本机解包核对） |
| 插件模板请布局时，Halo 会把它解析到**主题**的 `templates/layout.html`；主题不支持该契约时回退到核心兜底模板 | `run/halo/app/theme/engine/PageLayoutTemplateResolver#computeTemplateResource`：仅当调用方是插件模板（`plugin:<name>:<path>`，`PageLayoutContract.isPluginOwnedTemplate`）且请求契约模板名时生效；`themeLayoutSupported == true` 走 `<themePath>/templates/layout.html`，否则走 classpath 前缀 |
| 插件模板的资源路径 = `classpath:/templates/<name>.html`，引用名形如 `plugin:plugin-yuejian:yuejian` | `run/halo/app/theme/TemplateEngineManager#createPluginClassloaderTemplateResolver` 用 Spring Boot 的 `spring.thymeleaf.prefix`/`suffix`（默认 `classpath:/templates/` + `.html`） |
| 主题模板可用 `pluginFinder.available(name)` 判断插件是否可用 | `run/halo/app/theme/finders/impl/PluginFinderImpl`（`@Finder("pluginFinder")`）：`pluginManager.getPlugin(name) != null && PluginState.STARTED == state`，由 `DefaultFinderRegistry` 注册进模板上下文 |
| 片段写法：`th:fragment` 放在 `<th:block>` 上；调用方不要再自带 `<head>` 元素 | 见 §3 的实跑结果（自带 `<head>` 会与 `~{::head}` 选择器同时命中，产出嵌套 `<head>`） |

## 3. 已验证：插件模板 `src/main/resources/templates/yuejian.html`

用 Halo 2.26.1 自带引擎离线渲染核对（探针脚本不入库，仅本地临时目录；变量 `site.title` 由本地 map 提供，
不模拟 Halo 业务行为），渲染输出逐项断言：

| 断言 | 结果 |
| --- | --- |
| 单一 `<head>`／单一 `<body>`（无嵌套） | 通过 |
| 恰好 1 个 `<script>`，src = `/plugins/plugin-yuejian/assets/reading/yuejian-reading.js` | 通过 |
| 恰好 1 个 `<link rel=stylesheet>`，href = `/plugins/plugin-yuejian/assets/reading/yuejian-reading.css` | 通过 |
| `<title>` = `阅读 · <站点名>`；`<h1>阅读</h1>` + 副标题「读过的书，都有回响。」 | 通过 |
| Vue 挂载点 `data-yuejian-root` 位于 `.yuejian-root` 内（挂载不会清掉标题区） | 通过 |
| 无 `iframe`/`frame` 元素；无第二份全站 stylesheet | 通过 |
| 渲染结果不含业务字段名/端点（`entryId`、`publicationId`、`ownerUsername`、`api.yuejian`） | 通过 |
| `noscript` 回退存在 | 通过 |

打包核对（`./gradlew --no-daemon jar`，见 §6 命令）：

```
static/reading/yuejian-reading.css   390 B
static/reading/yuejian-reading.js    130052 B
templates/yuejian.html               3830 B
```

## 4. 未验证（必须等真实环境）

| 事项 | 缺什么 |
| --- | --- |
| Jyf 是否提供 `templates/layout.html` 及签名 | 真实主题包 |
| 套用 Jyf 页头页脚后的实际视觉：页头页脚是否只有一份、宽度/字体是否与 Jyf 一致 | 真实主题 + 浏览器 |
| 375/768/1440px 断点无横向溢出、深浅色跟随 | 属 t3（组件/样式）与 t4（独立验证）范围；无真实主题时不能替代 |
| 导航入口补丁的插入位置与 class 对齐 | T00 未确认 Jyf 导航文件路径 |
| 页面在 `/reading` 的真实渲染 | **当前没有任何路由注册**：插件代码内无 `render(...)`/模板路由（`grep -rn "render(" src/main/java` 无匹配），直接访问 `/reading` 预期 404。接线属 B08（`BRANCH_PLAN.md` B08 工作范围第 1 条「六个页面的数据连接与路由」） |
| 静态资源缓存头与升级后失效 | 阅读前端产物文件名不含内容 hash（`vite.reading.config.ts` 固定 `yuejian-reading.js`），缓存策略依赖插件资源响应；未在 B06 验证 |
| `<title>` 与主题布局自身 `<title>` 是否重复 | 真实主题；若重复，去掉插件模板 head 片段里的 `<title>`（本文件模板已注释说明位置） |

## 5. 样式隔离与主题变量（约束，非验证结论）

- 插件样式作用域根 = `.yuejian-root`；不新增全站 CSS，不做 `body`/`button`/`h1` 级 reset
  （`DEVELOPMENT_PLAN.md` §3.3）。
- 颜色继承 Jyf 变量并给出作用域内后备值：`--bg-color`、`--text-color`、`--text-secondary`、
  `--link-color`、`--border-color`（实现见 `ui/src/reading/reading.css`）。
- 深浅色跟随依赖主题变量；无主题时由 `prefers-color-scheme` 后备。**实际跟随效果未验证**。

## 6. 本次核对执行过的命令（工作目录 `.worktrees/b06-t08-theme-ui/Holo`）

```bash
# 1) 契约证据：从本机 Halo 运行包解包核心布局模板与关键类
unzip -o -q .local/halo-2.26.1/downloads/halo-2.26.1.jar \
  "BOOT-INF/classes/templates/layout.html" \
  "BOOT-INF/classes/run/halo/app/theme/PageLayoutContract.class" \
  "BOOT-INF/classes/run/halo/app/theme/engine/PageLayoutTemplateResolver.class"
grep -o 'th:fragment="[^"]*"'  # 于解包出的 layout.html：th:fragment="html (head, content)"

# 2) 打包核对
source scripts/local-env.sh && ./gradlew --no-daemon jar
unzip -l build/libs/plugin-yuejian-1.0.0-alpha.1.jar | grep -E "templates/yuejian.html|static/reading"

# 3) 离线渲染核对（Halo 引擎 + 核心 layout.html + 本地 site 变量）
#    探针位于 .local/theme-layout-probe/（被 .gitignore 排除，不入库，可重复执行）
./.local/theme-layout-probe/run.sh
#    产物：.local/theme-layout-probe/work/rendered.html，并逐项输出 §3 表格的 PASS/FAIL
```

## 7. 已知未决 / 待决

1. Jyf 布局契约分支判定（A 直接复用 / B 补最小 `layout.html` / C 主题侧覆盖模板）——见 `PATCH.md` §1。
2. 导航入口插入点与 Jyf 导航实现形态（模板列表 vs 前端 JS + 菜单设置）——决定 §2 的 `pluginFinder` 守卫能否直接使用。
3. `/reading` 路由接线（B08）与随后的一次真实渲染核对。
4. 静态资源文件名无内容 hash 的缓存影响。
