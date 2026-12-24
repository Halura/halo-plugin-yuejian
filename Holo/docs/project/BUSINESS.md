# 业务与产品说明 — 阅间（Yuejian）

> 依据：源码、`Holo/docs/openapi.yaml`、`data-model.md`、`project/DECISIONS.md` 与用户历史决定（已从本地记忆/会话归档核对，不依赖其运行）。
> 状态标记：已实现/已定；已实现未单独验证；待用户决定。不要把这页当作需求扩张清单。

## 1. 定位与边界

- **一句话**：给个人 Halo 博客用的微信读书个人阅读档案插件——把书架、阅读进度、划线/想法、私人笔记和阅读统计收进自己的站点，**默认全私密，只把主人逐项选择的内容公开给访客**。
- **目标用户/场景**：只有一个 Halo 博客和一个微信读书账号的个人站长；站长在 Console 绑定凭据、同步和管理内容；访客在博客的 `/reading` 阅读已公开的档案。
- **要解决的问题**：阅读数据散落在微信读书；博客需要原生、贴主题的私人阅读档案与可控的公开分享，而不是把全部数据贴进公开文章或前端硬藏。
- **业务边界**：只读单向同步（不向微信读书回写）；单账号/单主人/绑定不可换；不提供多租户、社交、订阅、评论、全文搜索外的站内发布系统。
- **成熟度**：`1.0.0-alpha.1`。核心功能已实现并在本地隔离 Halo 2.26.1 上做过真实账号/公开闭环验证；**生产环境尚未部署**，见 `STATUS.md`。

## 2. 核心功能与职责

| 模块 | 用户能看到什么 | 实现落点 |
|---|---|---|
| 凭据绑定/轮换 | Console 设置微信读书 API Key（写入 Halo Secret，不回显）；更换 Key | `endpoint/CredentialEndpoint.java`、`weread/WereadCredentials.java`、`extensions/settings.yaml` |
| 同步 | 手动触发整库/单书同步，定时自动同步；进度、划线/想法、书评、统计 | `sync/`、`weread/`、`endpoint/SyncRunsEndpoint.java` |
| 书架/查询 | Console 与 `/reading` 主人视图看书架、详情、目录、划线/想法、笔记本、统计、发现 | `query/`、`endpoint/QueryEndpoint.java`、`ui/src/reading/` |
| 私人笔记 | 每本书一条私人笔记；Console 富文本编辑、HTML 安全导出；`/reading` 只读 | `note/`、`endpoint/PrivateNoteEndpoint.java`、`ui/src/console/PrivateNoteEditor.vue` |
| 私人图片 | 笔记内可放 PNG/JPEG 本地上传图（私有存储）或 http/https 外链 | `note/PrivateMediaService.java`、`model/YuejianMedia.java`、`PrivateNoteEndpoint` 2 条图片路由 |
| 主动公开 | 对书籍、划线/想法、统计预览后发布/更新/撤回；访客只看公开副本 | `publication/`、`endpoint/Publication*Endpoint.java` |
| 备份/迁移 | Console 导出/恢复数据包；库结构 v2 自动迁移 | `backup/`、`migration/`、`endpoint/ConsoleEndpoint.java` |
| 主题适配 | `/reading` 套用站点导航/页脚，样式隔离在 `.yuejian-root` | `ReadingPageEndpoint.java`、`templates/yuejian.html`、`theme-adapter/jyf/` |

## 3. 用户操作路径

### 3.1 站长首次配置（Console）

1. 安装并启用插件（要求 Halo `>=2.26.1`；主人账号必须是 Halo **超级管理员**，DEC-029）。
2. 打开 Console 插件设置：确认 `publicOrigin`（写请求 Origin 基准；留空回退 Halo external-url，两者都没有时进入安全模式拒绝写）、`timeZone`（默认 `Asia/Shanghai`）、自动同步开关（默认关）、公开开关（默认关）。
3. 在 Console 用「代建/轮换凭据」提交微信读书 API Key，插件写固定名 `yuejian-weread` 的 Halo Secret 并让配置指向它（`secretName` 必须以 `yuejian-` 开头）。
4. 手动触发一次整库同步；完整书架同步成功后才会写 `lastSuccessfulShelfAt` / `sourceVisibilityReady=true`，此后定时同步才可能运行。
5. 需要公开时再打开公开开关，在 Console 对单本书/划线或想法/统计执行「预览 → 确认」发布；可随时撤回。

### 3.2 站长日常路径

