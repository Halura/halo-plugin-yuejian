# ARCHITECTURE — 阅间项目架构

> 依据 2026-10-09 的**真实代码**（只读分析，`src/main/java` 约 103 个类 / 13,285 行）。凡未确认处显式标注 **未确认**。
> 相关的不可变约束见 `DECISIONS.md`；完成度见 `PROJECT_STATE.md`。

---

## 1. 系统模块划分

### 1.1 分层

| 层 | 包 | 职责 | 状态 |
|---|---|---|---|
| **L0 底座** | `xyz.tuchuan.yuejian.support`（11 类；T3 新增 `ExtensionLiveness`、T6.6 删除 `WhitelistMapper`，净仍为 11 类） | 与业务无关的公共能力：响应包装、错误码、字段合并、revision、稳定 ID、校验、Bean 反射 | ✅ 完整 |
| **L0 底座** | `xyz.tuchuan.yuejian.model`（8 类） | 七个 CR 模型 + `ModelSchemes` 注册/索引 | ✅ 完整 |
| **L0 常量** | `YuejianConstants`、`YuejianPlugin` | 跨模块常量；Halo 插件入口 | ✅ 完整 |
| **L1 数据访问** | `repository`（7 类） | 模型读写闸门：字段白名单合并、版本检查、保留策略 | ✅ 完整 |
| **L1 上游适配** | `weread`（9 类）+ `weread.dto`（15 record） | 微信读书网关客户端、凭据、限流、容错 JSON、11 个 `api_name` 的类型化 DTO | ✅ 本地完整，真实账号未验证 |
| **L2 安全** | `security`（5 类） | CSRF、Origin、当前用户、主人门禁 | ✅ 完整 |
| **L2 配置** | `config`（3 类） | 六键白名单配置、乐观锁、安全模式回退 | ✅ 完整 |
| **L2 迁移** | `migration`（4 类） | 模型注册 + 幂等初始化 + `YuejianMigrator` 迁移状态机（`REQUIRED → COMPLETED`，重启零写入） | ✅ 完整（2026-10-24 T9 按当前代码更新） |
| **L2 同步** | `sync`（23 类） | 同步编排、缓存、互斥（`SyncMutex`）、定时、可见性门禁、统计周期与时区解析（T6） | ✅ 完整（**请求合并未落地**：唯一实现 `RequestCoalescer` 已于 T6.6 删除，DEC-015 已追加补充） |
| **L3 业务** | `query`（7 类） | 主人查询：书架/详情/章节/划线/笔记本/统计/发现 + 分页令牌 | ✅ 完整 |
| **L3 业务** | `note`（3 类） | 私人笔记领域服务 + Markdown 安全 + 导出 | ✅ 完整（独立审查 B05 已签署 PASS；T4 补墓碑写保护、T6 导出按插件时区） |
| **L3 业务** | `publication`（2 类） | 发布投影（白名单）+ 发布/撤回服务 | ✅ 已验收（T07/B03；T4 补墓碑 409、T6.5 统计发布改两步确认） |
| **L4 端点** | `endpoint`（9 类，36 条路由） | HTTP 层：公开 / 主人 / Console 三组（新增备份 3 条、`credential-secret`、`GET /reading`） | ✅ 完整（T5 已做 CR API 权限防回归） |
| **L5 展示** | `ui/` + 主题模板 | Console 配置页 + 博客前台 reading 页面（`templates/yuejian.html`） | ✅ 完整（28 个 `.ts` / 7,007 行；12 文件 / 146 用例；T8 已做视觉自检，等签收；**2026-11-03 复测：13 文件 / 180 用例**） |
| **L5 装配** | `YuejianPlugin` | 插件生命周期：注册/注销模型 Scheme | ✅ 完整 |

### 1.2 关键设计取向（从代码读出的实际取向）

