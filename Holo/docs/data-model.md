# 数据模型与持久化 — 阅间（Yuejian）

> 最后核实：2026-12-24，代码基线 `79ae16e`。本文描述**当前实际代码**中的模型/字段与配置/备份语义；历史说明见 `project/archive/data-model_legacy_2026-12-20.md`。字段源码在 `src/main/java/xyz/tuchuan/yuejian/model/`；读写路径在各 `repository/*Repository.java` 与业务服务。

## 1. 持久化总览

- **8 个 Halo 自定义模型（CR）**，group/version `yuejian.tuchuan.xyz/v1alpha1`。由 `YuejianConstants.API_GROUP`/`API_VERSION` 定义。
- 运行时由 `YuejianPlugin.start()` → `ModelSchemes.registerAll()` 经 Halo `SchemeManager` 注册；`stop()` 注销。**注销不等于删除数据**。
- 原始 group 的 CRUD 不向 `anonymous`/`authenticated` 授权（`extensions/role-templates.yaml` 没有指向它的规则）；正常业务读写经插件 O/C 端点与仓库服务。
- **不引入外部数据库**（DEC-006）；本地隔离实例用 H2 文件库，生产由 Halo 自身数据存储承载。索引只建在查询用到的字段（`ModelSchemes`）。

| 模型 | kind / plural | 索引（`ModelSchemes`） | 主要职责 |
|---|---|---|---|
| 条目 | `YuejianEntry` / `yuejianentries` | `spec.sourceType`、`inShelf?`、`readingState?`、`readUpdatedAt?`、`titleNormalized?` | 书目/专辑档案、进度、隐私三字段、计数、缓存快照 |
| 私人笔记 | `YuejianPrivateNote` / `yuejianprivatenotes` | `ownerUsername`、`updatedAt?` | 每书一条私人笔记（HTML 唯一真身） |
| 私有媒体 | `YuejianMedia` / `yuejianmedias` | `spec.entryId` | 笔记内图片元数据（实际文件在私有目录） |
| 划线/想法 | `YuejianAnnotation` / `yuejianannotations` | `entryId`、`sourceKind`、`createdAt?` | 微信读书划线/想法本地缓存 |
| 阅读统计 | `YuejianReadingStats` / `yuejianreadingstats` | `mode`、`periodKey` | 周/月/年/累计周期统计 |
| 发布记录 | `YuejianPublication` / `yuejianpublications` | `kind`、`status`、`entryId?`、`publishedAt?` | 公开副本、白名单快照、发布状态 |
| 同步记录 | `YuejianSyncRun` / `yuejiansyncruns` | `startedAt?`、`state` | 同步作业/组件结果/错误消息 |
| 插件状态 | `YuejianState` / `yuejianstates` | 无（单例） | schema/迁移/网关/绑定/最近完整书架结果 |

`?` 表示 nullable 索引（`ModelSchemes` 中显式 `.nullable(true)`）。除了 State 单例 `main`，`metadata.name` 是稳定业务 ID（见 §2）。`metadata.version` 是 Halo 乐观锁 revision；备份不导出它。

## 2. ID、名称与 revision 规则

| 对象 | 规则（`support/StableIds`、`YuejianConstants`） |
|---|---|
| 条目 `YuejianEntry` | `e-` + sha256(`sourceType + ":" + sourceId`) 的 64 位小写 hex，总长 66；书架集合条目约定 `sourceType=WEREAD`、`sourceId=collection`（常量 `MP_COLLECTION_SOURCE_ID`）；书籍为 `sourceType=BOOK` |
| 划线/想法 `YuejianAnnotation` | `a-` + sha256(`sourceKind + ":" + entryId + ":" + sourceId`)，`sourceKind ∈ {HIGHLIGHT, THOUGHT}` |
| 阅读统计 `YuejianReadingStats` | `s-` + sha256(`periodKey`)；overall 模式固定 `periodKey=overall-current` |
| 发布 `YuejianPublication` | `p-` + sha256(`kind + ":" + sourceRef`)，`kind ∈ {BOOK, ANNOTATION, STATS}` |
| 私人笔记 `YuejianPrivateNote` | `metadata.name = entryId`，一条目最多一条 |
| 私有媒体 `YuejianMedia` | `metadata.name = med_<32 位小写 hex>`（随机 16 字节，`PrivateMediaService.newMediaId`） |
| 唯一状态 `YuejianState` | 固定 `metadata.name = main` |
| revision | `metadata.version`（Long）→ 十进制字符串（`Revisions.of`，null 视为 `"0"`）；DTO/`If-Match`/`expectedRevision` 一律字符串；不要用 JS number 直接处理 |