- **同步**：手动同步书架（`POST O/sync-runs`，`kind=LIBRARY`）或单书（`kind=BOOK`，只允许 `DETAIL/PROGRESS/ANNOTATIONS`）。作业立即返回 `202 + runId`，通过 `GET O/sync-runs/{runId}` 查询。重复提交同一运行请求会复用同一个 `runId`；不同作业占用时返回 409 `SYNC_BUSY`。
- **读数据**：Console 可读完整书架、条目、章节、划线/想法、笔记本、当前周期统计、搜索/推荐/相似；发现动作只读上游，不自动加入书架，只有显式 `POST O/catalog-entries` 才落库为条目。
- **记笔记**：从 Console 私人笔记编辑器选书/条目，编辑 HTML 正文/标题并保存；冲突 409 时由用户决定重试/重新载入，不自动覆盖。`/reading` 前台只读，不提供编辑或导出按钮。
- **公开**：先预览（算 `sourceHash`、确认当前可发布），再提交发布；更新/撤回需带当前 revision。撤回是改状态并让访客不可见（`WITHDRAWN`），不是删除历史记录。
- **备份**：Console 导出 `yuejian-backup` JSON 数据包（7 个模型 = Entry/PrivateNote/Annotation/ReadingStats/Publication/SyncRun/State + 六键配置，不含 Secret/Key、不含媒体）；恢复只补缺不覆盖现有记录，并把实例强制带回私密姿态。

### 3.3 访客路径（`/reading`）

- 未登录/非主人：只有 3 个标签——书架、摘录与想法、阅读足迹；只调用 5 条公开匿名只读 API，只会看到主人主动发布且当前仍满足可见性门禁的内容。
- 身份由前端请求 `GET O/session` 探测：探测完成前只渲染访客标签；失败按访客处理（fail-closed）；确认主人后才切到 5 个标签（书架/私人笔记/划线与想法/阅读足迹/发现）和写操作能力。
- 书籍卡片点击打开新标签页的详情路由（`/reading?tab=shelf&entry=<entryId>` 或 `&publication=<publicationId>`）；也可从公共页面进入。
- 已知产品行为（KL-003）：如果超过 24 小时没有成功完成完整书架同步，公开投影门禁过期，访客会看到空书架/空内容，直至真实同步恢复。这是防过期数据外泄的既有设计，不是丢数据。

```mermaid
flowchart LR
  A[微信读书网关] -->|11 个 api_name 只读拉取| B[weread 适配层]
  B --> C[sync 同步组件]
  C --> D[(Halo CR / ConfigMap / Secret)]
  D --> E[query 主人查询]
  D --> F[publication 白名单投影]
  E --> G[Console 管理端]
  E --> H[/reading 主人视图/]
  F --> I[/reading 访客视图 5 条公开只读 API/]
  D --> J[note 私人笔记/私有媒体]
  J --> G
```

## 4. 关键业务流程与规则

### 4.1 同步

- **整库（LIBRARY）顺序**：先关闭来源可见门禁并落库 `sourceVisibilityReady=false` → 拉 `/shelf/sync` 完整合并书架（缺失书目标记移出，不删笔记）→ 仅当书架完整成功才写成功时间/计数/`sourceVisibilityReady=true`/`gatewayState=READY` 并开门禁 → 再依次 PROGRESS（24h 新鲜度）、NOTEBOOKS、STATS（60 分钟总预算；致命上游错误后剩余组件记 SKIPPED）。
- **单书（BOOK）**：`DETAIL`（`/book/info` 写基础字段、目录缓存）→ `PROGRESS`（上游进度/读完状态）→ `ANNOTATIONS`（划线/想法）。不允许 `SHELF/NOTEBOOKS/STATS`。
- **`UPSERT_ONLY`（DEC-009）**：划线/想法同步只 upsert，**不推断上游删除**；`sourcePresent` 等字段不能当成已核实删除。书架完整性有明确结构校验，未知回包按协议错误处理，绝不当空书架覆盖。
- **隐私先行（DEC-010）**：完整书架同步是唯一能写 `inShelf`/`sourceSecret`/`privacyCheckedAt` 的路径；其它入口命中这三个字段则整单失败。
- **状态与错误**：`YuejianSyncRun.state ∈ QUEUED/RUNNING/SUCCEEDED/PARTIAL/FAILED/INTERRUPTED`；插件重启把未完成作业标为 `INTERRUPTED`。致命错误（未配置凭据、需要重新认证、需要升级 Skill）让后续组件 `SKIPPED`；瞬时错误不写死 gatewayState。
- **微信读书协议升级（CCP-SK106-01/02/03）**：协议版本目前 `1.0.6`。回包 `upgrade_info` 若还带可用业务数据，只告警（WARN + 内存 `upgradeWarning` 进 Console 状态），继续用该回包；无可用数据或 `errcode ≠ 0` 才进入硬闩锁 `UPGRADE_REQUIRED`，后续出站停止，需升级插件/重启清闩锁。`search/recommend/similar` 的 1.0.6 `context` 参数对服务端集成可省略，实测网关接受。
- **定时同步**：每 60 秒自查；需同时满足「开关开 + 上次完整书架成功时间非空 + 到间隔（1—168 小时，默认 6）+ 无进行中作业」；启动失败冷却 30 分钟；安全模式下强制不开工。

