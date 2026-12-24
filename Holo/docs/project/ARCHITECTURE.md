# 架构总览 — 阅间（Yuejian）

> 最后核实：2026-12-24；代码基线 `79ae16e`（当前 `main`）。本文是对当前源码的定位性说明；细节字段看 `../data-model.md`，接口契约看 `../openapi.yaml`，行为决策看 `DECISIONS.md`。历史版本见 `archive/ARCHITECTURE_2026-10-09.md`。

## 1. 运行形态与技术栈

- **形态**：Halo 2.26.1 的 JAR 插件（`plugin.yaml`: `metadata.name=plugin-yuejian`，`requires >=2.26.1`），同时打包 Console 管理端和 Reading 前台资源；不是独立服务，不引入外部数据库、消息队列、缓存服务或额外后台进程。
- **后端**：Java 21，Gradle 9.4 Wrapper，Halo DevTools 0.8.0 仅作本地调试依赖；Spring WebFlux/Reactor（`Mono`/`Flux`），Halo 自定义模型 API（`ReactiveExtensionClient`/`SchemeManager`）、`CustomEndpoint`、Thymeleaf 模板、Halo RBAC/Security、ConfigMap、Secret、ReverseProxy。
- **编译/运行矩阵**：用 `run.halo.tools.platform:plugin:2.26.0`、`run.halo.app:api:2.26.0` 编译（`compileOnly`/测试），在官方 Halo 2.26.1 上实测运行。Halo 2.26.2+ 不在已验证范围（DEC-005）。
- **前端**：Vue 3.5.43 + TypeScript 6.0.3 + Vite 8.3.3，`@halo-dev/ui-plugin-bundler-kit 2.26.0` 构建 Console ESM；Reading 用 `vite.reading.config.ts` 构建单 JS/CSS；测试 Vitest 5.0.3、oxlint 1.87.0；没有独立运行时 Node 服务。
- **外部依赖**：微信读书网关 `https://i.weread.qq.com/api/agent/gateway`（官方 Skill 协议 1.0.6，11 个 `api_name`）；插件自带 jsoup 1.23.1（`implementation`）与 commonmark 0.27.1；测试用 H2（隔离实例），生产由 Halo 自身存储承载。

## 2. 目录与代码入口

```text
Holo/                              # Gradle 工程根
├── build.gradle                   # 依赖、双前端产物复制、静态资源哈希、JAR 规范化
├── src/main/java/xyz/tuchuan/yuejian/
│   ├── YuejianPlugin.java         # 插件入口：start 注册/启动，stop 停运行期+注销 Scheme
│   ├── YuejianConstants.java      # 跨模块常量（API group、字段名、上限、版本）
│   ├── model/                     # 8 个 Halo CR 模型 + ModelSchemes 注册/索引
│   ├── repository/                # 模型读写、字段白名单、版本检查、墓碑写保护
│   ├── weread/ + weread/dto/      # 网关客户端、凭据、限速、容错 JSON、11 个 DTO
│   ├── sync/                      # 作业编排、互斥、定时、合并、进度/笔记/统计、缓存
│   ├── query/                     # 主人查询、章节/统计/发现、HMAC 分页
│   ├── note/                      # 私人笔记、HTML 安全/导出、私有媒体
│   ├── publication/               # 发布状态机、白名单公开投影
│   ├── backup/                    # JSON 备份包导出/解析/补缺恢复
│   ├── migration/                 # schema 状态机、v1/v2 步骤、Markdown→HTML 迁移
│   ├── gc/                        # 启动清扫遗留墓碑
│   ├── config/                    # 六键配置、时区解析、安全模式、Origin 解析
│   ├── security/                  # OwnerGuard、CSRF/Origin、当前用户
│   ├── support/                   # 响应封装、错误码、稳定 ID、revision、校验、重试
│   └── endpoint/                  # 9 个 HTTP/页面端点类（见 §5）
├── src/main/resources/
│   ├── plugin.yaml                # 插件清单、setting/configMap 名
│   ├── extensions/                # settings.yaml、role-templates.yaml、reading-assets.yaml
│   └── templates/yuejian.html     # /reading 页面壳（套 layout 契约、挂载前端）
├── ui/src/{console,reading,shared}/ + ui/tests/
├── scripts/                       # local-env、隔离实例启停/API、验收脚本
├── theme-adapter/jyf/             # Jyf 2.0.10 最小布局补丁与兼容性记录
└── docs/                          # 本目录（现行文档 + archive/ + openapi 切片历史）
```

