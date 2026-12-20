# DECISIONS — 阅间项目技术决策记录

> 只记录**已经真实确定**的项目级决策（来自 `DEVELOPMENT_PLAN.md`、`Holo/docs/decisions.md`、`versions.md`、`data-model.md`、`weread-contract.md`、`runbook.md` 与实际代码）。
>
> 规则：
> - **当前 Agent 团队的配置与执行方式不属于项目级技术决策**，另见 `TEAM_CURRENT.md` / `TEAM_ISSUES.md`。
> - 过去决策若相互冲突，明确标注，不隐藏。
> - `已废弃` 的决策保留在档，避免后来者重新提出被否决的方案。

状态口径：`已确定`（有代码或实测支撑） / `待确认`（计划有、代码未落地或未经独立验证） / `已废弃`（被明确否决或取代）

---

## A. 工程与运行环境

### DEC-001：工程落位与 Git 结构

- **状态**：已确定
- **背景**：用户提供了 `DEVELOPMENT_PLAN.md`（1117 行）+ `references/` 计划资料包，且指要求新工程放在当前工作目录 `Holo/` 下并保留资料包。
- **决策**：外层 `REPO_ROOT/` 保留为资料包并复用其 Git 仓库（首个提交 `a5b32aa`）；**工程本体**在 `Holo/Holo/`，不再二次 `git init`。
- **原因**：单一仓库便于资料与代码一起归档；避免嵌套仓库导致的历史分裂。
- **影响**：所有工程路径均以 `Holo/Holo/` 为根；文档里的 `Holo/docs/...` 指工程内文档。
- **禁止重新讨论的条件**：资料包仍作为只读事实源、且用户未要求拆分仓库。
- **可以重新评估的条件**：需要独立发版/独立 CI，或资料包需要移出。

### DEC-002：本地基线与生产基线分离记录

- **状态**：已确定
- **背景**：无服务器资料、无真实账号凭据、无 Jyf 安装包。
- **决策**：本地基线与生产基线**分开下结论**；生产相关项逐条记为 `BLOCKED`（外部缺口 G01—G11 见 `Holo/docs/baseline.md` §5）。本地自检通过不等于兼容门禁通过。
- **原因**：防止把"本机能跑"当成"生产可用"。
- **影响**：`docs/progress.md` 使用 `PASS / FAIL / BLOCKED / NOT_RUN` 四态，模拟结果永不替代真实结果。
- **禁止重新讨论的条件**：缺口未补齐前，任何生产结论必须标 `BLOCKED`。
- **可以重新评估的条件**：拿到服务器只读信息、真实账号或 Jyf 包之后。

### DEC-003：隔离运行环境与不使用 Docker

- **状态**：已确定
- **背景**：用户原话「沿用 JRE/JAR 开发方式，不引入 Docker」；且不得触碰生产博客、`halo.service`、Cloudflare Tunnel。
- **决策**：本地测试使用**独立 loopback 实例**（`127.0.0.1:18090`，`18091` 备选）+ **独立 H2 文件库** + 独立 work 目录（`.local/halo-2.26.1/work`），**不复用**任何现有服务/数据库；启动脚本 `assert_env_isolated()` fail-closed 拒绝继承的危险环境变量与 JVM 注入，并用 `-D` 钉死监听/工作目录/配置位置/H2 URL/日志。
- **原因**：Spring 属性优先级「命令行 > 系统属性 > 环境变量 > 配置文件」会让父环境覆盖隔离 YAML（这正是 T01 初审 FAIL 的 F01 根因）。
- **影响**：任何"已验收"结论都必须在**真实启动实例**上复跑脚本；实例当前未运行时结论无效。
- **禁止重新讨论的条件**：用户未解除 Docker 禁令。
- **可以重新评估的条件**：T10/T12 需要真实备份/恢复演练时（但生产仍不得演练破坏性卸载）。

### DEC-004：JDK 21 的隔离获取，不改系统工具

- **状态**：已确定
- **背景**：本机仅有注册的 Java 26，不代表目标 Java 21。
- **决策**：**不安装/不升级系统工具**，在工程隔离目录 `.local/tools/jdk21` 内准备 Temurin 21.0.12.1+1 LTS；`scripts/local-env.sh` 统一重定向 `HOME`/`XDG_*`/`GRADLE_USER_HOME` 到工程内目录并导出 `JAVA_HOME`。
- **原因**：真实 `HOME` 在沙箱内不可写（Gradle 报 "Could not initialize native services"、`pnpm dlx` EPERM），且不应污染用户全局环境。
- **影响**：**执行任何 Gradle/pnpm 命令前必须先 `source scripts/local-env.sh`**。
- **禁止重新讨论的条件**：沙箱仍限制写真实 `HOME`。
- **可以重新评估的条件**：换到可写 `HOME` 的宿主机且用户同意使用系统 JDK21。

### DEC-005：Halo 版本兼容口径

- **状态**：已确定（口径本身确定；更大版本范围待测）
- **背景**：`run.halo.tools.platform:plugin` 的 API/BOM `2.26.1` POM 曾返回 4xx，最终使用 `2.26.0` 编译。
- **决策**：**编译依赖 2.26.0 + 运行官方 Halo 2.26.1 JAR** 是实测通过组合；插件清单声明 `requires: ">=2.26.1"`。
- **原因**：既满足运行版本要求，又避开不可解析的 POM。
- **影响**：这是**实测组合，不是官方支持矩阵**；Halo 2.26.2+ 必须重测。
- **禁止重新讨论的条件**：除非能解析到 2.26.1 的 platform POM。
- **可以重新评估的条件**：Halo 2.26.2+ 或 platform POM 可用时。

---

## B. 数据与一致性

### DEC-006：用 Halo 自定义模型（CR）持久化，不引入外部数据库