### 4.2 私人笔记与图片

- 一条目最多一条笔记，Halo 模型 `YuejianPrivateNote` 的 `metadata.name = entryId`；标题 ≤120 字符，正文上限 **512 KiB UTF-8**（`bodyHtml`，`NOTE_HTML_MAX_BYTES = 4 × 128 KiB`），超限 413；`bodyFormat` 恒为 `HTML`。
- **HTML 是唯一真身**（DEC-030）；`legacyMarkdown` 只在迁移时冻结，用于回滚/备份，任何读取/导出接口都不返回它；旧客户端提交 `markdown` 会被 400 拒绝。
- **安全**：保存、迁移、旧备份导入三条路径都必须过 `HtmlSafety.sanitize`（jsoup Safelist 收紧；禁脚本/样式/事件属性/危险协议，链接只允许 http/https 并补 `rel="nofollow noopener"`）；旧 Markdown 迁移走 commonmark + 白名单，迁移时移除 `<img>`。
- **并发**：保存按 `expectedRevision` 乐观锁；409 回来后前端保留用户输入并让用户处理（重新载入/重试/明确覆盖），不自动覆盖。删除中/墓碑保护另返回 409 文案；墓碑写保护见 §4.6。
- **图片（DEC-032）**：只允许真实 PNG/JPEG（按内容识别并完整解码）；单张 ≤5 MiB、每边 ≤4096 像素、总像素 ≤16,000,000；外链只允许 http/https、服务端不抓取/不代理。本地图片存 `<plugins>/data/plugin-yuejian/media/<sha256 前2位>/<sha256>.bin`，仅主人通过 `GET O/private-notes/{entryId}/images/{mediaId}` 读取（校验条目归属/文件长度/SHA-256，响应带 `private, no-store`、`nosniff`、CSP sandbox、`X-Frame-Options: DENY`），**绝不写公开附件库**。
- **导出与灾难边界**：`GET O/private-notes/{entryId}/export` 输出单文件 HTML（`text/html; charset=UTF-8`，带 `nosniff`），保留安全外链但**不内嵌私人图片**；Reading 前台无导出按钮（DEC-031），后端/共享客户端能力保留。备份不含 `YuejianMedia` 记录与图片文件，恢复正文引用会保留但图片不在包内；首版无删除/GC，可能留孤儿媒体（KL-004）。

### 4.3 公开与撤回

- **白名单投影是唯一出口**（`PublicProjection`）：逐字段构造，不序列化原始模型/spec/引用/计数。书籍公开字段：`publicationId、sourceType、title、author、coverUrl、category、intro、publisher、publishedAt、sourceFetchedAt`；仅当发布时 `includeProgress=true` 才附 `readingState` 与 `progressPercent`。划线/想法条目公开 `publicationId、bookPublicationId、bookTitle、kind、text、publishedAt`，可空字段 `abstract/chapterTitle` 不具备就不输出。统计公开 `publicationId、mode、periodStart、periodEnd、totalReadSeconds、readDays、sourceFetchedAt、publishedAt`（无源引用、无私人计数）。
- **发布状态机**：`PUBLISHED / WITHDRAWN / SUSPENDED`；公开查询仅返回 `PUBLISHED` 且父项可见的条目。找不到/未公开/父项不可见/未开启公开时按公开接口语义返回空列表或 404；撤回成功后记录仍在、访客不可见。
- **两步确认**：UI 对 BOOK、摘录/想法、统计都先调用预览接口（返回预览与 `sourceHash`），用户确认后带 `expectedSourceHash` 发布/更新；首次发布需显式 `expectedRevision: null`。这样避免内容变化后误发。
- **可发布条件**：书籍须是有效书架条目（`inShelf=true`、`sourceSecret=false`、24 小时内隐私核查时间且非未来）且当前完整书架同步在 24 小时内、门禁打开；摘录/想法依赖已可见的父书发布；统计须有 `fetchedAt` 和 `totalReadSeconds`，非 overall 周期还需要起止时间。不满足返回 **409 `PUBLICATION_BLOCKED`**（多种具体文案覆盖私密/移出、门禁/过期、父书不可见等）。
- **新鲜度**：`sourceVisibilityReady=true` 且最近完整书架成功时间在 24 小时内且不晚于当前时间，才可公开；来源条目的隐私核查过期也会隐藏/暂停对应发布（已知限制 KL-003）。这是隐私优先的硬门禁，不要为了“看起来有数据”放宽。
- **公开开关默认关**；快捷预览/发布/撤回在 Console/publication API；Reading 划线与想法页已按用户 2026-11-14 的 UX-04 决定改为纯查看，无发布/撤回/私人笔记编辑/访客可见性操作（UX-04 是独立产品决定，不是 DEC-031；DEC-031 对应移除笔记导出入口）。

