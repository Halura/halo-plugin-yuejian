# 阅间 数据模型（T02 已实现）

本文件记录 **已经落盘并通过单元测试与隔离实例真实验收** 的数据模型，对应
`DEVELOPMENT_PLAN.md` §4。凡是 T02 未实现或未验证的部分，都在文末「未实现 / 待验证」里显式列出，
不写成已完成。

工程根：`Holo/`（插件工程本体）。模型源码：`src/main/java/xyz/tuchuan/yuejian/model/`。

## 1. 命名、ID 与 revision 规则

| 规则 | 实现 | 说明 |
| --- | --- | --- |
| group / version | `yuejian.tuchuan.xyz` / `v1alpha1` | 由 `YuejianConstants.API_GROUP`、`API_VERSION` 定义 |
| 条目 ID | `e-` + sha256(`sourceType + ":" + sourceId`) 的 **完整 64 位小写十六进制** | `StableIds.entryId`，总长 66 |
| 微信读书书架条目 | `sourceType=WEREAD`、`sourceId=collection`（`StableIds.MP_COLLECTION_SOURCE_ID`） | 书架整体作为一个条目 |
| 划线/想法 ID | `a-` + sha256(`sourceKind + ":" + entryId + ":" + sourceId`) | `StableIds.annotationId`，`sourceKind ∈ {HIGHLIGHT, THOUGHT}` |
| 阅读统计 ID | `s-` + sha256(`periodKey`) | `StableIds.statsId`；`overall` 模式固定 `periodKey=overall-current` |
| 发布记录 ID | `p-` + sha256(`kind + ":" + sourceRef`) | `StableIds.publicationId` |
| 私人笔记 name | 直接等于所属条目的 `entryId`（一条目最多一条笔记） | `YuejianPrivateNote`，见 §3.3 |
| 单例 | `YuejianState` 固定 `metadata.name=main` | `YuejianConstants.STATE_NAME` |
| revision 字符串 | `metadata.version`（Long）转十进制字符串，`null` 视为 `"0"` | `Revisions.of`；DTO 一律用字符串，避免 JS 精度问题 |

`StableIds.isValidName` 与 `Validations.requireName` 使用 Halo 的 name 规则
`[a-z0-9]([-a-z0-9]*[a-z0-9])?` 且长度 ≤ 253；66 字符的 ID 满足该规则（**已在隔离实例真实创建并重启后读取**）。

## 2. 八个模型总览

| 模型 | kind | plural | 索引（`ModelSchemes` 注册） |
| --- | --- | --- | --- |
| 条目 | `YuejianEntry` | `yuejianentries` | `spec.sourceType`、`spec.inShelf`(nullable)、`spec.readingState`(nullable)、`spec.readUpdatedAt`(nullable)、`spec.titleNormalized`(nullable) |
| 私人笔记 | `YuejianPrivateNote` | `yuejianprivatenotes` | `spec.ownerUsername`、`spec.updatedAt`(nullable) |
| 划线/想法 | `YuejianAnnotation` | `yuejianannotations` | `spec.entryId`、`spec.sourceKind`、`spec.createdAt`(nullable) |
| 阅读统计 | `YuejianReadingStats` | `yuejianreadingstats` | `spec.mode`、`spec.periodKey` |
| 发布记录 | `YuejianPublication` | `yuejianpublications` | `spec.kind`、`spec.status`、`spec.entryId`(nullable)、`spec.publishedAt`(nullable) |
| 同步记录 | `YuejianSyncRun` | `yuejiansyncruns` | `spec.startedAt`(nullable)、`spec.state` |
| 插件状态 | `YuejianState` | `yuejianstates` | 无（单例，不做查询） |
| 私有媒体 | `YuejianMedia` | `yuejianmedias` | `spec.entryId` |

索引只建在参与查询的字段上；`nullable(true)` 用于允许缺省的可选字段（Halo 索引默认要求非空）。