`StableIds.isValidName` 与 `Validations.requireName` 使用 Halo 名称规则；66 字符/带下划线媒体名均已在隔离实例 Halo 2.26.1 验证创建/读取（媒体名实测通过）。**变更 ID 算法或名称规则会导致重复/断链，属破坏性变更，必须先有迁移与回滚方案。**

## 3. 各模型字段与语义

字段与 Halo spec JSON 一一对应（Java 手写 getter/setter，无 Lombok）。此处列业务语义与关键限制；每个字段的类型/必填细节以 Java 模型 + `openapi.yaml` 为准。

### 3.1 `YuejianEntry`

- 标识/基本信息：`sourceType`、`sourceId`、`title`（≤512 字符）、`author`（≤512）、`coverUrl`、`category`、`publisher`、`isbn`、`intro`（≤32 KiB UTF-8）、`rating`（0—100，可空）、`titleNormalized`。
- 状态/进度：`inShelf`、`sourceSecret`、`privacyCheckedAt`（三隐私字段）、`readingState ∈ FINISHED/READING/NOT_STARTED/UNKNOWN`、`progressPercent`（可空或 0—100）、`readUpdatedAt`、`finishTime`、`sourceFinishFlag`。
- 统计/同步：`highlightCount`、`thoughtCount`、`bookmarkCount`（均可空）、`fetchedAt`、`lastSeenRun`。
- **隐私三字段唯一写入口**：只有完整书架同步的 `EntryRepository.upsertFromShelfSync` / `mergeFromShelfSync` 可写；非书架 `mergeFromSource` 遇到这三个字段整单 `VALIDATION_FAILED`（DEC-010）。其它更新按字段白名单合并，不能用 null 覆盖已有隐私值。
- 书架同步可将移出书目标 `inShelf=false`，不删除关联笔记/缓存；`titleNormalized` 用于标题搜索。
- `readingState` 由 `sync/ReadingState` 决定（读完/进度、已开始、未开始、未知）；`fetchedAt` 由真实抓取组件更新，用于 `ProgressRefreshService` 的 24 小时新鲜度判断。

### 3.2 `YuejianAnnotation`

- `entryId`、`sourceKind`（HIGHLIGHT/THOUGHT）、`sourceId`、`text`（≤64 KiB UTF-8）、`abstractText`（上游 `abstract`；Java 关键字改名，JSON 也是 `abstractText`）、`chapterUid`、`chapterTitle`、`range`、`createdAt`、`sourceHash`、`lastSeenRun`、`sourcePresent`。
- **同步只 upsert，不推断删除**（DEC-009）。上游未证明列表是完整快照，缺页/合并失败不能把旧记录标删除/清掉。`sourcePresent`/`lastSeenRun`/`sourceHash` 保留的历史用途不等于已启用删除检测；当前生产调用点不推断删除。

### 3.3 `YuejianPrivateNote`（始终私密）

- `entryId`、`ownerUsername`、`title`（≤120 字符）、`bodyHtml`（≤512 KiB UTF-8，`NOTE_HTML_MAX_BYTES` = 4 × 128 KiB）、`bodyFormat`（恒为 `HTML`）、`legacyMarkdown`（迁移冻结，**只用于回滚/备份**，读取/导出接口不返回）、`legacyMarkdownMigratedAt`、`updatedAt`。
- 旧 `markdown` 字段已从 Java 模型删除；旧 HTTP 客户端提交 `markdown` 会 400；旧记录/旧备份/迁移由原始 JSON 兼容路径读取 `markdown`，转 `bodyHtml` 并保留 `legacyMarkdown`。读取/导出永远不会把 `legacyMarkdown` 当当前正文返回。
- 始终私密：不进入任何公开 DTO，不变成 Halo 公开 Post。草稿不写 localStorage/sessionStorage/IndexedDB（用户红线）。
- **写入语义**：`expectedRevision` 为空 = 要求创建（已存在 409）；不存在却带 revision 409；版本不符 409；删除也走版本检查。冲突交用户，不自动重试覆盖（DEC-012）。
- **安全**：`bodyHtml` 保存前必须过 `HtmlSafety.sanitize`；导出只输出分隔的 HTML（`text/html;charset=utf-8`，`nosniff`，文件名安全化）；旧 Markdown 迁移/预览共用成熟 commonmark + 白名单，迁移时 `<img>` 移除；新的 HTML 图片仅允许安全外链或本站私有媒体精确 URL。
- **墓碑**：删除中的笔记读不到；写路径遇墓碑等待/409 文案由 `support/NoteMessages` 统一；不要绕过写保护。