- **状态**：已确定
- **背景**：插件运行在 Halo 内部，Halo 已有 ConfigMap/CR 存储与扩展机制。
- **决策**：七个模型（`YuejianEntry`/`YuejianPrivateNote`/`YuejianAnnotation`/`YuejianReadingStats`/`YuejianPublication`/`YuejianSyncRun`/`YuejianState`）走 Halo 的 `SchemeManager` 注册；API group/version = `yuejian.tuchuan.xyz/v1alpha1`。
- **原因**：随 Halo 备份/恢复体系走，不额外运维数据库。
- **影响**：`Holo/src/main/java/xyz/tuchuan/yuejian/model/ModelSchemes.java` 是模型注册唯一入口；`YuejianPlugin.start()/stop()` 注册/注销；**注销 ≠ 删除数据**。
- **禁止重新讨论的条件**：Halo 仍提供 CR 存储。
- **可以重新评估的条件**：数据量或查询性能成为瓶颈（当前未验证索引驱动的真实查询性能）。

### DEC-007：稳定 ID 由 sha256 派生，一律不可变

- **状态**：已确定
- **决策**：条目 `e-`+`sha256(sourceType+":"+sourceId)`（66 字符）；划线/想法 `a-`+`sha256(sourceKind+":"+entryId+":"+sourceId)`；统计 `s-`+`sha256(periodKey)`，`overall` 固定 `overall-current`；发布 `p-`+`sha256(kind+":"+sourceRef)`；私人笔记 `metadata.name` 直接等于 `entryId`；`YuejianState` 固定 `main`。
- **原因**：上游 ID 不可控，派生 ID 保证幂等 upsert 且不泄露上游标识。
- **影响**：任何改变 ID 算法的改动**都会造成数据重复**，属破坏性变更。
- **禁止重新讨论的条件**：数据迁移方案未就绪。
- **可以重新评估的条件**：提供正式迁移脚本与回滚方案时。

### DEC-008：revision 一律用十进制字符串传递

- **状态**：已确定
- **背景**：`metadata.version` 是 `Long`，而 DTO 经 JSON 到前端（JS Number 只有 53 位精度）。
- **决策**：`Revisions.of()` 把 `Long` 转十进制字符串，`null` 视为 `"0"`；删除用带引号的十进制 `If-Match`。
- **影响**：前端与 OpenAPI 一律把 revision 当字符串。
- **禁止重新讨论的条件**：前端仍用 JS Number 解析。

### DEC-009：删除检测默认 `UPSERT_ONLY`（红线）

- **状态**：已确定（且已被一次真实审查验证）
- **背景**：微信读书的划线/想法接口**未被证明**为完整快照；部分回包不代表源已删除。
- **决策**：同步**只做 upsert，绝不推断删除**。`AnnotationRepository.markAbsent` 保留定义但**生产调用点为 0**，只有将来证明上游返回完整快照后才可启用。
- **原因**：T04 首版在 `AnnotationSyncService` 成功后无条件 `markAbsent`，违反 `docs/weread-contract.md:207-209` 与计划 §4.3；t21 独立审查判 `needs_revision`，t22 修复、t23 独立复审 PASS。
- **影响**：`AnnotationSyncService` 的 `done()` 文案与 javadoc 必须保持"未推断删除，旧记录删除状态未核实"。
- **禁止重新讨论的条件**：**没有真实完整快照证据时，禁止重新启用删除推断。**
- **可以重新评估的条件**：有真实账号证据证明某接口返回完整快照。

### DEC-010：隐私先行 — 三个隐私字段只有一个写入入口

- **状态**：已确定
- **背景**：T02 初审发现 `mergeFrom`/`upsert` 未封闭书架隐私字段写权。
- **决策**：`inShelf` / `sourceSecret` / `privacyCheckedAt` 只能通过 `EntryRepository.upsertFromShelfSync` / `mergeFromShelfSync`（**完整书架同步**）写入；非书架入口 `mergeFromSource` 命中这三个字段时**整单 `VALIDATION_FAILED`**。
- **原因**：必须"隐私先行"——先算清可见性，再让内容进入公开路径。
- **影响**：任何新写入路径必须走书架专用入口，否则直接失败。
- **禁止重新讨论的条件**：未经独立安全审查。
- **可以重新评估的条件**：书架同步语义变更时同步调整（需新审查）。

### DEC-011：单账号、单主人、绑定不可更换

- **状态**：已确定
- **决策**：`YuejianState.boundOwnerUsername` 首次写入后不可更换；已绑定时再 `bind` 返回 403。凭据只存 Halo Secret，`State` **绝不允许存 Key**。
- **影响**：多账号/多主人是明确超范围能力。
- **禁止重新讨论的条件**：用户未改变"单微信读书账号、单 Halo 主人"的规则（该规则用户原话明确，属红线）。

### DEC-012：私人笔记并发冲突绝不自动重试

- **状态**：已确定
- **决策**：`expectedRevision` 为空 = 要求创建（已存在则 409）；不存在却带 revision 也 409；版本不符 409。**冲突一律交用户**；`Retries` 明确排除笔记与发布正文。
- **原因**：笔记是用户手写内容，自动重试会静默覆盖。
- **影响**：任何"顺手加重试"的改动都违反本决策。

### DEC-013：Markdown 安全采用固定成熟依赖，不自写解析器

- **状态**：已确定
- **决策**：`commonmark 0.27.1` + `commonmark-ext-gfm-tables 0.27.1` + `jsoup 1.23.1` 双层（解析 + HTML 白名单净化）；拒绝原始 HTML、预览剔除远程图片与危险协议；正文 128 KiB UTF-8 / 标题 120 Unicode 码点。
- **原因**：用户明确要求"成熟解析器 + 白名单净化器，不能自写解析器"；早期实现曾用自写 Markdown 正则与逐行分类，被判定违规并重做。
- **影响**：这三个依赖写入 `build.gradle` 与 `gradle.lockfile`，不得移除。
- **禁止重新讨论的条件**：无新增安全审查时不得改净化策略。

### DEC-014：分页用不透明 HMAC 令牌

- **状态**：已确定
- **决策**：`PageTokenService` 用 HMAC-SHA256 签发的分页令牌，10 分钟 TTL，绑定 `owner`/`kind`/关键词哈希/上游游标/状态，超过 128 字符的上游游标直接拒绝，进程内 `SecureRandom` 密钥重启后 token 全部失效（fail-closed）。
- **原因**：避免向上游暴露游标语义、避免跨主人重放。
- **影响**：**禁止把上游原始游标直接暴露给前端**。