### 4.4 统计

- 模式 `weekly/monthly/annually/overall`；当前周期统计按配置时区结算；**不支持任意起止日期**：请求带 `from` 或 `to`（含空值/重复）一律 400 `VALIDATION_FAILED`（CCP-BL07-01）。
- 每个模式保留最近 24 份；`overall` 的 `periodKey` 固定 `overall-current`；前端把周期键/时间格式转为人类可读日期。默认周期为空态属正常，不是数据丢失。
- 统计字段以真实上游和 `data-model.md` 为准；`readCount`/部分 `progressPercent` 可为空，不能补 0/编造。

### 4.5 备份、恢复与迁移

- **备份包**（`BackupService`）：`format=yuejian-backup`，信封 `schemaVersion=1`（实际代码；见 `KNOWN_ISSUES.md` KI-02），`dataSchemaVersion` 记录导出时库结构版本，`checksum=sha256(data)`；包含 **7 个模型（6 类业务数据模型 Entry/PrivateNote/Annotation/ReadingStats/Publication/SyncRun + State 单例）+ 配置六键**，不包含凭据/Secret/Key/Cookie/授权头，不包含 `YuejianMedia` 与私有图片。`metadata.version` 不导出。
- **恢复**：先解析完整校验（format/schemaVersion/data/checksum/逐条结构）再写库；任意模型已存在则保留本地、不覆盖；私人笔记另外报告 `LOCAL_NEWER_OR_SAME` / `BACKUP_NEWER` 供人工判断，动作仍是保留本地。恢复后强制 `syncEnabled=false`、`publicEnabled=false`、来源门禁关闭、`gatewayState=UNCONFIGURED`、`migrationState=NONE` 由迁移器重新盖章；之后需人工核验再打开同步/公开。
- **旧备份兼容**：当前解析/恢复测试覆盖旧 v1 格式中只有 `markdown` 字段的私人笔记：从原始 JSON 读取并迁移成 `bodyHtml`+`legacyMarkdown`，正文不丢且走白名单。不要删除该路径，除非有迁移与测试替代。
- **库结构迁移（v2）**：`YuejianMigrator` 先逐版本执行步骤、做笔记 Markdown→HTML 数据迁移并核对未迁移数=0，才把 `schemaVersion` 推至 2/标 `COMPLETED`；失败只标 `FAILED`、不推进版本；已就绪时零写入；旧 JAR 遇到更高 schema 标记 FAILED 拒绝降级。回滚是「H2 数据快照 + 匹配旧 JAR」成对回退，不是只换 JAR。

### 4.6 墓碑与生命周期

- 插件停止只停循环、取消在途作业、释放互斥、注销 Scheme，**不删除业务记录**；已注销 Scheme 的数据仍在 Halo，重启后读回。
- Halo 删除 CR 是异步 GC：遗留 `deletionTimestamp` 的对象为墓碑。读路径只返回存活对象；写路径 `TombstoneAwareWriter` 对墓碑只做 nudge/等待并防复活，不写业务字段；启动后 `StartupTombstoneSweeper` 清理遗留墓碑（每进程限流；观察到复活即熔断 nudge）。不要绕过这三层去直接更新/操作墓碑。
- 章节缓存为进程内 TTL（24 小时），每本上限 10,000 章、总 16 MiB；重启清空；`PageTokenService` 的 HMAC 分页令牌 10 分钟过期、重启失效；同步互斥/可见门禁/升级警告都是 JVM 内存状态，多实例部署不共享（见 KNOWN_ISSUES）。

## 5. 已明确的用户要求与否决项

### 5.1 用户原话/拍板（长期有效）