1. **端点极薄**：7 个端点类的职责是"分组 + 门禁 + 调用服务 + 统一包装"，业务逻辑全在 L3/L2。
2. **`O` 与 `uc` 同名路径分属不同组**：`uc.api.…/session`（主人）与 `console.api.…/session`（Console）是**两个不同端点**，不合并。
3. **七个模型由运行时代码注册，不用 extensions YAML 声明**：`extensions/` 下**没有**任何 model 定义 YAML；全部由 `model/ModelSchemes.registerAll()` 经 Halo `SchemeManager` 注册。
4. **公开面只有 5 条路由**，全部只读、零门禁，且唯一出口是 `publication/PublicProjection`。
5. **`YuejianPlugin` 是零内聚入口**：除自身外无 Java 依赖（Halo 通过 `plugin.yaml` 的 `metadata.name` 定位），因此改它不影响任何调用方——**但它触碰全部模型的注册生命周期**。

---

## 2. 模块依赖关系

### 2.1 包依赖矩阵（行 = 源包，列 = 被 import 的包；数字为 import 语句条数）

| 源 ↓ / 目标 → | (root) | model | support | repository | security | config | migration | weread | weread.dto | sync | query | note | publication | endpoint |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| (root) | – | 1 | – | – | – | – | 1 | – | – | – | – | – | – | – |
| model | 7 | – | – | – | – | – | – | – | – | – | – | – | – | – |
| support | – | – | – | – | – | – | – | – | – | – | – | – | – | – |
| repository | 3 | 8 | 17 | – | – | – | – | – | – | – | – | – | – | – |
| security | 3 | – | 6 | 1 | – | – | – | – | – | – | – | – | – | – |
| config | 2 | – | 6 | – | 2 | – | – | – | – | – | – | – | – | – |
| migration | – | 2 | – | 2 | – | – | – | – | – | – | – | – | – | – |
| weread | 1 | 2 | 1 | – | – | 1 | – | – | 15 | – | – | – | – | – |
| weread/dto | – | – | – | – | – | – | – | 11 | – | – | – | – | – | – |
| sync | 4 | 13 | 6 | 10 | – | 3 | – | 23 | ✓ | – | – | – | – | – |
| query | – | 8 | 11 | 8 | – | – | – | 8 | ✓ | 3 | – | – | – | – |
| note | 1 | 4 | 3 | 2 | – | – | – | – | – | – | – | – | – | – |
| publication | – | 5 | 5 | 5 | – | 1 | – | – | – | 1 | – | – | – | – |
| endpoint | 7 | 5 | 18 | 2 | 14 | 3 | – | 1 | – | 1 | 12 | 2 | 2 | – |

**结论**：
- **无包级循环依赖**（环检测输出 `CYCLES: none`）。
- **无反向依赖**：`model → endpoint` 0 条、`support → 任何业务包` 0 条、`repository → sync/endpoint` 0 条、`weread → sync/query/endpoint` 0 条。
- `endpoint` 是唯一同时依赖全部 13 个包的层（装配点）。
- `support` **零工程内依赖**，是真正的底座。

### 2.2 两处"非自然"依赖边（不是错误，但违反分层直觉）

| 边 | 文件 | 说明 |
|---|---|---|
| 上游适配 → 配置层 | `weread/WereadCredentials.java` → `config/YuejianConfigService` | 客户端为取 Secret 名而依赖插件配置层。**改配置层会波及上游客户端。** |
| 上游适配 → 持久化模型 | `weread/WereadException.java:5`、`weread/WereadGatewayClient.java:29` → `model/YuejianState` | 为取网关状态常量（`UNCONFIGURED`/`READY`/`AUTH_REQUIRED`/`UPGRADE_REQUIRED`）而反向依赖模型。**改 `YuejianState` 的常量名会波及 weread 包。** |

### 2.3 层次归属结论

- **底层公共能力**：`support/`、`model/`、`YuejianConstants`
- **基础设施层**：`repository/`、`weread/`、`security/`、`config/`、`migration/`
- **业务层**：`sync/`、`query/`、`note/`、`publication/`
- **展示/接入层**：`endpoint/`、`ui/`、主题模板

---

## 3. 数据流

### 3.1 同步链（写入方向）