Scheme 的注册/注销由插件生命周期负责：`YuejianPlugin.start()` 调
`ModelSchemes.registerAll()`，`stop()` 调 `ModelSchemes.unregisterAll()`。
**注销不等于删除数据**，重启后既有记录仍可读（隔离实例实测：重启后 `YuejianState` 版本不变、
条目与同步记录仍可读）。

## 3. 各模型字段

字段名与 Halo 里的 JSON 字段一一对应（模型类手写 getter/setter，未使用 Lombok）。

### 3.1 `YuejianEntry`（条目）

`sourceType`、`sourceId`、`title`(≤512)、`author`(≤512)、`coverUrl`、`category`、
`inShelf`(Boolean)、`sourceSecret`(Boolean)、`privacyCheckedAt`(Instant)、`readUpdatedAt`(Instant)、
`progressPercent`(Integer，`null` 或 0..100)、`readingState`、`finishTime`(Instant)、
`sourceFinishFlag`(Boolean)、`intro`(≤32 KiB UTF-8)、`publisher`、`isbn`、`rating`(Integer, 0..100)、
`highlightCount`、`thoughtCount`、`bookmarkCount`(均 nullable)、`fetchedAt`(Instant)、
`lastSeenRun`、`titleNormalized`。

- `readingState` 取值（计划 §3.10 优先级）：`FINISHED` / `READING` / `NOT_STARTED` / `UNKNOWN`。
  T02 只落字段，**判定逻辑在 T03 接入上游数据后实现**。
- **字段写入职责**：只有「完整书架同步」可以更新 `inShelf` / `sourceSecret` / `privacyCheckedAt`；
  `book/info` 与「发现」流程只写自己拿到的字段，禁止用 `null` 覆盖已有隐私字段
  （`FieldMerge.mergeNonNull` + 字段白名单，仓库层按字段合并，不整份盲写）。
- 源移除只改成员状态（`inShelf=false`），不删除笔记关联。

### 3.2 `YuejianAnnotation`（划线 / 想法）

`entryId`、`sourceKind`(`HIGHLIGHT`|`THOUGHT`)、`sourceId`、`text`(≤64 KiB)、
**`abstractText`**、`chapterUid`、`chapterTitle`、`range`、`createdAt`(Instant)、`sourceHash`、
`lastSeenRun`、`sourcePresent`(Boolean)。

- **映射说明**：上游字段名是 `abstract`，而 `abstract` 是 Java 关键字，无法作为字段名，
  故模型字段为 `abstractText`。JSON 里同样使用 `abstractText`，**不是** `abstract`；
  T03 接上游时需要显式做一次改名映射，写进转换层的测试。
- `sourceHash` + `lastSeenRun` + `sourcePresent` 用于增量同步与「上游已删除」判定。

### 3.3 `YuejianPrivateNote`（私人笔记）

`metadata.name = entryId`；字段：`entryId`、`ownerUsername`、`title`(≤120 字符)、
`markdown`(≤128 KiB UTF-8)、`updatedAt`(Instant)。

- 一条目最多一条笔记（name 即 entryId，天然唯一）。
- **始终私密**：`ownerUsername` 与 `markdown` 不进入任何公开 DTO；T02 不含公开端点，
  但模型层已不提供任何把它们映射到公开视图的工具方法。
- 写入语义（`NoteRepository`）：`expectedRevision` 为空表示「要求创建」，对象已存在时返回 409；
  对象不存在却带了 revision 也返回 409；版本不符返回 409；
  **冲突一律交用户处理，禁止自动重试覆盖**（`Retries` 明确排除笔记与发布正文）。

### 3.4 `YuejianReadingStats`（阅读统计）

`mode`(`weekly`|`monthly`|`annually`|`overall`)、`periodKey`、`periodStart`(Instant)、
`periodEnd`(Instant)、`totalReadSeconds`(Long)、`readDays`(Integer)、
`dayAverageReadSeconds`(Long)、`buckets`(List<`StatBucket`>)、`readSummary`(List<`ReadSummary`>)、
`categories`(List<`CategoryShare`>)、`fetchedAt`(Instant)。