### DEC-015：同步互斥与定时作业三重门禁

- **状态**：已确定
- **决策**：同步有互斥（`SyncMutex`）+ 请求合并（`RequestCoalescer`）；定时器 `ScheduledSyncRunner` 60s 自查、失败 30min 冷却、需同时满足"配置开关 + 上次成功时间 + 无进行中作业"三重门禁。
- **影响**：手动作业占用时定时作业走冷却，不并发。
- **补充（2026-10-23，T6.6，用户决定 4A）**：请求合并未落地；未接线的实现（`sync/RequestCoalescer.java`）已删除（源码可从 `76e784f` 找回）。互斥（`SyncMutex`）与三重门禁不变；本条不把「请求合并」记为已交付能力。

### DEC-016：上游错误模型（24 个错误码）

- **状态**：已确定
- **决策**：`UPSTREAM_ERROR` 拆为 `UPSTREAM_BAD_RESPONSE`(502，不可重试) 与 `UPSTREAM_FAILED`(502，可重试)；`ApiResponses.wrap` 必须识别 `WereadException` 并按 `apiErrorCode()` 映射，**不得让上游错误落 500**；无凭据的推荐接口返回 503 `NOT_CONFIGURED`。
- **原因**：T06 发现上游错误落 500（F06-4，high）。
- **影响**：新增端点必须复用 `ApiResponses.wrap`。

---

## C. 接口与展示

### DEC-017：三组 API 与主人边界

- **状态**：已确定
- **决策**：`O`（公开，仅 GET）、`uc`（主人端，需登录 + 主人 + CSRF/Origin）、`C`（Console 配置，需精确角色权限）。原始自定义模型 group **不对外开放**（匿名 302 / 非主人 403）。
- **影响**：新端点必须先归组；公开端点**不得**调用任何 `O`/`C` 数据接口（session 探测除外）。
- **禁止重新讨论的条件**：隐私规则未变。

### DEC-018：公开字段白名单

- **状态**：已确定
- **决策**：公开可返回 `publicationId`/`sourceType`/`title`/`author`/`coverUrl`/`category`/`intro`/`publisher`/`publishedAt`/`sourceFetchedAt`；只有主人**勾选**后才追加 `readingState`/`progressPercent`。**绝不返回** `sourceSecret`、私人笔记数量、最后阅读时间、`sourceRef`、内部作业状态、未发布总量。
- **原因**：用户红线「内容逐项主动公开」——公开必须由主人逐项确认，不能靠前端隐藏。
- **禁止重新讨论的条件**：需先修改《功能规格与业务规则》§2.5。

### DEC-019：发布状态机归属

- **状态**：**待确认**
- **背景**：`data-model.md` 记"`WAIT_*` / `PUBLICATION_BLOCKED` 发布状态机在 T08 实现"，但 T07 是发布主体任务，且计划 T07 章节标题为"实现公开发布副本与撤回"。
- **冲突标注**：`data-model.md`（T02 视角）与 `DEVELOPMENT_PLAN.md` T07 章节存在归属描述差异；`T07-T11 要求` 摘记中亦写"发布状态机未实现（原文标 T08）"。
- **处置**：**留给 T07 收尾时确定**，不得由整理过程擅自裁定。

### DEC-020：主题适配顺序（Jyf 优先）

- **状态**：待确认（未实现）
- **决策（计划）**：优先适配 Jyf 主题，使用 `theme-adapter/jyf` + `templates/yuejian.html`，**不使用 iframe**、不贴原型单文件进文章、不加载第二套全站 CSS、不把管理者内容渲染进公共 HTML。
- **可以重新评估的条件**：真实 Jyf 安装包可用后。

### DEC-021：前端技术栈与构建

- **状态**：已确定
- **决策**：双前端（Console + reading）由 `ui-plugin-bundler-kit 2.26.0` 驱动，Vue 3.5.43 + vite 8.3.3 + TypeScript 6.0.3；构建产物由自定义 Gradle 任务 `processUiResources` 拷入 JAR；缺产物时**构建 fail 并提示先跑 `pnpm --dir ui run build && pnpm --dir ui run build:reading`**。
- **影响**：改 UI 必须同时保证两个前端产物存在，否则整个 Gradle 构建失败。

### DEC-022：依赖锁定

- **状态**：已确定
- **决策**：启用 `dependencyLocking { lockAllConfigurations() }`，`gradle.lockfile` 254 条；新增依赖必须同步更新锁文件。
- **原因**：构建可复现是本地验收可信的前提。

### DEC-028：幽灵路由 `GET /sync-runs` 的处理（B02 裁定保留占位 → B04 终裁维持占位）

- **状态**：已确定（B02 裁定 2026-10-10；**B04 终裁 2026-10-12：维持占位**）
- **背景**：`docs/openapi.yaml` 原先在 `/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/sync-runs` 下声明了 `get`（summary「查询同步作业状态（T04）」），但实现无此路由。实测：`grep -n "\.POST\|\.GET" src/main/java/xyz/tuchuan/yuejian/endpoint/SyncRunsEndpoint.java` 只返回 `:64 .POST("/sync-runs", this::create)` 与 `:65 .GET("/sync-runs/{runId}", this::get)`；handler 分别在 `:69`（create）与 `:84`（get）。
- **决策**：在「(a) 删除该 operation」与「(b) 保留但标注计划中·未实现」之间选 **(b)**：保留该 operation，summary 与 description 明确「计划中·尚未实现（占位）」，responses 仅写占位说明，并注明按 runId 查询应用 `GET /sync-runs/{runId}`。
- **原因**：避免**无声删除**已发布的公开契约路径；同时用明确标注阻止调用方把它当可用端点。
- **影响**：`docs/openapi.yaml` 计数为 `paths=27 ops=32`（= 31 条真实路由 + 1 条占位）；**核对 31 条真实路由时必须排除这条 get**。
- **实施归属 / owner / 时点**：owner = **B04**（T04 收尾）；时点 = **B04 启动前**给出「补实现 or 删除」的最终结论并回写本文件。
- **B04 终裁（2026-10-12，Branch `feat/b04-t04-t06-debt`）**：**维持占位** —— 既不实现 `GET /sync-runs` 列表端点，也不删除该 operation，代码零改动。
  - **依据**：(1) 无当前消费方——`grep -rn "sync-runs" ui/src` 命中 **0**；(2) B04 范围是 T04/T06 技术债与契约对齐，新增只读列表端点属功能扩展、超出本 Branch；(3) 删除已发布占位会重新引入 B02 当初要规避的「无声删除」。
  - **复核**：`grep -n "\.POST\|\.GET" src/main/java/xyz/tuchuan/yuejian/endpoint/SyncRunsEndpoint.java` → 仍只有 `:68 .POST("/sync-runs", this::create)` 与 `:69 .GET("/sync-runs/{runId}", this::get)`（行号相对 B02 因日志改动 +4，路由集合未变）。
  - **重开条件**（任一满足即重新裁定）：前端出现作业列表需求；或 B10 集中整合要求收敛/删除该占位。
  - **未同步项（B04 有意不改）**：`docs/openapi.yaml:268-272` 与 `docs/contract-freeze.md:99,247` 仍写「owner = B04；时点 = B04 启动前给出结论」的溯源注记。该说明不改变行为契约（占位照旧保留），且 `docs/openapi.yaml` 属 B02 冻结主干、变更须走 M2 切片由 B10 合并，故本 Branch 不动，登记待同步。