调试/运行命令见 `DEVELOPMENT.md` 与 `../runbook.md`；不要只看历史文档里的旧行号（代码会变）。

## 3. 后端模块职责

| 包 | 关键类（入口） | 职责与边界 |
|---|---|---|
| 根 | `YuejianPlugin`、`YuejianConstants` | 生命周期：`start()` 注册 8 个模型、启动同步循环、异步初始化/迁移、延迟启动墓碑清扫；`stop()` 先停运行期/取消在途作业/清缓存，再注销模型（**不删数据**）。常量集中管理 API group、字段上限、保留数量等。 |
| `model` | `YuejianEntry`、`YuejianPrivateNote`、`YuejianMedia`、`YuejianAnnotation`、`YuejianReadingStats`、`YuejianPublication`、`YuejianSyncRun`、`YuejianState`、`ModelSchemes` | 纯数据模型 + `@GVK`；`ModelSchemes` 是注册/索引唯一入口（只索引查询字段，nullable 显式声明）。`metadata.version` 为 Halo 乐观锁 revision。 |
| `repository` | `EntryRepository`、`NoteRepository`、`AnnotationRepository`、`StatsRepository`、`PublicationRepository`、`SyncRunRepository`、`StateRepository`、`TombstoneAwareWriter` | 读写闸门：字段白名单合并、版本检查、保留策略；`EntryRepository` 区分完整书架同步入口与其它来源入口，隐私三字段只有前者可写；`NoteRepository` 保存 HTML 净化、期望 revision；`TombstoneAwareWriter` 对删除中对象做 nudge/等待/复活熔断。 |
| `weread` | `WereadGateway`、`WereadGatewayClient`、`WereadApi`、`WereadCredentials`、`WereadException`、`WereadRateLimiter`、`WereadJson`、`Units`、`CursorPager`、DTO | 固定网关地址、安全 WebClient（过滤 loopback/私网等）、协议参数平铺、`skill_version=1.0.6`；响应超时 15s、单操作 40s、最多 2 次可重试、429 冷却、8MiB 上限、升级分级处理；凭据从 Halo Secret 读取；错误分类到 `ApiErrorCode`。 |
| `sync` | `SyncRuntime`、`SyncRunService`、`SyncMutex`、`LibrarySyncService`、`BookSyncService`、`ShelfMergeService`、`ProgressRefreshService`、`NotebooksSyncService`、`AnnotationSyncService`、`StatsSyncService`、`ScheduledSyncRunner`、`SourceVisibilityGate`、`ChapterCache`、`BoundedTtlCache`、`StatsPeriod`、`ReadingState` | 作业生命周期与互斥/同请求复用；整库顺序 SHELF→PROGRESS→NOTEBOOKS→STATS（60min 预算）；单书 DETAIL→PROGRESS→ANNOTATIONS；同步期间门禁关闭；书架的完整性/隐私字段写入；统计周期按配置时区；章节缓存 TTL；`UPSERT_ONLY`。 |
| `query` | `ShelfQueryService`、`EntryDetailService`、`AnnotationQueryService`、`NotebooksQueryService`、`StatsQueryService`、`DiscoveryService`、`PageTokenService` | 主人读路径；HMAC-SHA256 不透明分页令牌（10 分钟 TTL、绑定 owner/kind/条件、重启失效）；发现走真实上游，不自动入库；`catalog-entries` 显式落库。 |
| `note` | `PrivateNoteService`、`HtmlSafety`、`MarkdownSafety`、`HtmlExport`、`PrivateMediaService` | 私人笔记唯一真身 HTML；`HtmlSafety.sanitize` 为保存/迁移/旧备份导入统一净化入口；`PrivateMediaService` 校验 PNG/JPEG、按 SHA-256 存私有目录并校所有权/完整性；HTML 导出重写链接参数，不含私有图片内嵌。 |
| `publication` | `PublicationService`、`PublicProjection` | 发布预览/创建/更新/撤回、状态机与阻断规则；公开查询只用 `PublicProjection` 白名单逐字段构造，支持列表/详情/父书下的摘录/全部摘录/统计摘要；门禁与 24h 新鲜度在分页前过滤。 |
| `backup` | `BackupService`、`BackupPackage`、`BackupStatus`、`RestoreReport` | 七模型+配置导出、JSON 校验和/格式校验、只补缺恢复、笔记保留原因报告、恢复后重置私密姿态；不读 Secret、不含 Media。 |
| `migration` | `YuejianInitializer`、`YuejianMigrator`、`BaselineSchemaV1Step`、`SchemaV2Step`、`NoteHtmlMigration` | 异步幂等初始化、未完成同步记录标 INTERRUPTED、schema v1→v2 状态机、笔记迁移报告与阻断；降级 fail-closed。 |
| `gc` | `StartupTombstoneSweeper` | 启动后延迟清扫本插件模型遗留墓碑（nudge + 复活防御），有限流；依赖 `TombstoneAwareWriter`。 |
| `config` | `PublicSettings`、`YuejianConfigService`、`YuejianZoneResolver`、`SafeMode`、`ConfigOriginPolicy` | ConfigMap `basic` 六键白名单、缺省/严格写校验、期望 revision 乐观锁；时区解析；安全模式属性 `yuejian.safe-mode`（不可识别值 fail-closed 视作开启）；Origin 只认配置值/Halo external-url，不从 Host/转发头推导。 |
| `security` | `OwnerGuard`、`CsrfGuard`、`CsrfTokens`、`OriginPolicy`、`CurrentUser` | O 端点：登录用户必须等于绑定主人；C 端点：已绑定只允许主人，未绑定只允许超管初始化；写请求校验 JSON/multipart 类型、Cookie+Origin、`X-Yuejian-CSRF` 会话 token（恒定时间比较）。 |
| `support` | `ApiResponses`、`ApiResponses.wrap`、`ApiErrorCode`、`YuejianApiException`、`StableIds`、`Revisions`、`Validations`、`FieldMerge`、`Retries`、`ExtensionLiveness` | 统一响应/异常映射/`Cache-Control: no-store`；24 个错误码（含 `INTERNAL_ERROR` 兜底）；sha256 稳定 ID；revision 字符串；字段白名单合并；仓库重试（笔记/发布排除）；墓碑过滤。 |
| `endpoint` | 见 §5 | 端点“薄”：门禁 + 参数 + 调用服务 + 统一响应；业务规则在 L3 服务里。 |