嵌套值对象（静态嵌套类，可序列化）：
- `StatBucket{key, readSeconds, readCount}`
- `ReadSummary{entryId, title, author, coverUrl, readSeconds, progressPercent}`
- `CategoryShare{category, readSeconds, readCount}`

- 唯一性：同一 `mode` + `periodKey` 只保留最新一份，每个模式保留最近 **24** 份
  （`YuejianConstants.READING_STATS_KEEP_PER_MODE`）；`overall` 固定 `periodKey=overall-current`。
- 周/月/年的 `periodKey` 由 `mode + periodStart` 组成（T03 落具体格式）。

### 3.5 `YuejianPublication`（发布记录）

`kind`(`BOOK`|`ANNOTATION`|`STATS`)、`sourceRef`、`entryId`、`parentBookPublicationId`、
`status`(`PUBLISHED`|`WITHDRAWN`|`SUSPENDED`)、`snapshot`(`PublicationSnapshot`)、
`sourceHash`、`publishedAt`(Instant)、`updatedAt`(Instant)、`suspendReason`。

`PublicationSnapshot` 是**白名单快照**（仅这些字段会被写进公开内容）：

- 书籍：`entryId`、`title`、`author`、`coverUrl`、`category`、`progressPercent`、`readingState`、
  `readUpdatedAt`、`intro`、`publisher`、`isbn`、`rating`
- 划线/想法：`sourceKind`、`text`、`abstractText`、`chapterTitle`、`sourceCreatedAt`、
  `highlightCount`、`thoughtCount`
- 统计：`mode`、`periodKey`、`periodStart`、`periodEnd`、`totalReadSeconds`、`readDays`、
  `dayAverageReadSeconds`

- 公开字段白名单（计划 §3.19）：`publicationId, sourceType, title, author, coverUrl, category,
  intro, publisher, publishedAt, sourceFetchedAt`；主人勾选后才增加 `readingState, progressPercent`。
  **不返回** `sourceSecret`、私人笔记数量、最后阅读时间、`sourceRef`、内部作业状态或未发布总量。
- 发布状态机（`PUBLISHED`/`SUSPENDED`/`WITHDRAWN` 与 `PUBLICATION_BLOCKED`）已在 T07（Branch B03）完整实现并验收（DEC-019 明确无 `WAIT_*` 状态）。

### 3.6 `YuejianSyncRun`（同步记录）

`kind`(`LIBRARY`|`BOOK`)、`entryId`、`state`、`trigger`(`MANUAL`|`SCHEDULED`|`SYSTEM`)、
`startedAt`(Instant)、`finishedAt`(Instant)、`components`(List<`Component`>)、`message`。
`Component{name, state, itemCount, message}`。

- `state ∈ {QUEUED, RUNNING, SUCCEEDED, PARTIAL, FAILED, INTERRUPTED}`。
- 只保留最近 **30** 次（`YuejianConstants.SYNC_RUN_KEEP`）。
- **重启语义**：插件启动时把仍然是 `QUEUED`/`RUNNING` 的记录标为 `INTERRUPTED`
  （`SyncRunRepository.markUnfinishedInterrupted`，消息「插件重启，本次同步被中断」）。
  隔离实例实测：重启前把记录置为 `RUNNING`，停用再启用后读到 `INTERRUPTED`。

### 3.7 `YuejianState`（插件状态，单例 `main`）

`schemaVersion`(Integer)、`boundOwnerUsername`、`accountLabel`、`boundAt`(Instant)、
`lastSuccessfulShelfAt`(Instant)、`lastCompleteShelfCounts`(`ShelfCounts`)、
`sourceVisibilityReady`(Boolean)、`gatewayState`、`migrationState`。
`ShelfCounts{total, inShelf, secret, unknownPrivacy}`。

- `gatewayState ∈ {UNCONFIGURED, READY, AUTH_REQUIRED, UPGRADE_REQUIRED}`（初值 `UNCONFIGURED`）。
- `migrationState ∈ {NONE, REQUIRED, COMPLETED, FAILED}`（初值 `NONE`）。
- `schemaVersion` 当前为 `1`（`YuejianConstants.SCHEMA_VERSION`）。
- **单账号单主人**：`boundOwnerUsername` 首次写入后不允许更换；已绑定时再调用 bind 会被拒绝
  （`StateRepository.bindOwner`，返回 403 `OWNER_REQUIRED`）。