```
微信读书网关 https://i.weread.qq.com/api/agent/gateway
   ↓  WereadGatewayClient（40s 预算 / 2 次重试 / 429 冷却 / 升级闩锁 / 8MiB 上限）
   ↓  WereadApi（11 个 api_name）
   ↓  WereadJson（容错读取：缺失 ≠ 0）
   ↓  weread/dto/*（15 个 record，做单位与语义归一）
   ↓  sync 编排
        SyncRunService.start()  → SyncMutex 互斥 → SyncRun（QUEUED→RUNNING）
        LibrarySyncService:  SHELF → PROGRESS → NOTEBOOKS → STATS
        BookSyncService:     DETAIL → PROGRESS → ANNOTATIONS
   ↓  ShelfMergeService 两阶段合并
        阶段 1  PRIVACY_FIELDS（inShelf / sourceSecret / privacyCheckedAt）
        阶段 2  BASE_FIELDS
   ↓  repository
        EntryRepository.upsertFromShelfSync / mergeFromShelfSync   ← 唯一可写隐私三字段的入口
        EntryRepository.mergeFromSource                            ← 写隐私三字段 → 整单 VALIDATION_FAILED
        AnnotationRepository.upsert                                ← 只 upsert，绝不推断删除（DEC-009）
        StatsRepository.upsert + pruneToKeep(mode, 24)
        SyncRunRepository.update + markUnfinishedInterrupted（启动时把未完成标 INTERRUPTED）
   ↓  Halo CR 存储（7 个模型）
```

**关键不变量**：
- 私密/未知可见性**先算清**，再让内容进入任何下游（"隐私先行"）。
- 上游不可识别的回包 → `SyncProtocolException`，**绝不当作空书架**（否则会覆盖数据）。
- 组件失败分类：`NOT_CONFIGURED`/`AUTH_REQUIRED`/`UPGRADE_REQUIRED` 为致命，后续组件记 `SKIPPED` 而非假成功。

### 3.2 查询链（读取方向）

```
endpoint/QueryEndpoint（uc 组，requireOwner）
   ↓ query/*
        ShelfQueryService      书架：筛选 → 排序 → 稳定分页
        EntryDetailService     详情聚合 + 章节按需缓存（ChapterCache）
        AnnotationQueryService 划线/想法/书签分页
        NotebooksQueryService  笔记本概览（零出站，只用本地计数）
        StatsQueryService      统计（指定模式）
        DiscoveryService       搜索/推荐/相似（出站）+ catalogEntry（读上游落本地，不加入书架）
   ↓ PageTokenService（HMAC 不透明令牌，10min TTL，重启失效）
   ↓ ApiResponses（统一 envelope + no-store）
```

### 3.3 私人笔记链（永不公开）

```
endpoint/PrivateNoteEndpoint（uc 组，requireOwner，写操作 + CSRF）
   ↓ note/PrivateNoteService（expectedRevision 乐观锁，409 交用户，绝不自动重试）
   ↓ repository/NoteRepository
   ↓ YuejianPrivateNote（一条目最多一条，metadata.name = entryId）
导出：note/MarkdownExport（逐字 UTF-8 + 安全文件名 + Content-Disposition 防注入）
预览：note/MarkdownSafety（成熟解析器 → 严格白名单净化，不输出 img）
```

### 3.4 公开发布链（唯一对外出口）

```
主人：PublicationOwnerEndpoint（uc 组）
   POST /publication-previews       预览（算 sourceHash）
   POST /publications               创建（201）
   PUT  /publications/{id}          更新
   DELETE /publications/{id}        撤回（If-Match: "<十进制>"，204）
   GET  /publications               主人列表
   ↓ publication/PublicationService
   ↓ repository/PublicationRepository
   ↓ YuejianPublication（snapshot = 白名单快照，不是模型引用）
   ↓ repository/PublicationRepository
访客：PublicationPublicEndpoint（api 组，匿名，5 条只读路由）
   ↓ publication/PublicProjection  ← 唯一投影出口，逐字段构造，绝不序列化模型/spec/源引用/计数
```

### 3.5 配置链

```
Console（console.api 组，requireConsoleAccess）
   GET  /session   当前用户 + 绑定状态 + configured（真实凭据校验）
   GET  /status    网关状态、迁移状态、公开开关、上次成功同步
   PUT  /settings  六键白名单 + expectedRevision 乐观锁 + CSRF
   ↓ config/YuejianConfigService
   ↓ Halo ConfigMap `plugin-yuejian-config` 的 `basic` 键（JSON 字符串）
读路径容错（坏值忽略/回退默认 + WARN），写路径严格校验；拿不到 publicOrigin 时进入安全模式拒绝所有写。
```