**跨包注意点**：`weread` 为避免复制常量而依赖 `config/YuejianConfigService` 和 `model/YuejianState` 常量（非自然但非循环）；`YuejianConstants`、`ApiResponses`、`YuejianApiException` 被广泛引用，是单点改动源；`support` 不反向依赖业务包。改共享签名/常量前按 `DECISIONS.md` 的提示与测试影响面评估。

## 4. 数据持久化与一致性

- **模型注册**：8 个 CR 全部在运行时由 `ModelSchemes.registerAll()` 注册；`extensions/` 下没有模型 YAML。注销 Scheme 不删数据；Halo CR API 原始 group 不向 anonymous/authenticated 授权（仅超管例外）。
- **ID/revision**：条目 `e-`、划线/想法 `a-`、统计 `s-`、发布 `p-` 由 `StableIds` 的 sha256 派生；私人笔记 name=entryId；媒体 `med_<32hex>`；单例 State `main`。revision 一律十进制字符串（`Revisions.of`），写入用 `If-Match`/`expectedRevision`，**不允许 JS number 精度丢失**。
- **不可变约束**：不要改 ID 算法、已有模型 group/version、稳定名称；不要绕过 `EntryRepository` 写隐私字段；不要删除 `legacyMarkdown` 备份/读取兼容路径。完整字段见 `../data-model.md`。
- **配置/密钥**：插件设置存 ConfigMap `plugin-yuejian-config` 的 `basic` 键，只允许 `publicOrigin/timeZone/secretName/syncEnabled/syncIntervalHours/publicEnabled` 六键；Secret 名必须以 `yuejian-` 开头；Key 由 `POST C/credential-secret` 写进固定 Secret `yuejian-weread`（`apiKey` 字段），只回传布尔/状态，不打印 Key。
- **状态恢复**：启动时未完成同步 `QUEUED/RUNNING` → `INTERRUPTED`；迁移升级只增量并可续跑；备份恢复丢弃包内 schemaVersion，由迁移器重新确认；墓碑读过滤 + 写保护 + 启动清扫三层。
- **缓存**：章节缓存 `ChapterCache`/`BoundedTtlCache`（TTL 24h、每本 10,000 章、总 16 MiB）为进程内；分页 HMAC key 为进程内随机；这些都不是跨实例共享状态。