- 该对象**绝不允许存 Key**：凭据只放 Halo `Secret`（T04）。
- 幂等初始化与迁移（`YuejianInitializer` / `YuejianMigrator`）：不存在才创建、未完成才标记、`schemaVersion` 已是当前值时不写库。
  隔离实例实测：首次安装经 `REQUIRED → COMPLETED` 迁移后稳态 `metadata.version` 为 4，重启后保持不变（4），主人绑定与条目数据保持。

### 3.8 `YuejianMedia`（私人笔记私有图片，G-MEDIA）

`metadata.name = med_<32位小写十六进制>`（`PrivateMediaService.newMediaId()`，随机 16 字节）。
字段：`entryId`、`ownerUsername`、`storageKey`、`contentHash`、`byteSize`(Long)、`width`(Integer)、
`height`(Integer)、`mimeType`(`image/png`|`image/jpeg`)、`relativeUrl`、`createdAt`(Instant)、`updatedAt`(Instant)。

- **只建 `spec.entryId` 索引**；读取时按 `mediaId` 取记录，再校验 `entryId`、`ownerUsername` 与记录完整性。
- **私有二进制存储**：`<pluginsRoot>/data/plugin-yuejian/media/<contentHash 前2位>/<contentHash>.bin`，
  按内容 SHA-256 去重（相同内容共享同一物理文件）；不写入 Halo 公开附件库，也不出现在 `/upload/**`。
  文件权限由宿主进程 umask 决定（隔离实例实测为 `-rw-------`）。
- **服务端校验**：仅接受有效 PNG/JPEG（按文件内容识别，不信任文件名/客户端 MIME）；单张 ≤5 MiB、
  每边 ≤4096 像素、总像素 ≤16,000,000；完整解码拒绝截断/损坏；读取时校验文件长度与 SHA-256。
- **不进入备份**：`BackupService` 仍只导出/恢复原有七个模型，不包含 `YuejianMedia` 记录与私有图片文件；
  备份恢复后正文里的私有图片引用会保留，但对应图片文件不在备份包内。`SCHEMA_VERSION` 保持 `2` 不变。
- **首版无删除/GC**：删除笔记或替换正文不会清理已上传图片，可能留下孤儿媒体记录/文件。
- **导出**：单文件 HTML 导出保留安全外链 `<img>`，但不内嵌私有图片（文件内说明会提示需登录本站查看）。

## 4. 配置与凭据（`ConfigMap` 白名单）

配置存在 Halo `ConfigMap`（`metadata.name = plugin-yuejian-config`，由 `plugin.yaml#spec.configMapName` 声明）
的 `basic` 键下（JSON 字符串），**只允许六个键**：

`publicOrigin`、`timeZone`、`secretName`、`syncEnabled`、`syncIntervalHours`、`publicEnabled`。

- 默认值：`timeZone=Asia/Shanghai`、`syncEnabled=false`、`syncIntervalHours=6`、`publicEnabled=false`；
  `publicOrigin`/`secretName` 为空。
- 校验：`publicOrigin` 必须是合法 http/https Origin（`OriginPolicy.normalize`）；
  `timeZone` 必须能被 `ZoneId.of` 解析；`secretName` 必须以 `yuejian-` 开头且合法；
  `syncIntervalHours ∈ [1, 168]`。
- **未提交的键**与**显式提交 null** 是两种语义：前者保留旧值，后者清空该键
  （`YuejianConfigService.update(patch, explicitKeys, expectedRevision)`）。
- 读路径容错：ConfigMap 可被运维手工编辑，类型不符或非法 JSON 只忽略该项/回退默认并 WARN，
  不让 `status`/`session` 整体 500；写路径由端点做严格类型校验。