### 3.6 展示链（尚未实现）

```
访客：主题模板 templates/yuejian.html（未创建）+ ui/src/reading（占位）
主人：同一页面按 session 探测切换能力（未实现）
   ↓ 公开端 api.（匿名）与主人端 uc.（需登录 + 主人）
```

---

## 4. API / 前后端边界

### 4.1 三组 API

| 组 | groupVersion | 门禁 | 路由数 |
|---|---|---|---|
| 公开 `api` | `api.yuejian.tuchuan.xyz/v1alpha1` | **无**（匿名可访问） | 5（全 GET） |
| 主人 `uc` | `uc.api.yuejian.tuchuan.xyz/v1alpha1` | 登录 + 主人（写操作另需 CSRF + Origin） | 21（其中写 7） |
| Console `console.api` | `console.api.yuejian.tuchuan.xyz/v1alpha1` | `requireConsoleAccess`（super-role / 精确角色） | 3（其中写 1） |

原始自定义模型 group `yuejian.tuchuan.xyz` **不开放任何权限**：`role-templates.yaml` 中没有任何规则指向它，匿名/普通用户对原始 CRUD 一律被拒，仅超管例外。

### 4.2 完整路由表（9 类 / 36 条；2026-10-24 T9 按当前代码更新）

| 类 | 组 | 组内路径 | 方法 | 主人门禁 | CSRF | 处理器 |
|---|---|---|---|---|---|---|
| `ConsoleEndpoint` | console.api | `/session` | GET | requireConsoleAccess | 否 | session(83) |
| `ConsoleEndpoint` | console.api | `/status` | GET | requireConsoleAccess | 否 | status(105) |
| `ConsoleEndpoint` | console.api | `/settings` | PUT | requireConsoleAccess | **是** | updateSettings(132) |
| `UserEndpoint` | uc | `/session` | GET | requireOwner | 否（签发 token） | session(46) |
| `QueryEndpoint` | uc | `/shelf` | GET | requireOwner | 否 | shelfList(97) |
| `QueryEndpoint` | uc | `/entries/{entryId}` | GET | requireOwner | 否 | entryDetailHandler(118) |
| `QueryEndpoint` | uc | `/entries/{entryId}/chapters` | GET | requireOwner | 否 | entryChapters(126) |
| `QueryEndpoint` | uc | `/entries/{entryId}/annotations` | GET | requireOwner | 否 | entryAnnotations(135) |
| `QueryEndpoint` | uc | `/notebooks` | GET | requireOwner | 否 | notebookList(148) |
| `QueryEndpoint` | uc | `/stats` | GET | requireOwner | 否 | statsCurrent(163) |
| `QueryEndpoint` | uc | `/search` | GET | requireOwner | 否 | search(174) |
| `QueryEndpoint` | uc | `/recommendations` | GET | requireOwner | 否 | recommendations(185) |
| `QueryEndpoint` | uc | `/similar/{entryId}` | GET | requireOwner | 否 | similar(194) |
| `QueryEndpoint` | uc | `/catalog-entries` | POST | requireOwner | **是** | catalogEntry(204) |
| `SyncRunsEndpoint` | uc | `/sync-runs` | POST | requireOwner | **是** | create(69) → 202+runId |
| `SyncRunsEndpoint` | uc | `/sync-runs/{runId}` | GET | requireOwner | 否 | get(84) |
| `PrivateNoteEndpoint` | uc | `/private-notes` | GET | requireOwner | 否 | list(70) |
| `PrivateNoteEndpoint` | uc | `/private-notes/{entryId}` | GET | requireOwner | 否 | get(85) |
| `PrivateNoteEndpoint` | uc | `/private-notes/{entryId}/export` | GET | requireOwner | 否 | export(95) |
| `PrivateNoteEndpoint` | uc | `/private-notes/{entryId}` | PUT | requireOwner | **是** | put(107) |
| `PrivateNoteEndpoint` | uc | `/private-notes/{entryId}` | DELETE | requireOwner | **是** | delete(128) |
| `PublicationOwnerEndpoint` | uc | `/publication-previews` | POST | requireOwner | **是** | preview(57) |
| `PublicationOwnerEndpoint` | uc | `/publications` | POST | requireOwner | **是** | create(65) → 201 |
| `PublicationOwnerEndpoint` | uc | `/publications/{id}` | PUT | requireOwner | **是** | update(78) |
| `PublicationOwnerEndpoint` | uc | `/publications/{id}` | DELETE | requireOwner | **是** | withdraw(93) → 204 |
| `PublicationOwnerEndpoint` | uc | `/publications` | GET | requireOwner | 否 | list(108) |
| `PublicationPublicEndpoint` | api | `/books` | GET | **无** | 否 | books(41) |
| `PublicationPublicEndpoint` | api | `/books/{publicationId}` | GET | **无** | 否 | book(71) |
| `PublicationPublicEndpoint` | api | `/books/{publicationId}/annotations` | GET | **无** | 否 | bookAnnotations(80) |
| `PublicationPublicEndpoint` | api | `/annotations` | GET | **无** | 否 | annotations(76) |
| `PublicationPublicEndpoint` | api | `/summaries` | GET | **无** | 否 | summaries(98) |