### DEC-029：阅间主人账号角色定位（产品决策 B：主人必须为超管 Super Admin）

- **状态**：已确定（用户裁决 2026-10-15，Branch B09/B10，闭环 F01）
- **背景**：在 B09 验收审查（t4 / reviewer1）中核对发现，`extensions/role-templates.yaml:14-15, 23-48` 中 `plugin-yuejian-role-owner` 角色模板存在客观授权遗漏：未包含 uc 组 9 条 Query 读接口、`private-notes`/`sync-runs`/`catalog-entries` 以及 `console/backups`。若站点管理员为普通用户账号赋予该角色作为阅间主人，将因 Halo 第一层 RBAC 拦截导致主页与笔记读写 403（F01）。
- **决策**：经用户明确裁决，采纳**产品决策 B**：
  1. **产品定位**：阅间当前定位为个人独立博客的专属阅读档案，遵循「单账号、单微信读书账号、单主人、绑定不可更换（DEC-011）」原则；
  2. **主人角色约束**：**明确阅间主人账号必须是 Halo 超级管理员（Super Admin）**；
  3. **授权生效机制**：超级管理员在 Halo 中天然拥有全量 RBAC 权限，直接绕过插件角色模板的第一层规则过滤；第二层由插件自身的 `OwnerGuard` 严格校验登录名是否等于已绑定的 `boundOwnerUsername`（恒定时间比对，不接受请求参数篡改）。因此在主人为超管的前提下，该授权缺口不构成当前产品实际可用性阻断；
  4. **演进边界**：当前阶段不扩大修改 `role-templates.yaml` 规则，仅在模板注释与项目文档对齐口径。若未来产品定位放宽为「支持非超管独立博主账号使用阅间」，届时须提独立方案补齐 `role-templates.yaml` 的完整规则并在干净实例上独立验证。
- **影响**：
  - 生产部署前置条件：必须保证阅间绑定的主人账号拥有 Halo 超级管理员角色（Super Admin）。
  - 文档口径：`DECISIONS.md` 补全登记，`extensions/role-templates.yaml` 注释对齐，`runbook.md` 与 `PROJECT_STATE.md` 注明该前置约束。

---

## D. 已废弃 / 明确否决的方案

### DEC-023：官方脚手架生成骨架 — 已废弃

- **状态**：已废弃
- **背景**：官方脚手架（模板 v1.6.0，commit `d713a6c1…`，`DEFAULT_HALO_VERSION 2.26.0`）因沙箱内 `HOME` 不可写（`pnpm dlx` EPERM）无法执行。
- **决策**：改为**按 v1.6.0 模板手写**等价结构。
- **差异（5 处，见 `versions.md` §6）**：去 Lombok；不做 `ui` 的 Gradle 子项目；新增 `processUiResources`；`requires >=2.26.1`；版本号 `1.0.0-alpha.1`。
- **影响**：**不得**在未验证的情况下重新套用官方脚手架，否则会覆盖上述差异。

### DEC-024：Lombok — 已废弃

- **状态**：已废弃
- **原因**：与手写模板取向不符，且避免注解处理器带来的构建不确定性。

### DEC-025：Halo DevTools `haloServer` / `watch` — 已废弃（本项目不使用）

- **状态**：已废弃
- **原因**：该任务依赖 Docker，与 DEC-003 冲突。DevTools 插件仅保留为本地调试依赖，**不执行** `haloServer`/`watch`。

### DEC-026：靠前端隐藏私密内容 / 因"标题或书籍 ID 本来就公开"而放开原始模型 — 已废弃

- **状态**：已废弃
- **原因**：违反"内容逐项主动公开"红线；发布必须是**服务端白名单投影**，不是 UI 隐藏。

### DEC-027：私人笔记与发布正文的自动重试覆盖 — 已废弃

- **状态**：已废弃（见 DEC-012）。

---

## E. 待确认事项（不得由整理过程擅自裁定）

> **B02 已逐条裁定，见 §F**（2026-10-10）。下表**保留原始提问**以便追溯（不抹除、不改写）；其中 Q1、Q2（= DEC-019）、Q7 涉及产品语义或跨 Branch 边界，已给出带证据的**建议裁定**并显式标注「待确认」与确认 owner/时点。

| # | 待确认项 | 现状 |
|---|---|---|
| Q1 | `OkShelfPage` 的 `lastCompleteShelfCounts`/`lastSuccessfulShelfAt` 是**补齐实现**还是**收敛 schema** | t24 独立审查留的不阻塞偏差；两者都合法，需产品判断 |
| Q2 | 发布状态机归属（T07 收尾 or T08） | 见 DEC-019 |
| Q3 | `progress.md` 记账格式与章节顺序是否重排 | 缺 t17 章节、缺 T07 章节、T19/T20 位置错乱 |
| Q4 | `PageTokenService.hmacKey` 死代码删除 or 接入 | 当前无调用点 |
| Q5 | `ShelfMergeService.BASE_FIELDS` 含 `fetchedAt` 会刷新进度 24h 新鲜度 | t21 低严重观察，未处置 |
| Q6 | `SyncRunsEndpoint` 对 `LIBRARY` 忽略 `entryId`/`components` | t21 低严重观察，未处置 |
| Q7 | 前端契约是否以当前 `openapi.yaml`（1135 行）为唯一冻结基线 | T08/T09 未开工 |

