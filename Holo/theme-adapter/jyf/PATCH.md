# Jyf 主题最小适配补丁清单（theme-adapter/jyf）

> 状态：**未实施 / BLOCKED**。
> 原因：本机没有真实 Jyf 安装包、模板源码与定制记录（T00 未产出，见 `DEVELOPMENT_PLAN.md` §2 F02、§13.2）。
> 因此本文件是**待执行的修改清单**，不是「已适配」的证据；任何报告都不得声称已在真实 Jyf 上验证。
> 判定依据（Halo 2.26.1 布局契约与模板解析行为）已在 `compatibility.md` 中逐条记录并注明出处。

## 0. 适用对象与前置

- 目标主题：Jyf（前序公开页面资源路径 `theme-jyf`，版本参数 `2.0.10`；准确安装包与本地改动尚未取得）。
- 取得材料后先登记：主题版本号、安装包 SHA-256、已有定制项、导出的主题设置（`settings.yaml` + `theme.yaml` 内的 config 值）。
- 全部改动只做**最小差异**，落到本目录 `patches/`，文件内不得出现未脱敏配置、账号或密钥。

## 1. 第一步：判定布局契约分支（`DEVELOPMENT_PLAN.md` §3.4 决策顺序）

在真实模板目录下执行（把 `<jyf>` 换成实际主题根目录）：

```bash
# 是否提供 Halo 页面布局契约：templates/layout.html 内含 th:fragment="html (head, content)"
grep -rn 'th:fragment="html' <jyf>/templates/layout.html || echo "NO LAYOUT CONTRACT"
# 导航与页头页脚片段位置（Jyf 具体路径以实际模板为准）
grep -rln 'menu\|nav' <jyf>/templates | head
```

判定结果与对应动作：

| 情况 | 判定 | 动作 |
| --- | --- | --- |
| A | `templates/layout.html` 存在且签名符合 `html (head, content)` | **不改主题**。插件模板 `src/main/resources/templates/yuejian.html` 已按契约请求该布局，页头页脚由 Jyf 提供一份。只需做第 2 步（导航入口）。 |
| B | 无 `layout.html`，但主题有可复用的公共片段（页头/页脚/导航各一份） | 在 Jyf 中**新增**最小 `templates/layout.html`，只组合既有片段，不复制整套主题：`<html th:fragment="html (head, content)">`，`<head>` 内放 `<th:block th:replace="${head}" />`，`<body>` 内放 `<th:block th:replace="${content}" />`，并各把主题原有页头/页脚片段 `th:replace` 各一次。差异落 `patches/layout-adapter.html`。 |
| C | 主题已有同名模板/签名冲突，不适合引入 `layout.html` | 在 Jyf 中新增主题侧 `templates/yuejian.html` **覆盖插件模板**，直接复用 Jyf 内部片段，不重构旧模板。骨架见 §3。 |

分支 B/C 只允许新增文件或在既有文件中做最小插入；禁止为对齐契约而重写主题全部模板。

## 2. 第二步：导航入口（插件关闭时必须消失）

要求（`DEVELOPMENT_PLAN.md` §3.4 第 6 条）：导航为「首页 / 科研 / 阅读 / 关于」，入口须检查插件处于 STARTED 状态，禁用/卸载后隐藏，不留死链。

机制（已在 Halo 2.26.1 本机 JAR 中核对，见 `compatibility.md` §2）：
Halo 向**主题模板**注入 finder 变量 `pluginFinder`，`pluginFinder.available('plugin-yuejian')` 等价于
「pf4j 插件存在 且 状态 == STARTED」。这是 Halo 自带的判定，不需要我们自建接口。

把 `patches/nav-entry.html` 的片段插入 Jyf 导航列表的**同一层级**（`<li>`/`<a>` 结构对齐相邻项），
按目标主题既有 class 名补齐样式挂钩，不新增全站 CSS。

插入位置与 class 名待 T00 确认（`DEVELOPMENT_PLAN.md` §3.4 第 6 条：具体导航文件路径由 T00 检查确认）。
若 Jyf 的导航由主题前端 JS 从菜单设置渲染（本机 `theme-earth` 即此形态：`templates/` 内没有导航列表），
则模板片段方案不成立，**必须先上报队长**再决定替代方案（例如主题设置中不加入口、改由阅读页内部提供入口）。
不得为了「看起来能用」而写入一个不受插件状态保护的静态链接。

## 3. 分支 C 的主题侧覆盖骨架（仅在判定为 C 时使用）

以下骨架**必须**用 Jyf 真实片段名替换 `<!-- Jyf 片段名 -->` 后才能应用；未替换前不得提交为补丁成品：

```html
<!DOCTYPE html>
<html lang="zh-CN" xmlns:th="https://www.thymeleaf.org">
  <head>
    <th:block th:replace="~{ <!-- Jyf head 片段 --> }"></th:block>
    <title th:text="${#strings.isEmpty(site.title)} ? '阅读' : |阅读 · ${site.title}|">阅读</title>
    <link rel="stylesheet" th:href="@{/plugins/plugin-yuejian/assets/reading/yuejian-reading.css}" />
    <script type="module" th:src="@{/plugins/plugin-yuejian/assets/reading/yuejian-reading.js}"></script>
  </head>
  <body>
    <th:block th:replace="~{ <!-- Jyf 页头片段（含导航，此处插入 nav-entry 片段） --> }"></th:block>
    <main class="yuejian-root">
      <header class="yuejian-page__header">
        <h1 class="yuejian-page__title">阅读</h1>
        <p class="yuejian-page__subtitle">读过的书，都有回响。</p>
      </header>
      <div class="yuejian-page__app" data-yuejian-root>
        <p class="yuejian-page__loading">正在加载阅读栏目…</p>
      </div>
      <noscript>
        <p class="yuejian-page__fallback">阅读栏目需要启用 JavaScript 才能使用。</p>
      </noscript>
    </main>
    <th:block th:replace="~{ <!-- Jyf 页脚片段 --> }"></th:block>
  </body>
</html>
```

## 4. 明确禁止

- 不使用 iframe，不把 `references/preview/index.html` 原型单文件贴进文章或页面。
- 不加载第二套全站 CSS，不做 `body`/`button`/`h1` 等级别的全站 reset（插件样式只允许限定在 `.yuejian-root` 下）。
- 不把管理者（Console）内容渲染进公共 HTML；页头页脚各一份，不重复站点 Logo 与固定左侧菜单。
- 不把原型中的示例书籍、封面、统计、划线等演示数据带入模板或补丁。

## 5. 记录、回滚与升级

- 每个补丁在 `patches/` 单独成文件，并在本文件登记：目标主题版本、改动文件、改动前 SHA-256。
- 保留应用补丁前的原主题 ZIP 与设置导出；回滚 = 还原 ZIP + 设置，不动数据库。
- 上游 Jyf 升级后补丁**不会自动保留**，必须重新判定（回到 §1）并重新验证。

## 6. 待确认项（未决，不擅自裁定）

1. Jyf 是否提供 `templates/layout.html` 及签名（决定分支 A/B/C）——需真实主题。
2. Jyf 导航文件的真实路径与既有 class 名（决定 nav-entry 片段插入点）。
3. 主题 `<title>` 与插件模板 `<head>` 片段的组合方式（是否会出现重复 `<title>`）。
4. 若 Jyf 导航由前端 JS + 菜单设置渲染，插件状态守卫的替代方案。