**9 条写路由全部同时带 CSRF 与主人门禁**（Console PUT /settings；Query POST /catalog-entries；SyncRuns POST /sync-runs；PrivateNote PUT+DELETE；PublicationOwner POST×2+PUT+DELETE）。

> URL 前缀说明：Halo 把 `groupVersion()` 挂载为 `/apis/{group}/{version}`；本工程代码内**无字面 URL 前缀**，属框架约定，**未在隔离实例上逐条验证**。

### 4.3 公共类型与 Schema

| 公共类型 | 位置 | 说明 |
|---|---|---|
| 响应封装 | `support/ApiEnvelope`（Ok / OkList / ListData / Meta / Failure / ErrorBody） | 时间一律 ISO-8601 UTC 字符串 |
| 错误码 | `support/ApiErrorCode` | 含计划外兜底码 `INTERNAL_ERROR` |
| 响应出口 | `support/ApiResponses.ok/okList/okStatus/failure/wrap` | 7/7 端点全部走它；逐响应显式 `Cache-Control: no-store`；未预期异常不输出堆栈/类名/DB 路径 |
| 契约文件 | `docs/openapi.yaml`（2,542 行 / 109,627 B，**31 path / 36 op / 58 schema / 258 `$ref` 零悬挂**；**2026-11-03 复测 2,562 行 / 111,280 B，计数不变**） | 前端唯一冻结基线；已由 B02/B10 补齐（2026-10-24 T9 实测更新） |
| 数据模型 | `docs/data-model.md`（18,555 B） | 已由 B01/B10 回填至当前实现（`GET O/sync-runs` 仍按 DEC-028 占位） |

**`docs/openapi.yaml` 的滞后情况（2026-10-09 实测，已修复；保留作历史记录）**：当时 31 条真实路由中只记录了 15 条，缺 16 条：

- 缺 `GET /uc…/sync-runs/{runId}`（只记了 POST）
- 完全缺 **私人笔记** 5 条（`/private-notes`、`/{entryId}`、`/{entryId}/export`、PUT、DELETE）
- 完全缺 **主人发布** 5 条（`/publication-previews`、`/publications` POST/GET、`/publications/{id}` PUT/DELETE）
- 完全缺 **公开组** 5 条（`api…/books`、`/books/{publicationId}`、`/books/{publicationId}/annotations`、`/annotations`、`/summaries`）

文件内 line 8-9 与 line 15 仍写着「发布、公开页属 T07—T10 **尚未实现**，此处不写占位定义」，而对应端点（`PublicationOwnerEndpoint` 9761 B、`PublicationPublicEndpoint` 5141 B、`publication/PublicationService` 27280 B）早已落盘。
→ **这是 Phase 0 / B02 必须最先处理的契约缺口**（见 `BRANCH_PLAN.md` B02、`CLEANUP_PLAN.md` C 类第 1 项）。

**其他已实测的文档数字偏差**：`docs/versions.md` line 29 写「`gradle.lockfile` 锁定，254 条」，实测 `wc -l` = **256**；`docs/progress.md` line 116 写「`support/` 9 个类」却同句列出 11 个类名，实际 `support/*.java` = **11 个**（881 行；T3 新增 `ExtensionLiveness`、T6.6 删除 `WhitelistMapper`，2026-10-24 实测仍为 11 个）。