---

## F. B02 裁定记录（Q1–Q7，2026-10-10）

> 裁定 Branch：`feat/b02-contract-freeze`（基线 `72523cd8c1445c5630ebb7e247a30e6d341cfc40`）。
> 配套文件：`docs/contract-freeze.md`（冻结口径）、`docs/openapi.yaml`（唯一契约主干）、`docs/project/handoffs/branch-02.md`（命令与原始输出）。
> 口径：交代**结论 / 依据（file:line 或命令）/ 影响范围 / 实施归属与 owner / 时点**；Q1、Q2、Q7 为产品语义或跨 Branch 边界，只给建议裁定并显式标「待确认」。

### F1（Q1）`OkShelfPage.lastCompleteShelfCounts`/`lastSuccessfulShelfAt`：**保留 schema**（实现已真实填充）

- **结论**：保留这两个字段声明，**不收敛 schema**、本任务**不删除**任何字段。t24 观察里「实现仅返回 {items,page,size,total}」与当前代码不符（属旧版本印象或不含代码复核的观察）。
- **待确认（产品层面）**：技术事实（实现已填充）已用代码确认；但「对外契约是否**应该**暴露这两个字段」属产品判断，B02 **不擅自终裁**。建议维持保留。**待确认内容**：保留 or 收敛。**owner** = 队长（或由队长指派的产品确认人）；**时点** = **B04 启动前**（见 §F7 同批确认）。已列入 handoff「待确认与产品语义事项」清单。
- **依据**：
  - `src/main/java/xyz/tuchuan/yuejian/query/ShelfQueryService.java:53-57`：`list(...)` 在 `states.fetch()` 内以 `state.getSpec().getLastCompleteShelfCounts()`、`state.getSpec().getLastSuccessfulShelfAt()` 构造 `ShelfPage`；记录定义在同文件 `:147-148`。
  - `src/main/java/xyz/tuchuan/yuejian/endpoint/QueryEndpoint.java:112-113`：两值原样进入 `ShelfView`（记录在 `:272-273`）。
  - `docs/openapi.yaml:1659,1662`：主干已声明这两个可空字段及「从未完整同步为 null」语义。
  - 值来源：`src/main/java/xyz/tuchuan/yuejian/model/YuejianState.java:65,68`；只有整份书架合并成功才写入（`src/main/java/xyz/tuchuan/yuejian/sync/LibrarySyncService.java:126-134` 的 `persistShelfSuccess`）。
- **影响范围**：T02 已实现能力，前端/契约消费方可直接使用；**无代码改动、无 schema 改动**。
- **实施归属 / owner / 时点**：若产品决定「保留」（建议项）→ **无实施动作**（B02 已冻结）；若决定「收敛 schema/删除字段」→ **实施归 B04**（同时按 §G 提 Contract Change Proposal）。确认 owner = 队长（或指派的产品确认人），时点 = B04 启动前。

### F2（Q2 = DEC-019）发布状态机归属：**建议归 T07 收尾（B03）**，待确认

- **状态**：**待确认**（跨 Branch 边界，B02 不擅自终裁）。
- **建议裁定**：归 **T07 收尾（B03）**。
- **依据**：状态机常量与转移**已在 T07 代码中落盘**——`src/main/java/xyz/tuchuan/yuejian/model/YuejianPublication.java:31-32` 定义 `WITHDRAWN`/`SUSPENDED`；`src/main/java/xyz/tuchuan/yuejian/publication/PublicationService.java:164`（撤回→WITHDRAWN）、`:426`（暂停→SUSPENDED）、`:416-417`（父发布不可见判定）、`:476`（`PUBLICATION_BLOCKED` + `support/ApiErrorCode.java:20` 四级码）。`data-model.md` 所记 `WAIT_*` 状态**在代码中不存在**（命令 `grep -rn "WAIT_" src/main/java` 无命中），因此「由 T08 实现状态机」与现状不符。
- **影响范围**：T07 验收范围与 B03 任务书；本文件中 DEC-019 的「状态」需由确认人改写为 `已确定` 并补裁定日期。
- **待确认 owner / 时点**：owner = **队长（或由队长指派的架构确认人）**；时点 = **B03（T07 收尾）启动前**。

### F3（Q3）`progress.md` 记账格式与章节顺序：**本 Branch 不重排**，口径归 B10

- **结论**：不重排、不修改 `docs/progress.md`（M3 约束）；Q3 所列三项**均已由 B01 处置或记录**，本 Branch 只登记结论。
- **依据**：`docs/progress.md:5-18`「章节顺序说明（本 Branch B01 补录）」如实记录三处顺序偏差：① T19/T20 物理位置在 T03 段与 T04 段之间，且两份项目文档定义冲突（`PROJECT_STATE.md` M15/§3.6-6 记为「错乱」，`BRANCH_PLAN.md:82` 却要求「移到 T03 与 T04 之间」），B01 明确「不做契约裁定、只如实记录」；② T07 章节已补录（`docs/progress.md:479`，状态=代码已落盘未验收）；③ T05 章节位于文件末尾（`docs/progress.md:540`），正文未改动、不重排。t17 章节亦已补录（`docs/progress.md:161`）。
- **影响范围**：仅文档可读性，无代码影响。
- **实施归属 / owner / 时点**：若需一次性重排，由 **B10 汇总回写**时执行；owner = B10；时点 = 集中整合会话。记账格式沿用以 `docs/progress.md:5` 定义的四态口径（`PASS/FAIL/BLOCKED/NOT_RUN`，作者自检与独立审查分开记账，模拟结果永不替代真实结果）。