- 三条红线（用户原话）：**「私人笔记始终私密」「内容逐项主动公开」「单微信读书账号和单 Halo 主人」**；不得改写为前端隐藏或公开原始模型。
- 运行约束（用户原话）：「沿用 JRE/JAR 开发方式，不引入 Docker」「不要修改生产博客、halo.service 或 Cloudflare Tunnel，不发布真实阅读内容」。
- 2026-11-14 UX-04：划线与想法按**完整纯查看**实施——移除发布摘录/发布本书、访客可见性、页内私人笔记编辑等，只保留查询/分页与主动同步。
- 2026-11-14 DEC-031：移除 Reading 前台私人笔记组件的「导出 HTML」入口；**后端导出端点、数据能力、OpenAPI、共享客户端保留**。
- 2026-11-17 色板口径（用户原话摘要）：六页布局/结构/动效以设计稿为准；**颜色统一「Jyf 主题变量优先」**，主色 `var(--link-color)` 系（当前薄荷绿 #50E3C2），深色强调墨绿 #2c5e4f，背景冷白 #ffffff/#FAFAFA 不用暖米白；不要照抄旧 README 色板。
- 2026-11-15 评审口径：前台文案用「人类看得懂的表达方式」，不展示技术标识、能力清单、机器时间格式；具体原话包括「不需要说明」「没有信息量，不是给读者看的，删去」。
- 2026-11-19 P2-9 决定：320 视口可滚动提示、375 五个 Tab 全可见，**保持现状**，不要调回间距制造「露一点第五项」；渐隐箭头只给真放不下的宽度。
- 2026-12-01 P2-6 决定：探测完成前多等一次身份探测可接受，不再为访客首帧多一次公开 books 请求做额外优化，除非以后实测明显变慢。
- 2026-12-07 开源化决定：仓库改名 `halo-plugin-yuejian`，历史重写脱敏，内部文档/带真实书目的设计稿/参考快照移出公开库到本地归档，补 GPL-3.0；Java 包名 `xyz.tuchuan.yuejian` 与模型 group `yuejian.tuchuan.xyz` 保留不动（改会破坏已安装数据）。历史 SHA 已失效。
- 2026-12-20 DEC-032：经授权落地私人笔记图片（外链 + 私有 PNG/JPEG 上传）；DEC-030 Q7 的「暂不做图片」至此已被取代。

### 5.2 明确否决/已废弃的方向

- 用外部数据库或自建存储替代 Halo CR（DEC-006）：否决；沿用 Halo 备份/恢复体系。
- 前端隐藏充当隐私、公开原始模型/`WhitelistMapper` 未接线实现、调用公开接口取 O/C 数据：禁止/已废弃。
- 私人笔记/发布正文冲突自动重试覆盖（DEC-012/027）：已废弃。
- Lombok（DEC-024）、官方脚手架直生成（DEC-023）、Halo DevTools `haloServer/watch`/Docker（DEC-025）：不作为当前技术方案；不要擅自套用覆盖现有差异。
- 删除/不实现 `GET O/sync-runs` 占位（DEC-028）：保留占位，未实现前不得按可用端点调用。
- 自定义统计任意起止日期、多账号、CookieCloud、双向写回、非超管主人支持、公网生产演练等：不属于当前能力，不要自行扩项；其中主人角色缺口是 L2 限制，若产品定位变更需单独方案。
- 爆改宿主编辑器/隐藏宿主气泡死按钮（KL-001）、为窄屏修改宿主最小宽度（KL-002）：永久关闭/不投入。

## 6. 尚未决定/待用户确认

| 事项 | 当前事实 | 需要决定 |
|---|---|---|
| 备份信封版本 | 代码 `BackupPackage.SCHEMA_VERSION=1`，DEC-030 Q8 原记 1→2；当前兼容行为靠字段兜底与测试 | 是否把信封升到 2 并保留旧包导入，或正式改文档为 1；改前不得破坏现有备份 |
| 生产部署与验收 | 未部署、未碰生产；生产主人超管、真实域名 Origin、真实凭据需现场配置 | 是否/何时上生产、由谁执行、生产备份与回滚方案 |
| 图片长期生命周期 | 无删除/GC/压缩/格式转换；备份不含媒体（KL-004） | 是否单独立项补媒体备份/清理；当前不需要 |
| 公开新鲜度过期体验 | 24 小时无成功同步访客页面变空（KL-003） | 是否改产品策略（例如保留最近快照+提示）；改前不得放宽撤回/隐私语义 |
| 非超管主人 | 主人必须是超管（DEC-029），owner 角色模板故意不完整 | 若支持普通账号作为主人，需先补角色规则并独立真机验证 |
| 图片格式扩展 | 仅 PNG/JPEG；WebP/GIF/SVG 不支持 | 若要支持，需评估解码器/依赖与安全审查 |