### 4.4 前后端职责边界

| 责任 | 前端 | 后端 |
|---|---|---|
| 私密内容过滤 | **不承担**（前端隐藏不算安全） | `PublicProjection` 服务端白名单投影 |
| 权限判断 | 仅用于 UI 显隐 | `OwnerGuard` + `role-templates.yaml` 精确枚举 |
| 参数校验 | 提示性 | `Validations` 强校验，失败 400 不回显字段值 |
| 分页 | 传递不透明 token | `PageTokenService` 签发与校验 |
| 乐观锁 | 传递 revision 字符串 | `Revisions.requireMatches`，冲突 409 |
| 错误呈现 | 统一映射 | `ApiErrorCode` 单一来源 |

---

## 5. 公共模块

### 5.1 `support/`（11 类，零工程内依赖；2026-10-24 T9 实测仍为 11 类）

| 类 | 被引用（编译期 import 文件数） | 作用 |
|---|---|---|
| `YuejianApiException` | **27** | 全工程唯一业务错误词汇表（连 `weread/WereadException` 也转为它） |
| `ApiErrorCode` | 10 | 错误码枚举 + HTTP 状态 + retryable |
| `StableIds` | 7 | 稳定 ID（`e-`/`a-`/`s-`/`p-` + sha256 全 64 位小写十六进制） |
| `ApiResponses` | **7（7/7 端点）** | 统一响应封装与错误映射 |
| `Retries` | 7 | 乐观锁冲突重试（**禁用**于 Note/Publication） |
| `Revisions` | 6 | revision 十进制字符串互转与校验 |
| `BeanFields` | 5 | 极小 JavaBean 反射（缺失属性抛异常，不静默跳过） |
| `Validations` | 4 | 写接口字段校验（长度/枚举/范围/字节数） |
| `FieldMerge` | 2 | 按字段白名单合并（字段名写错直接抛） |
| `ApiEnvelope` | 1 | 仅被 `ApiResponses` 使用 |
| `WhitelistMapper`（**已删除**） | **0** | 原「全工程 0 引用、未接线」（技术债，`PROJECT_STATE.md` P7）。**已删除**（2026-10-23，T6.6，用户决定 4A；源码可从 `76e784f` 找回） |

### 5.2 `security/`（5 类）

| 类 | 被引用 | 作用 |
|---|---|---|
| `OwnerGuard` | 6 | 主人门禁 `requireOwner` / `requireConsoleAccess`（除公开端外全部端点） |
| `CsrfGuard` | 5 | 写请求 CSRF 校验（有写操作的 5 个端点） |
| `OriginPolicy`（接口）+ `config/ConfigOriginPolicy` | 4 | 期望 Origin 解析（`publicOrigin`，回退 Halo external-url） |
| `CsrfTokens` | 3 | 插件局部 token 签发/复用（多标签页复用不互踢） |
| `CurrentUser` | 1 | 仅 `OwnerGuard` 使用，不直接暴露给端点 |

### 5.3 根级

| 类 | 被引用 | 说明 |
|---|---|---|
| `YuejianConstants` | **28** | "上帝常量"：API group、HTTP 头名、各字段上限、缓存上限、保留条数、默认时区 |
| `YuejianPlugin` | 0（除自身） | Halo SPI 入口，零内聚，改它只影响生命周期 |

### 5.4 需要注意的公共面

- `support/` 一个包占据"被引用最多 Top 15"中的 **6 席**，是最高耦合中心。
- `YuejianConstants` 与 `YuejianApiException` 是**两个单点故障源**：前者 28 个文件引用，后者 31 个。
- **`support` 是唯一"可以被安全地大规模扩展"的包**（零反向依赖）；任何缩小其职责的重构都会波及全工程。

---

## 6. 高冲突区域

### 6.1 被引用最多 Top 15（共享核心）