### 3.4 `YuejianMedia`（G-MEDIA，2026-12-20）

- 字段：`mediaId`、`entryId`、`ownerUsername`、`mimeType`（`image/png` | `image/jpeg`）、`byteSize`、`width`、`height`、`contentHash`（SHA-256）、`storageKey`、`createdAt`、`updatedAt`。
- 名称 `med_<32 hex>`；仅索引 `spec.entryId`。Halo 2.26.1 实测可创建/读取下划线名称。
- **文件存储**：`<pluginsRoot>/data/plugin-yuejian/media/<contentHash 前2位>/<contentHash>.bin`，按内容 SHA-256 去重；与公开附件库完全分开。文件权限随宿主 umask（隔离实例实测 `-rw-------`）。
- **上传**：multipart 仅单个 `file` 字段；按文件头 + ImageIO 完整解码确认 PNG/JPEG（不信文件名/MIME）；≤5 MiB、每边 ≤4096、总像素 ≤16M；超限 413，格式/损坏/尺寸非法 400。上传/读路由 `POST/GET O/private-notes/{entryId}/images[/{mediaId}]`，仅主人。
- **读取**：校验 `entryId` 归属、owner、记录完整性、文件大小和 SHA-256；不存在/跨条目/缺失统一 404；成功响应带 `Cache-Control: private, no-store`、`nosniff`、`Content-Security-Policy: default-src 'none'; sandbox`、`X-Frame-Options: DENY`。
- **边界**：不进入备份；HTML 导出不内嵌私有图（保留外链）；首版无删除/GC/预览/压缩/转换，可能留孤儿媒体（DEC-032、KL-004）。外链只保存 http/https，不抓取/代理；页面展示时浏览器直连第三方。

### 3.5 `YuejianReadingStats`

- `mode`（weekly/monthly/annually/overall）、`requestBaseTime`（上游请求基准，可空）、`periodKey`、`periodStart`、`periodEnd`、`totalReadSeconds`、`readDays`、`dayAverageReadSeconds`、`buckets`、`readSummary`、`categories`、`fetchedAt`。
- 嵌套：`StatBucket{key, readSeconds, readCount}`、`ReadSummary{entryId, title, author, coverUrl, readSeconds, progressPercent}`、`CategoryShare{category, readSeconds, readCount}`。
- 周期键：weekly `%d-W%02d`、monthly `%04d-%02d`、annually `%04d`、overall `overall-current`（`StatsPeriod`）；按插件 `timeZone` 切分（读写同源）。每种模式保留最近 **24** 份（`READING_STATS_KEEP_PER_MODE`）。
- 可空字段（如 `readCount`、部分 `progressPercent`、`buckets`/`readSummary`）不可虚构 0/默认值；`GET O/stats` 返回平铺 `StatsView`（不是 `metadata/spec` 嵌套）；`from/to` 不论空/重复一律 400（CCP-BL07-01）。

### 3.6 `YuejianPublication`

- `kind ∈ BOOK/ANNOTATION/STATS`、`sourceRef`、`entryId`（书/摘录关联，可空）、`parentBookPublicationId`（摘录父发布）、`status ∈ PUBLISHED/WITHDRAWN/SUSPENDED`、`snapshot`（白名单快照）、`sourceHash`、`publishedAt`、`updatedAt`、`suspendReason`。
- **无 `WAIT_*` 状态**（DEC-019 已落地为 T07 状态机）。撤回改为 `WITHDRAWN`，不是删除记录；`SUSPENDED` 是源私密/移出/父项不可见等暂停，不可自动因陈旧新鲜度而永久暂停（陈旧是临时隐藏，见 `PublicationService.bookVisible`）。
- `PublicationSnapshot` 仅存白名单字段：书（`entryId/title/author/coverUrl/category/progressPercent/readingState/readUpdatedAt/intro/publisher/isbn/rating/sourceFetchedAt`）、划线/想法（`sourceKind/text/abstractText/chapterTitle/sourceCreatedAt/highlightCount/thoughtCount`）、统计（`mode/periodKey/periodStart/periodEnd/totalReadSeconds/readDays/dayAverageReadSeconds/sourceFetchedAt`）。公开输出再由 `PublicProjection` 逐字段构造，不直接序列化 snapshot 全量。
- 书籍 `includeProgress=true` 才带 `readingState/progressPercent` 进入快照/公开输出；默认关。发布/更新需带 `expectedSourceHash`，首次创建 `expectedRevision=null`；预览→确认由 UI 两步完成；撤回用 `If-Match`；访客只读。
- 发布阻断（409 `PUBLICATION_BLOCKED`）：完整书架同步/门禁不新鲜、来源私密/移出/隐私核查过期或未来、摘录非完整/父书未发布或不可见、统计字段不完整、来源不存在（404 等由服务按契约）等。父书公开依赖父发布状态、当前 publicEnabled 和 24h 新鲜度；撤回立即不可见。