## 5. HTTP 接口与前后端边界

Halo 把 `GroupVersion() + "/v1alpha1"` 挂到 `/apis/<group>/v1alpha1`。共 **37 条 API 路由** + **1 条页面路由**：

| 组 | 前缀 | 门禁 | 路由数 | 端点类 |
|---|---|---|---|---|
| 公开 P | `/apis/api.yuejian.tuchuan.xyz/v1alpha1` | 匿名只读；唯一出口 `PublicProjection` | 5 读（`books`、`books/{id}`、其 `annotations`、`annotations`、`summaries`） | `PublicationPublicEndpoint` |
| 主人 O | `/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1` | Halo RBAC + `OwnerGuard`；写另需 CSRF+Origin | 25 = 16 读 + 9 写 | `UserEndpoint`(1)、`QueryEndpoint`(10: 9 读+1 写)、`SyncRunsEndpoint`(2: 1 读+1 写)、`PrivateNoteEndpoint`(7: 4 读+3 写)、`PublicationOwnerEndpoint`(5: 1 读+4 写) |
| Console C | `/apis/console.api.yuejian.tuchuan.xyz/v1alpha1` | `OwnerGuard.requireConsoleAccess`；写另需 CSRF+Origin | 7 = 3 读 + 4 写 | `ConsoleEndpoint`(6: 3 读+3 写)、`CredentialEndpoint`(1 写) |
| 页面 | `GET /reading` | 无（模板不含业务数据，前端探测身份） | 1 | `ReadingPageEndpoint`（返回 `plugin:plugin-yuejian:yuejian` 模板，`no-store`） |

- **写路由共 13 条**：C `PUT /settings`、`POST /backups/export`、`POST /backups/restore`、`POST /credential-secret`；O `POST /catalog-entries`、`POST /sync-runs`、`PUT/DELETE /private-notes/{entryId}`、`POST /private-notes/{entryId}/images`、`POST /publication-previews`、`POST /publications`、`PUT/DELETE /publications/{id}`。全部同时验 `X-Yuejian-CSRF` + Origin；图片上传用 multipart，其余有 body 的写只收 JSON。
- **占位**：`openapi.yaml` 有 `GET O/sync-runs`（列表）占位，但源码没有该路由（`SyncRunsEndpoint` 只有 POST 和 GET `/{runId}`）；不要按可用端点调用（DEC-028）。`openapi.yaml` 当前 33 paths / 38 operations（37 真实+1 占位）。前端 /reading 页面不进 OpenAPI。
- **响应/错误**：统一 `ApiEnvelope`/`Failure`，时间 ISO-8601 UTC；成功/错误响应 `Cache-Control: no-store`；未知异常映射 `INTERNAL_ERROR`，不泄堆栈/类名/路径；未登录访问 `/apis/**` 由 Halo 返回 302 到登录页（不是 401）。
- **前端职责**：`ui/src/reading` 用 `main.ts` 挂载模板；`shared/session.ts:probeReadingIdentity` 是唯一身份来源（只调 `GET O/session`，失败/超时按访客）；`shared/http.ts` 有 `RequestSequencer`（AbortController+序号）与 60 秒超时；`features/loadable.ts` 统一 loading/empty/error/ready；`shared/api.ts`/`contract.ts` 是 API 客户端与契约类型。`ui/src/console` 负责设置/状态/私人笔记富文本/图片上传；Console 编辑器通过 `ExtensionsKit.customExtensions` 注入受限 `yuejianImage` 节点，禁用宿主 image/figure/upload 等会产不安全内容的扩展。`ui/src/reading/features/annotations-page.ts` 已按 UX-04 收敛为只读，`publication.ts`/`publication-confirm-panel.ts` 仍被 stats-page 共用。
- 安全边界：前端隐藏不是权限控制；服务端 `OwnerGuard`/Halo RBAC 是第一层，`PublicProjection` 与字段白名单是公开边界；HTML 净化只在服务端判定；私有媒体不走公开附件/`/upload/**`；外部图片只是浏览器直接请求第三方（隐私边界见 KNOWN_LIMITATIONS KL-004）。

