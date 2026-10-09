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

| # | 待确认项 | 现状 |
|---|---|---|
| Q1 | `OkShelfPage` 的 `lastCompleteShelfCounts`/`lastSuccessfulShelfAt` 是**补齐实现**还是**收敛 schema** | t24 独立审查留的不阻塞偏差；两者都合法，需产品判断 |
| Q2 | 发布状态机归属（T07 收尾 or T08） | 见 DEC-019 |
| Q3 | `progress.md` 记账格式与章节顺序是否重排 | 缺 t17 章节、缺 T07 章节、T19/T20 位置错乱 |
| Q4 | `PageTokenService.hmacKey` 死代码删除 or 接入 | 当前无调用点 |
| Q5 | `ShelfMergeService.BASE_FIELDS` 含 `fetchedAt` 会刷新进度 24h 新鲜度 | t21 低严重观察，未处置 |
| Q6 | `SyncRunsEndpoint` 对 `LIBRARY` 忽略 `entryId`/`components` | t21 低严重观察，未处置 |
| Q7 | 前端契约是否以当前 `openapi.yaml`（1135 行）为唯一冻结基线 | T08/T09 未开工 |