### F4（Q4）`PageTokenService.hmacKey`：**删除**（属死代码，非「接入」）

- **结论**：删除该私有方法，不接入。
- **依据**：命令 `grep -rn "hmacKey" src/ docs/` 在 `src/` 中**只命中定义行** `src/main/java/xyz/tuchuan/yuejian/query/PageTokenService.java:193`（`private static byte[] hmacKey(String secret)`）；该类真正使用的是实例方法 `hmac(String)`，在 `:186` 通过 `mac.init(new SecretKeySpec(key, HMAC_ALGO))` **直接引用字段 `key`**（`:178` 定义），与 `hmacKey` 无调用关系；`docs/history/cleanup/CLEANUP_PLAN.md:79-85` 给出同样判断与影响面，`:252` 列出需回归的用例面。
- **影响范围**：分页令牌签发/校验路径的**死代码清理**（不改行为）；回归需覆盖分页相关单测与 `scripts/halo-test-t06-smoke.sh`（含分页）。
- **实施归属 / owner / 时点**：owner = **B04**；时点 = B04 内完成并附回归证据（B02 不执行 Gradle、不改 Java）。

### F5（Q5）`ShelfMergeService.BASE_FIELDS` 含 `fetchedAt`：**建议移除该字段**（由 B04 实施；影响不止「低严重」）

- **结论**：建议把 `fetchedAt` 从 `BASE_FIELDS` 移出（`fetchedAt` 应由真正抓取数据的组件自己更新）。B02 不改 Java，只登记裁定与归属。
- **依据**：
  - `src/main/java/xyz/tuchuan/yuejian/sync/ShelfMergeService.java:44`：`BASE_FIELDS` 含 `"fetchedAt"`；`basePatch(...)` 在 `:137-149` 无条件 `patch.setFetchedAt(now)`（`:140`）；`merge(...)` 在 `:69-70` 以该 patch + 字段集写库。
  - `src/main/java/xyz/tuchuan/yuejian/sync/ProgressRefreshService.java:42-55`：`needsRefresh(spec, now)` 以 `spec.getFetchedAt()` 与 `now.minus(STALE_AFTER)` 判断，`STALE_AFTER = Duration.ofHours(24)`（`:28`）。
  - `src/main/java/xyz/tuchuan/yuejian/sync/LibrarySyncService.java:84-88`：`run(...)` 的顺序是**先同步并合并书架、再执行 `rest(...)`**（`:143-155` 内含 PROGRESS→NOTEBOOKS→STATS）。
- **影响范围（比 t21 记的「低严重观察」更实际）**：整库同步时，书架阶段刚把每条 `fetchedAt` 写成 `now`，紧接着 PROGRESS 阶段就会判定「全部新鲜」而**跳过进度刷新**，产出「没有需要刷新的书籍进度（24 小时新鲜度规则）」（`LibrarySyncService.java:168` 文案）。即 `PROGRESS` 组件在整库同步路径上可能长期不更新，仅单书同步（`BookSyncService`）能刷新——属**功能性偏差**，建议按非低优先级处置。
- **实施归属 / owner / 时点**：owner = **B04**；时点 = B04 内修复，并补「整库同步会刷新已过期进度」的回归证据。

### F6（Q6）`LIBRARY` 忽略 `entryId`/`components`：**文档已写清现状**，代码侧建议补校验（由 B04 实施）

- **结论**：契约层如实写清「`kind=LIBRARY` 时 `entryId`/`components` 被服务端忽略」（`docs/openapi.yaml` 的 `POST O/sync-runs` 已注明）；代码侧建议改为**显式告警或 400 校验**以消除误用，B02 不实施。
- **依据**：`src/main/java/xyz/tuchuan/yuejian/sync/SyncRunService.java:115-137` 的 `validate(Request)`：仅 `kind=BOOK` 分支校验 `entryId`（「单书同步必须提供 entryId」）与 `components`（「单书同步必须提供非空 components（DETAIL/PROGRESS/ANNOTATIONS）」「单书同步不支持组件：X（只允许 DETAIL/PROGRESS/ANNOTATIONS）」）；`kind=LIBRARY` 分支不读取这两个字段。白名单常量：`src/main/java/xyz/tuchuan/yuejian/sync/SyncComponent.java:34`（`LIBRARY_ORDER`）、`:37`（`BOOK_ALLOWED = Set.of(DETAIL, PROGRESS, ANNOTATIONS)`）、`:47`/`:52`（`isKnown`/`isBookAllowed`）。
- **影响范围**：客户端把 `LIBRARY` 与 `entryId`/`components` 一起提交时被**静默忽略**，易误读为「已按组件过滤」；契约文档已消除歧义，代码侧待 B04 定「告警 or 400」。
- **实施归属 / owner / 时点**：owner = **B04**；时点 = B04 内给出结论（若选择「仅文档说明 + 服务端 warning 日志」收口，须附证据）。

### F7（Q7）前端契约唯一冻结基线：**建议以 `docs/openapi.yaml` 为唯一基线**，待确认

- **状态**：**待确认**（跨 Branch 边界：T08/T09 未开工）。
- **建议裁定**：**是**——以 B02 冻结的 `docs/openapi.yaml` 主干为前端唯一契约基线；前端不得自行假设字段，新增/变更一律走 M2 切片（`docs/openapi/branch-XX.yaml`）并由 B10 合并。
- **依据**：B02 已将主干补全至 31 条真实路由（覆盖检查 `expected=31 missing=0`，`$ref` 检查 `refs=45 unresolved=0`，命令与输出见 `docs/project/handoffs/branch-02.md`）；当前 `ui/src` 对 `/apis/**` **零消费**（`grep -rn "apis/" ui/src` 无命中），T08/T09 尚未开工，此刻冻结成本最低。
- **影响范围**：T08/T09 前端实现方式与契约变更流程；若前端确需不同视图（聚合字段等），必须按 §G 的 Contract Change Proposal 改主干。
- **待确认 owner / 时点**：owner = **队长（或由队长指派的前端任务负责人）**；时点 = **T08 开工前**。

---

## G. B02 契约变更申报（Contract Change Proposal）