| # | 文件 | 引用文件数 | 编译期 import 数 | 为什么是共享核心 |
|---|---|---|---|---|
| 1 | `…/support/YuejianApiException.java` | 31 | 27 | 全工程唯一业务错误词汇表 |
| 2 | `…/YuejianConstants.java` | 28 | 28 | 上帝常量，横跨所有层 |
| 3 | `…/support/ApiErrorCode.java` | 17 | 10 | 第二层错误契约 |
| 4 | `…/weread/WereadJson.java` | 16 | 15 | 唯一容错 JSON 读取器（15 个 dto 全依赖） |
| 5 | `…/model/YuejianEntry.java` | 15 | 14 | 核心聚合根，六层都读 |
| 6 | `…/model/YuejianState.java` | 12 | 8 | 单例状态 + 网关/迁移状态常量（被 weread 反向依赖） |
| 7 | `…/repository/EntryRepository.java` | 12 | 12 | 条目读写唯一闸门 |
| 8 | `…/support/StableIds.java` | 10 | 7 | 稳定 ID 契约（改了会改已入库对象名） |
| 9 | `…/model/YuejianSyncRun.java` | 9 | 7 | 批次状态机字面量共享 |
| 10 | `…/weread/WereadException.java` | 9 | – | 上游失败分类 → 组件成败判定依据 |
| 11 | `…/sync/ComponentOutcome.java` | 9 | – | 组件结果载体 |
| 12 | `…/weread/WereadApi.java` | 8 | 8 | 11 个上游 API 的类型化边界 |
| 13 | `…/sync/SyncComponent.java` | 8 | – | 组件名字面量契约（前端/文档依赖） |
| 14 | `…/support/Retries.java` | 7 | 7 | 6 个 repository + publication 使用 |
| 15 | `…/support/ApiResponses.java` | 7 | 7 | 出口收口点（7/7 端点） |
（紧随：`Revisions` 6、`YuejianConfigService` 6/7、`OwnerGuard` 6、`StateRepository` 7、`ShelfItem` 7）

### 6.2 不适合多个 Branch 同时修改的文件（单点文件清单）

| 文件 | 理由 |
|---|---|
| `Holo/docs/openapi.yaml` | 前后端共同契约；一处改动影响全部公开接口 |
| `Holo/docs/progress.md` | 全项目唯一进度台账 |
| `Holo/build.gradle`、`Holo/gradle.lockfile` | 单模块工程只有一个构建入口 |
| `Holo/src/main/resources/plugin.yaml` | 插件清单，`requires`/`settingName`/`configMapName` |
| `Holo/src/main/resources/extensions/settings.yaml` | Console 表单 schema，与 `PublicSettings` 白名单必须同步 |
| `Holo/src/main/resources/extensions/role-templates.yaml` | 权限模板，新增规则影响全部端点 |
| `Holo/src/main/java/xyz/tuchuan/yuejian/YuejianPlugin.java` | 插件生命周期，触碰全部模型注册 |
| `Holo/src/main/java/xyz/tuchuan/yuejian/YuejianConstants.java` | 28 个文件引用 |
| `Holo/src/main/java/xyz/tuchuan/yuejian/support/ApiResponses.java`、`ApiErrorCode.java`、`YuejianApiException.java` | 全部端点共享 |
| `Holo/src/main/java/xyz/tuchuan/yuejian/model/ModelSchemes.java` | 模型与索引注册唯一入口 |
| `Holo/src/main/java/xyz/tuchuan/yuejian/repository/EntryRepository.java` | 条目读写唯一闸门 + 隐私三字段专用入口 |
| `Holo/src/main/java/xyz/tuchuan/yuejian/endpoint/ConsoleEndpoint.java` | Console 三路由合一 |

### 6.3 高频修改文件（历史痕迹）

- `Holo/docs/progress.md`（101,825 B，每个任务都改，且已出现章节缺失/错序）
- `Holo/build.gradle` + `Holo/gradle.lockfile`（T05 加 Markdown 依赖时改过）
- `Holo/src/main/java/xyz/tuchuan/yuejian/support/ApiResponses.java`（T06 修上游错误映射时改过）
- `Holo/scripts/halo-test-*.sh`（每个任务都新增/修改验收脚本）

---

## 7. 应优先冻结的内容

并行开发前必须冻结（**Phase 0 / B02 的产出**，见 `BRANCH_PLAN.md`）：