- 写入需要 `expectedRevision`：携带版本 → 比对；配置已存在但未带版本 → 409；
  配置内容为空（Halo 预建的空 ConfigMap）→ 允许用 `null` 完成首次初始化；
  已初始化后再传 `null` → 409（初始化重跑不覆盖）。
  **隔离实例实测**：清空 ConfigMap 内容后 `expectedRevision=null` 初始化成功并返回新 revision，
  紧接着再传 `null` 得到 409。
- 凭据本身（微信读书 Key）不在 ConfigMap，只引用 Halo `Secret` 名（名称限 `yuejian-` 前缀）。
  引用解析与存在性校验见 §5 的【T19】；在控制台里**写入** Secret 仍属 T04。

## 5. 隔离实例实测证据（T02）

`scripts/halo-test-t02-acceptance.sh` 在 127.0.0.1:18090 的独立 Halo 2.26.1 实例上
**95 项断言全部通过（exit 0）**（同一条命令加 `--skip-jar` 为 94 项），与本文件相关的主要项：

- 66 字符 ID（`e-d8e71342b1b662a05d55a12e67267e4cbd3317a4ad537f0e06485c0b20dd24cd`）
  创建 → 按名读取 → **停用/启用重启后仍可读**；
- `YuejianState/main` 读取到 `boundOwnerUsername=yuejian-admin`、`schemaVersion=1`；
- 重启后 `YuejianState` 的 `metadata.version` 未变（2）→ 幂等初始化；
- 重启把 `RUNNING` 的 `YuejianSyncRun` 标记为 `INTERRUPTED`；
- 匿名 302、已登录非主人 403、原始 group 不向普通用户开放；
- 日志无 `NoSuchMethodError` / `ClassNotFoundException` / `NoClassDefFoundError`，本插件无 ERROR。

**T19 追加（同一脚本第 8 节，30 项）——凭据真实性与隐私字段写入边界：**

- `secretConfigured` 由「配置字符串非空」改为**真实校验**（前缀合法 + `Secret` 存在 + 固定字段 `apiKey` 非空），
  隔离实例上用**纯合成 Secret** 实测四态：无引用 → `false`、`yuejian-t19-missing`（不存在）→ `false`、
  `yuejian-t19-empty`（存在但 `apiKey` 空）→ `false`、`yuejian-t19-synth`（`apiKey` 非空）→ `true`；
  `C/session` 与 `C/status` 两处同步一致；
- 只返回布尔：两个响应体、插件日志与 Halo 日志都不含合成 Key 的内容；
- 原始模型写保护补测：匿名 `POST`/`PUT`/`DELETE` 均 302 且 `Location` 指向登录页、响应体为空；
  已登录非主人 302→403（Halo RBAC）；带 Cookie 但无 `Origin`、以及跨子域 `Origin` 均 403；
  正确 `Origin`+CSRF 为 200 对照；
- 隐私字段（`inShelf`/`sourceSecret`/`privacyCheckedAt`）现在只有**完整书架同步**入口能写：
  仓库层用 `upsertFromShelfSync`/`mergeFromShelfSync` 与 `mergeFromSource` 区分，非书架路径命中即整单拒绝
  （`VALIDATION_FAILED`，不部分落库）。该结论由 `EntryRepositoryTest`（7 例）与代码审查支持——
  **当前没有 HTTP 路径会调用非书架写入**（T04 才是首个调用方），因此这一项在隔离实例上 NOT_RUN。

## 6. 未实现 / 待验证（不要当成已完成）

> **本节由 Branch B10（2026-10-15，集中集成阶段）根据 B03—B09 实际落地验收情况回填更新**：只改「状态标注」，
> **字段名、字段语义、ID 规则与 revision 口径一字未改**。标注含义：✅ 已落地（注明所属任务与证据等级）、
> 🟡 部分落地、⬜ 仍未实现/未验证。