### 3.7 `YuejianSyncRun`

- `kind ∈ LIBRARY/BOOK`、`entryId`（BOOK）、`state ∈ QUEUED/RUNNING/SUCCEEDED/PARTIAL/FAILED/INTERRUPTED`、`trigger ∈ MANUAL/SCHEDULED/SYSTEM`、`startedAt`、`finishedAt`、`components`（`Component{name, state, itemCount, message}`）、`message`。
- 保留最近 **30** 次（`SYNC_RUN_KEEP`）；插件启动时把仍是 QUEUED/RUNNING 的记录标 `INTERRUPTED`（消息「插件重启，本次同步被中断」）。
- `POST O/sync-runs`：`kind=LIBRARY` 忽略 `entryId/components` 并发 WARN；`kind=BOOK` 必须有 `entryId` 与非空 `components` 子集 `{DETAIL, PROGRESS, ANNOTATIONS}`；同请求复用运行中 runId，不同请求 409 `SYNC_BUSY`；安全模式直接 503 不建记录。
- 组件名：`SHELF/PROGRESS/NOTEBOOKS/STATS`（LIBRARY）、`DETAIL/PROGRESS/ANNOTATIONS`（BOOK）；致命失败后续组件 `SKIPPED`，不伪装成功。

### 3.8 `YuejianState`（单例 `main`）

- `schemaVersion`（当前目标 **2**，`YuejianConstants.SCHEMA_VERSION`）、`migrationState ∈ NONE/REQUIRED/COMPLETED/FAILED`、`gatewayState ∈ UNCONFIGURED/READY/AUTH_REQUIRED/UPGRADE_REQUIRED`、`boundOwnerUsername`、`accountLabel`、`boundAt`、`lastSuccessfulShelfAt`、`lastCompleteShelfCounts{total,inShelf,secret,unknownPrivacy}`（嵌套还含 `book/album/mp` 计数字段）、`sourceVisibilityReady`。
- 绑定：`boundOwnerUsername` 首次写入后不可换；已绑定时再 bind 403；不存 Key，凭据只在 Secret（DEC-011）。
- 初始化/迁移：`ensureExists` 只补不存在；`YuejianMigrator` 幂等（已达版本且 COMPLETED → 零写入），逐版本提交；数据迁移 `NoteHtmlMigration` 不干净不推 v2；检测降级（库中版本 > 当前支持）标 FAILED 阻塞；失败不推进版本/不改业务数据。
- 只有完整书架同步成功才写 `lastSuccessfulShelfAt`/计数/`sourceVisibilityReady=true`/`gatewayState=READY`；Public 投影与发布要求门禁 + 最近成功书架时间 24 小时内且不晚于当前（KL-003）。

## 4. 配置（ConfigMap）与 Secret

ConfigMap 名 `plugin-yuejian-config`（`plugin.yaml#spec.configMapName`），配置放 `basic` 键的 JSON 字符串，只允许六键：

| 键 | 默认 | 校验/语义 |
|---|---|---|
| `publicOrigin` | 空 | 合法 http/https Origin（`OriginPolicy.normalize`）；写操作 Origin 基准；空则回退 Halo external-url，两者都无则安全模式拒绝写 |
| `timeZone` | `Asia/Shanghai` | `ZoneId.of` 可解析；统计切分/笔记导出时间展示用；数据以 UTC 存 |
| `secretName` | 空 | 必须以 `yuejian-` 开头且合法 Halo name；只存 Secret 名，不存 Key |
| `syncEnabled` | `false` | 自动同步开关；还需手动完整成功过一次才会定时运行 |
| `syncIntervalHours` | `6` | 1—168 小时整数 |
| `publicEnabled` | `false` | 公开门户总开关；关闭时公开 API 返回空/404（按接口） |

- 写校验严格（非法 400）；读路径容错（坏值忽略/默认 + WARN），防单个坏配置把状态接口打 500。
- 未提交的键保留旧值，显式传 `null` 清空该键；写 `PUT C/settings` 要 `expectedRevision`（即 `settingsRevision` = ConfigMap metadata.version），空配置允许 `null` 初始化一次，之后再传 `null` 409；ConfigMap 写入通常一次进 2 个版本，测试/脚本应轮询重取而非假定 +1。
- **Secret/凭据**：Key 仅存在 Halo Secret 的 `apiKey` 字段，插件代建/轮换固定 `yuejian-weread`（`POST C/credential-secret`）；响应/状态/日志只回布尔或 Secret 名；备份包完全不读 Secret（仅含 `secretName` 引用）。