| # | 冻结项 | 当前载体 | 为什么必须先冻结 |
|---|---|---|---|
| F1 | **API 契约**：三组前缀、31 条路由、方法、状态码 | `docs/openapi.yaml` | 前端（T08/T09）与全部验收脚本都依赖它 |
| F2 | **公开字段白名单** | `DEC-018` + `publication/PublicProjection` | 隐私红线；一旦放开无法收回 |
| F3 | **错误码表与 HTTP 映射** | `support/ApiErrorCode` + `DEC-016` | 前端错误处理与验收断言依赖 |
| F4 | **分页令牌语义** | `query/PageTokenService` | 前端分页与"重启失效"行为需一致预期 |
| F5 | **数据模型字段与语义**（七个模型） | `model/*` + `docs/data-model.md` | 字段语义变更 = 已入库数据失效 |
| F6 | **稳定 ID 算法** | `support/StableIds`（`DEC-007`） | 变更 = 数据重复 |
| F7 | **revision 字符串口径** | `support/Revisions`（`DEC-008`） | 前端精度与并发控制依赖 |
| F8 | **公共组件接口**：`ApiResponses`、`FieldMerge`、`Validations`、`OwnerGuard` 的签名 | `support/`、`security/` | 全部端点复用；签名变化波及全工程 |
| F9 | **配置格式**：ConfigMap `basic` 六键 + settings.yaml 表单 | `config/PublicSettings` + `extensions/settings.yaml` | 键集合变更属契约变更 |
| F10 | **权限模型**：两组角色模板 + 原始 group 封闭 | `extensions/role-templates.yaml` | 权限放宽是安全事件 |

**尚待裁定**（不得由整理过程擅自决定）：见 `DECISIONS.md` §E（Q1—Q7），其中 Q1（`OkShelfPage` 字段）与 Q2（发布状态机归属）直接影响 F1 的冻结结果。

---

## 8. 架构层面的已知风险

| # | 风险 | 说明 |
|---|---|---|
| R1 | **`YuejianConstants` 是上帝类** | 28 个文件引用，横跨所有层；任何新增常量都往这里塞会造成持续耦合。建议后续按用途拆分（API/上限/缓存/时区），但**属重构，不在本轮范围**。 |
| R2 | **两处非自然依赖边** | `weread → config`、`weread → model`；改配置层或 `YuejianState` 常量名会波及上游客户端。 |
| R3 | ~~**`WhitelistMapper` 未接线**~~ **已解决** | 原记：`support/WhitelistMapper.java`（50 行）零代码引用、无 Bean 注解，公开投影走 `PublicProjection` 显式逐字段赋值，职责重叠。**处置：已删除**（2026-10-23，用户决定 4A，T6.6；源码可从 `76e784f` 找回）。 |
| R4 | ~~**`RequestCoalescer` 未接线**~~ **已解决** | 原记：`sync/RequestCoalescer.java`（40 行）零代码引用、无 Bean 注解，而 DEC-015 把「请求合并」写成已确定决策。**处置：已删除**（2026-10-23，用户决定 4A，T6.6；源码可从 `76e784f` 找回），并在 `DECISIONS.md` 的 DEC-015 下追加了带日期的补充说明（请求合并未落地）。互斥 `SyncMutex` 与三重门禁不受影响。 |
| R5 | ~~**`docs/openapi.yaml` 与实现脱节 16 条路由**~~ **已解决** | B02/B10 已补齐为 31 path / 36 op / 58 schema（258 `$ref` 零悬挂）；2026-10-24 T9 实测确认，本表 §4.3 已同步。 |
| R6 | ~~**`docs/data-model.md` 停留在 T02**~~ **已解决** | B01/B10 已回填至当前实现（2026-10-24 实测 18,555 B；§6 由 B10 更新）；T9 已核对。 |
| R7 | **发布链未验收** | `publication/` 是唯一的对外写路径，也是最需要独立安全审查的部分。 |
| R8 | **索引驱动的真实查询性能未验证** | 只验证过"注册成功 + 启动建索引"，未验证真实查询性能与排序分页。 |
| R9 | **同步互斥是 JVM 内单例** | `SyncMutex` 与 `SourceVisibilityGate` 都是实例内开关，**不跨实例**；Halo 若多实例部署会失效。**当前未验证**。 |