- ✅ **写入路径已落地（T04，本地模拟层）**：`sync/` 包已实现书架同步（`LibrarySyncService`/`ShelfMergeService`）、
  书籍与进度刷新（`BookSyncService`/`ProgressRefreshService`）、笔记本与划线/想法同步
  （`NotebooksSyncService`/`AnnotationSyncService`）、阅读统计同步（`StatsSyncService`），以及定时调度
  （`ScheduledSyncRunner`）、互斥（`SyncMutex`）与隐私先行门禁（`SourceVisibilityGate`）。
  原先写的「除验收脚本直接写原始 API 外，没有真实业务写入（书架同步、划线抓取、统计聚合都未实现）」**已过时**。
  ⚠️ 真实账号落库事实与环境边界：本地隔离测试实例（127.0.0.1:18090）已在 B09 经用户明确授权接入真实微信读书账号实跑验证，成功落库书架条目（实测 69 条 SHELF，终态 SUCCEEDED）；但生产环境部署、公网域名解析及外部博客真实可见性因缺少公网映射环境仍保持为 **NOT_RUN / BLOCKED**。
- ✅ **`readingState` 判定已实现（T04）**：`sync/ReadingState.java`（优先级：`finishReading==1` 或有效 `progress==100` → `FINISHED`；
  有效 1—99 或明确已开始阅读 → `READING`；有效 0 且无已开始信号 → `NOT_STARTED`；其余（缺失/无效）→ `UNKNOWN`）。
- ✅ **`periodKey` 具体格式已实现（T04）**：`sync/StatsPeriod.java#of` 产出 `%d-W%02d`（weekly）、`%04d-%02d`（monthly）、
  `%04d`（annually），`overall` 仍固定 `overall-current`（§3.4 原文不变）。
- ✅ **章节缓存已实现（T04）**：`sync/ChapterCache.java` + `sync/BoundedTtlCache.java`（TTL 24h、单书上限 10 000 章、
  总上限 16 MiB、LRU 淘汰）。
- ✅ **发布状态机已落地并验收（T07，Branch B03）**：`publication/PublicationService.java`（`create`/`update`/`withdraw`
  与 `PUBLICATION_BLOCKED`）、`publication/PublicProjection.java`、`endpoint/PublicationOwnerEndpoint.java`、
  `endpoint/PublicationPublicEndpoint.java` 均已完成并在隔离实例上通过 `scripts/halo-test-t07-acceptance.sh`
  与独立安全审查（DEC-019 明确无 `WAIT_*` 状态）。**断言数无法核实**（原写「36 项断言全绿」与 `PROJECT_STATE.md` 的 37 口径不一致，且仓库内只保留了一次未通过的中间轮日志 PASS=26/FAIL=5；断言数随运行数据循环变化，2026-10-24 T9 记录）。
- ✅ **迁移状态机与备份已落地（T10，Branch B07）**：`migration/YuejianMigrator.java` 实现 `migrationState`
  （`REQUIRED → COMPLETED`）流转与幂等升级；`backup/BackupService.java` 实现备份数据包导出、七模型安全补缺恢复
  与状态查询（`ConsoleEndpoint` 3 条备份端点），通过单测与隔离实例验证。
- ✅ **控制台代建/轮换凭据已落地（T16，Branch B08）**：`endpoint/CredentialEndpoint.java` 实现
  `POST /apis/console.api.yuejian.tuchuan.xyz/v1alpha1/credential-secret`，插件代建/轮换固定名 `yuejian-weread` 的
  Halo Secret 并自动关联配置（保住 `yuejian-` 前缀规则且不泄露 Key），经真实浏览器与实例端到端验证。
- 🟡 **真实账号与生产/公网环境边界区分**：隔离实例（127.0.0.1:18090）已获授权执行真实微信读书账号同步验证（成功同步并落库 69 条真实书架数据）；但**生产环境、公网域名解析及外部博客真实可见性**因缺少公网映射与生产环境，仍保持为 **NOT_RUN / BLOCKED**，不得误宣称生产完成。
- 🟡 **索引行为**：仍只验证了「Schema 注册成功 + 启动日志建索引」；`query/`（T06）的排序与分页是**内存排序 + 切片**
  （`ShelfQueryService` 用 `Comparator` + `safeSlice`），**未验证**索引驱动的真实查询性能与 `SortableRequest` 排序分页。