## 5. 备份包格式（实际代码）

> **重要冲突记录**：`DEC-030 Q8` 历史记录写「`BackupPackage.SCHEMA_VERSION` 1→2」，但 2026-12-24 实测代码 `Holo/src/main/java/xyz/tuchuan/yuejian/backup/BackupPackage.java` 为 **`SCHEMA_VERSION = 1`**，`BackupServiceTest` 也以 `BackupPackage.SCHEMA_VERSION` 断言通过，并专门覆盖「旧 v1 包（只有 markdown）导入」。库结构版本 `YuejianConstants.SCHEMA_VERSION=2` 是另一字段（备份中的 `dataSchemaVersion`）。详见 `project/KNOWN_ISSUES.md`；在决定升级前不要擅自改。

```json
{
  "format": "yuejian-backup",
  "schemaVersion": 1,
  "exportedAt": "2026-...Z",
  "pluginVersion": "1.0.0-alpha.1",
  "dataSchemaVersion": 2,
  "counts": { "entry": 0, "privateNote": 0, "...": 0 },
  "checksum": "<sha256(data)>",
  "data": {
    "config": { "publicOrigin": "...", "timeZone": "...", "secretName": "...",
                "syncEnabled": false, "syncIntervalHours": 6, "publicEnabled": false },
    "entry": [], "privateNote": [], "annotation": [], "readingStats": [],
    "publication": [], "syncRun": [], "state": []
  }
}
```

- 导出模型：Entry、PrivateNote、Annotation、ReadingStats、Publication、SyncRun、State **共 7 个模型（6 类业务数据 + State 单例）** + config；**不含** YuejianMedia、Secret/Key/Cookie/授权头、`metadata.version` 等实例本地字段、墓碑对象。按 name 排序，记录只存 `name`+`spec`。
- 校验和：对 `data` 由同一映射器重算（不依赖 JSON 键序）；`parse` 先做 format/schemaVersion/data/checksum/逐条结构，全部通过才写库（不做半套写）。
- 恢复：**只补缺，不覆盖**已有记录；私人笔记另报 `KEEP_LOCAL` 与 `LOCAL_NEWER_OR_SAME`/`BACKUP_NEWER` 原因，但动作恒保留本地；`state` 强制覆盖/初始化并重置私密姿态（`migrationState=NONE`、`gatewayState=UNCONFIGURED`、`syncEnabled=false`、`publicEnabled=false`、门禁关闭），然后交给迁移器（丢弃包内 schemaVersion 并重新盖章）。导入的 HTML/旧 Markdown 同样走 `HtmlSafety`。
- 与 Halo 内置备份关系：本包是可移植的阅间记录导出，不是整站快照/数据库备份；完整灾备需 Halo 自身备份，G-MEDIA 还需另行备份 `plugins/data/plugin-yuejian/media/` 与数据库（因为当前包不含媒体）。

## 6. 验证状态（不要把历史当本次）

- 2026-12-24 本轮审计：后端 `./gradlew --no-daemon --max-workers=1 cleanTest test` 通过 **69 个测试类 / 556 用例 / 0 失败 0 错误 0 跳过**（当前 HEAD `79ae16e`）；前端 `typecheck/lint/test:unit` 结果与已知 4 个失败见 `project/STATUS.md`/`KNOWN_ISSUES.md`。
- 历史真机（Halo 2.26.1 隔离实例 18090，均有本地证据但未重跑本轮）：凭据/隐私/CSRF/RBAC 验收、真实微信读书同步（Skill 1.0.6 四组件 SUCCEEDED）、公开五态闭环（发布前 0→发布后 1 条 11 字段→撤回 204→旧链接 404）、G-MEDIA 上传/读取/安全/重启持久/Console 真机（2026-12-20）。证据在 `Holo/.local/evidence/`，不随仓库发布，且下次引用前要核对实例/制品版本。
- 未验证/边界：生产 Halo/公网/生产备份恢复演练、Halo 2.26.2+、多实例/集群、大数据量索引查询性能、非超管主人、Safari/Firefox、图片 WebP/GIF/SVG、正文导出以外图片内嵌、媒体 GC；详见 `KNOWN_ISSUES.md` / `KNOWN_LIMITATIONS.md` / `ROADMAP.md`。