> 申报 Branch：`feat/b02-contract-freeze`。目的：让「主干相对 T02 冻结版发生的变化」可审计。全部变更**只动文档与契约**，不动 Java 代码。

- **CCP-B02-01｜幽灵路由 `GET /apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/sync-runs`**：裁定「保留并标注计划中·尚未实现」，见 **DEC-028**；owner = B04，时点 = B04 启动前给出「补实现 or 删除」终裁。**不删除**已发布路径，但不得计入 31 条真实路由。
- **CCP-B02-02｜`OkSyncRunView.components.items` 字段名修正**：原声明 required `[component, state]`，实测 DTO 为 `ComponentView(String name, String state, Integer itemCount, String message)`，故改为 required `[name, state]` 并新增可空 `itemCount`。依据：`src/main/java/xyz/tuchuan/yuejian/endpoint/SyncRunsEndpoint.java:150-156`（`SyncRunView` 内嵌 `ComponentView(String name, String state, Integer itemCount, String message)`，由 `of(...)` 从 `YuejianSyncRun.Component` 逐字段映射；容器记录 `SyncRunView` 在 `:145-148`）；`grep -rn "component" ui/src` 仅命中 Vue 组件注册（`ui/src/env.d.ts:6-7`、`ui/src/index.ts:12`），**前端零消费该字段，无兼容性影响**。
- **CCP-B02-03｜`SyncRunRequest.components` 枚举收敛**：由 6 值收敛为 `[DETAIL, PROGRESS, ANNOTATIONS]`，与 `src/main/java/xyz/tuchuan/yuejian/sync/SyncComponent.java:37` 的 `BOOK_ALLOWED` 一致；`LIBRARY_ORDER` 组件（`SHELF/NOTEBOOKS/STATS`）仅整架批次可用，单书提交会被 400 拒绝（`SyncRunService.java:115-137`）。
- **CCP-B02-04｜文件头过时说明修正**：删除「发布、公开页、导入导出等属于 T07—T10，尚未实现，此处不写占位定义」，改为四态真实状态 + 冻结基线与 M2 切片流程说明（原先的表述与实现不符）。
- **CCP-B02-05｜无删除既有 path**：原 15 条 path 全部保留，主干只有「新增 12 条 path / 16 条 operation」与上述字段/文案修正。
- **CCP-B02-06｜文件头分组计数纠错**：原写「主人 23（读 16 / 写 7）」，与路由清单不符（O 组实为读 15 / 写 8；31 = 5 + 23 + 3，读 22 / 写 9），已改为「读 15 / 写 8」。属纯计数纠错，非破坏性。
- **以上六条均已落地**在 `docs/openapi.yaml`，并已通过解析、31/31 覆盖与 `$ref` 全解析检查（真实命令、退出码与输出见 `docs/project/handoffs/branch-02.md`）。

---

### DEC-030：F05 编辑器迁移（方案 B）与图片批次的边界（2026-10-24，用户答复 Q1–Q8）

- **状态**：已确定（契约落地见 `CCP-F05-01`，草案待用户审阅）
- **决策**：
  1. **Q1 = C（加限制）**：HTML 是唯一真身；原 `markdown` 字段改名为 `legacyMarkdown`，记录 `legacyMarkdownMigratedAt`；它**只用于回滚**，任何读取与导出接口都不得把它当当前内容返回。
  2. **Q2 = B**：迁移前**自动备份**；迁移幂等可重复执行；验收矩阵必须在 18090 上实测「迁移 → 用备份恢复 → 数据一致」。
  3. **Q3 = A（限定依赖）**：白名单基于 **jsoup Safelist 收紧**（禁 `javascript:` / `data:` 链接、`style` 属性、事件属性），并配 XSS 用例；前提是 jsoup 由 Halo 运行时提供、版本一致——**不得新增依赖**（核实结果见 `F05_IMPLEMENTATION_PLAN.md`「§12 Q3 依赖核实」）。
  4. **Q4 = A**：本批**只导出 HTML**；「导出 Markdown」按钮去掉或改名；写发布说明。
  5. **Q5 = A**：编辑全迁 Console，Reading 前台只读；写发布说明。
  6. **Q6 = 整包批准**：F05-1 契约草案经用户审阅后才能动模型；**整包之外任何契约改动都要停下问**；**不新增错误码**。
  7. **Q7 = B**：图片（G-MEDIA）单独下一批；本批编辑器**关闭图片上传/粘贴/附件插入**，净化时**移除 `<img>`**。
  8. **Q8 = 推迟到图片批**：本批备份仍是 JSON 信封，只加 HTML 相关字段；schema 有变化就提升版本号，并保证**迁移前导出的旧备份仍可导入**。
- **原因**：Halo 原生富文本只能输出 HTML（E1 结论），而 Markdown 必须保留作为回滚载体；图片涉及新的二进制存储与备份格式变更，风险性质与文本迁移不同，拆批评审更可控。
- **影响**：`YuejianPrivateNote` 字段、`PUT/GET/export`（`O` 组 4 条）语义、`YuejianConstants.SCHEMA_VERSION` 1→2、`BackupPackage.SCHEMA_VERSION` 1→2；公开面（P 组）与发布/统计端点不受影响；`YuejianMigrator` 仍拒绝降级（回滚 = 恢复迁移前备份）。
- **落地**：`docs/history/f05/F05_IMPLEMENTATION_PLAN.md`（§9 答复区、§10 顺序）、`docs/contract-freeze.md` 的 `CCP-F05-01`、`docs/openapi.yaml` 的 `x-f05-ccp-draft`（草案键，不参与运行时契约）。
- **批准与条件（2026-10-24 追加）**：**CCP-F05-01 整包批准**；F05-1 契约草案经用户审阅后才动模型（已满足）；**整包之外任何契约改动都要停下问**；**不新增错误码**。用户附 6 条实现要求（依赖先核实、三路径同一净化、`bodyHtml` 上限 + 超限 413 且迁移不截断、`legacyMarkdown` 读取/导出不返回但备份必须含、导出响应头、`x-f05-ccp-draft` 在 F05-5 收口并入正式 schema 且 missing ref 为 0），逐条见 `contract-freeze.md` §6。另：旧页面升级后保存失败必须保留用户输入并提示刷新页面（F05-7 写入发布说明）。
- **落地说明（2026-10-24，F05-5a 追加）**：`GET/PUT O/private-notes/{entryId}` 已切到 `bodyHtml`（读取不再返回 `markdown`，旧客户端发 `markdown` 得 `400 VALIDATION_FAILED`）；导出改 `text/html` + `note-<entryId>.html` + `nosniff`；`openapi.yaml` 的 `x-f05-ccp-draft` 已并入正式 schema 并删除（missing ref=0）。`legacyMarkdown` 仍只用于回滚与备份，不出现在任何读/导出响应里。
- **落地说明（2026-10-24，F05-5b-1 追加）**：已删除 `YuejianPrivateNote.YuejianPrivateNoteSpec` 中的过渡 `markdown` 字段及 `NoteRepository.put(...,markdown,...)`。未迁移数据的旧内容读取及迁移后 spec.markdown 清空改为通过 `ReactiveExtensionClient.fetch(GroupVersionKind, String)` / `Unstructured` 原始数据操作，备份恢复直接从 raw JSON 读取 markdown 键并迁移，确保不残留旧字段、不静默丢正文。