## 6. 主题与前台装配

- `src/main/resources/templates/yuejian.html` 以 Halo `layout :: html(head, content)` 契约复用站点主题页头/页脚；`reading-assets.yaml` 的 ReverseProxy 将 `/plugins/plugin-yuejian/assets/reading/**` 映射到 JAR 内 `static/reading/**`；模板中的 `?v=@readingAssetsHash@` 由 Gradle 对 `ui/build/dist-reading/yuejian-reading.js` + `.css` 计算 SHA-256 注入（内容未变重建相同，内容变则自动失效浏览器强缓存）。
- `ui-plugin-bundler-kit` 为 Console 产 `ui-plugin.json` + 带哈希的 ESM 入口；两条前端构建必须先于 Gradle `build`。
- Jyf 2.0.10 根目录无 `templates/layout.html`，所以 `theme-adapter/jyf/patches/layout.html` 是**主题侧**新增的最小桥接（非插件 JAR 内置；由部署者应用到主题并记录哈希）。当前本地 18090 实装记录是仅应用 `layout.html`、未应用 `nav-entry.html`（主菜单已有「阅间」→ `/reading`），详细证据/风险见 `Holo/theme-adapter/jyf/PATCH.md` 与 `compatibility.md`。第三方主题升级会覆盖该补丁，必须复测；插件禁用时主菜单的「阅间」不会自动消失（死链，NOT_RUN 风险）。
- `/reading` 样式作用域在 `.yuejian-root`；主色取 `var(--link-color)`（Jyf 变量优先，2026-11-17 用户口径）；不要全局 reset 或改宿主模板。

## 7. 运行/部署边界与已知架构风险

- **本地隔离实例**：`Holo/.local/halo-2.26.1/`，本机仅 `127.0.0.1:18090`、独立 H2、随机管理员口令；具体见 `../runbook.md`。**生产（历史 8090 / `halo.service` / Tunnel）不在本仓库自动部署范围**，所有者需另行授权并备份。
- **单实例假设**：`SyncMutex`、`SourceVisibilityGate`、`PageTokenService` 的 HMAC key、`WereadGatewayClient.upgradeWarning`、`TombstoneAwareWriter.nudgeEnabled` 均在 JVM 内；Halo 多副本部署会共享 DB 但不共享这些状态，可能并发同步/门禁不一致/令牌不通用。当前未验证集群模式；若未来多实例，必须改为分布式协调后再宣称支持。
- **性能未验证**：`ShelfQueryService` 目前加载后内存排序/切片（`entries.listAll` + `safeSlice`），索引存在但大数据量/真实分页性能未测（旧风险 R8 仍成立）；`PageTokenService` 分页算法等需在真实数据上压测。
- **高耦合文件**：`Holo/src/main/resources/extensions/role-templates.yaml`、`settings.yaml`、`plugin.yaml`、`Holo/build.gradle`、`gradle.lockfile`、`Holo/docs/openapi.yaml`、`YuejianConstants.java`、`YuejianPlugin.java`、`ModelSchemes.java`、`EntryRepository.java`、`ApiResponses.java`/`ApiErrorCode.java`、`ConsoleEndpoint.java`、`PrivateNoteEndpoint.java` 等。改前先读决策与测试，不要多路并发覆盖同一文件（本项目当前无活动分支/worktree）。
- 其余实际缺陷/技术债/未验证项集中在 `KNOWN_ISSUES.md` 和 `KNOWN_LIMITATIONS.md`；不要从历史 ARCHITECTURE 的“风险已解决”推定当前无风险。