### 勘误（2026-10-24，T9 文档偏差修正）

> 决策正文一律不改；这里只登记与决策相关的事实性更正。

- **DEC-015**：已在本文件 DEC-015 条下追加 2026-10-23 的补充——「请求合并」从未落地，唯一实现 `sync/RequestCoalescer.java` 已按用户决定 4A 在 T6.6（commit `724977d`）删除；互斥（`SyncMutex`）与定时三重门禁不变，且不把「请求合并」记为已交付能力。
- **DEC-028**（`GET O/sync-runs` 占位）：2026-10-23 用户再次确认维持占位（Q16 决策 2A），**代码与 `docs/openapi.yaml` 都不改**。
- 事实性更正（不涉及决策本身）：JAR 名是 `plugin-yuejian-1.0.0-alpha.1.jar`（从未有 SNAPSHOT）；当前 SHA-256 `07d961a5…cc13`（2026-10-24，最终树 `724977d`）；`halo-test-b08-t05-acceptance.sh` 从未存在，实际是 `scripts/b08-t05-e2e.sh`。

---

### DEC-031：移除 Reading 前台笔记组件的 HTML 导出入口（UX-02，2026-11-14）

- **状态**：已确定（经用户 2026-11-14 批准）
- **决策**：采用全前台移除方案（B 方案），移除 Reading 前台全部笔记组件（`NoteEditor`）的 HTML 导出入口及 `notes-page.ts` 中的导出相关提示文案，**覆盖 DEC-030 Q4 的展示约束**；后端 `GET O/private-notes/{entryId}/export` 端点、数据能力、`docs/openapi.yaml` 契约与 `ui/src/shared/api.ts` 客户端导出能力均保留不动。
- **原因**：Reading 前台定位为只读展示面，导出动作与编辑工作流同属 Console 管理职责；移除前台导出按钮可保持 Reading 界面简洁一致，同时保留后端与共享能力。
- **影响范围**：`ui/src/reading/features/note-editor.ts`、`ui/src/reading/features/notes-page.ts` 及对应前台测试；不动后端 Java、`docs/openapi.yaml` 与 `ui/src/shared/api.ts`。

---

### DEC-032：私人笔记图片（G-MEDIA）落地口径（2026-12-20）

- **状态**：已实现并完成单元测试与隔离实例真机验收（用户已授权在私人笔记编辑中加入图片外链与本地上传）。
- **决策**：
  1. **本地图片只进私有媒体空间**：新增 `YuejianMedia` 模型与 `PrivateMediaService`，二进制存 `<plugins>/data/plugin-yuejian/media/<hash前2>/<hash>.bin`，按内容 SHA-256 去重；**绝不写入 Halo 公开附件库或 `/upload/**`**，也不启用宿主 `image/figure/upload` 扩展（避免暴露「上传到附件库／从附件库选择」入口）。
  2. **仅 PNG / JPEG**：按文件内容识别并完整解码校验；单张 ≤5 MiB、每边 ≤4096 像素、总像素 ≤16,000,000；不新增依赖（JDK ImageIO 不支持 WebP，首版不支持 WebP/GIF/SVG）。
  3. **外链只接受 http/https**：原样保存引用，服务端不抓取、不代理、不转存；打开笔记时由浏览器直接向第三方请求。拒绝 `data:`、`javascript:`、`blob:`、`file:`、协议相对地址、带凭据 URL 与公开附件路径。
  4. **前端自建受限图片节点 `yuejianImage`**：通过 `ExtensionsKit.customExtensions` 注入，只保留 `src/alt/title/width/height`，不输出 style/事件属性；支持工具栏插入外链、选择本地 PNG/JPEG、粘贴/拖入图片文件异步上传；上传中禁止保存/覆盖，切换条目/重载/卸载取消在途上传，迟到结果不写入其他笔记。
  5. **读取仅主人**：`GET O/private-notes/{entryId}/images/{mediaId}` 经 Halo RBAC + `OwnerGuard`，校验条目归属、所有者、记录完整性与文件哈希；响应带 `private, no-store`、`nosniff`、`CSP default-src 'none'; sandbox`、`X-Frame-Options: DENY`。
  6. **导出与备份边界**：单文件 HTML 导出保留安全外链，但不内嵌私有图片（导出说明已写明）；备份仍只含原有七个模型，不含 `YuejianMedia` 记录与图片文件；`SCHEMA_VERSION` 保持 `2`。
  7. **首版不做删除/GC/预览/压缩/格式转换**：删除笔记可能留下孤儿媒体；旧 Markdown 路径仍不显示图片。
- **原因**：在满足「私人图片只有主人可见」与零新增依赖前提下，用最小改动补齐图片能力；把删除/GC、备份媒体与格式转换留作后续独立批次。
- **影响**：`docs/openapi.yaml` 新增 2 条 O 组路由（共 37 条真实路由）；`docs/data-model.md` 增补 `YuejianMedia`；`docs/runbook.md` 增补私有媒体运维与验收说明。
