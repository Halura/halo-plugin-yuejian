# 已知问题、技术债与验证缺口 — 阅间

> 最后核实：2026-12-24，代码基线 `79ae16e`。本文件记录**当前有效的 Bug/技术债/测试与环境缺口/潜在风险**；经用户接受的产品边界在 `KNOWN_LIMITATIONS.md`，历史设计决定在 `DECISIONS.md`，下一步排序在 `ROADMAP.md`。不要把这里每一项都当紧急任务。

## 1. 活跃问题清单

| 编号 | 类型/严重度 | 现象与根因 | 影响/处理建议 | 相关位置 |
|---|---|---|---|---|
| KI-01 | 测试缺口 / 中 | 前端全量单测当前 **4 文件失败**：`notes-readonly.test.ts` 在收集期因缺 `docs/design/ui-refresh/03-private-notes.html` 报 ENOENT；另 4 个用例分别因缺 `01-shelf.html`、`06-discover.html`、`05-stats.html`、`README.md` 失败。2026-12-24 实测 19 文件 15 过/4 败，352 用例 348 过/4 败 | 不是业务回归，是开源化移除了含真实书目的设计稿而测试仍读本地路径。**不要**直接恢复原设计稿进公开库；按 ROADMAP P1-1 提供合成脱敏夹具或改自包含断言；在此之前用 `typecheck`/`lint` 与其余 348 用例作前端回归信号并明确告知结果 | `Holo/ui/tests/{notes-readonly,discover-cover,shelf-grid-pagination,stats-shape}.test.ts` |
| KI-02 | 文档/代码契约漂移 / 中 | 历史 `DEC-030 Q8` 写备份信封 `BackupPackage.SCHEMA_VERSION` 从 1 升 2，影响段也写 1→2；但当前源码 `BackupPackage.java` 实际 **`SCHEMA_VERSION = 1`**，测试按此断言通过；库结构 `YuejianConstants.SCHEMA_VERSION=2` 体现在包内 `dataSchemaVersion`。`BackupPackage` JavaDoc 示例还写 `dataSchemaVersion:1` | 当前导出/恢复与旧 v1 markdown 包兼容已由单测覆盖，未发现丢数据；风险是未来把“版本 2”误当已实现而在此上改格式。按 ROADMAP P1-2 由用户/维护者决定升 2 或正式改文档；改前不得删除旧 markdown 兼容路径 | `Holo/src/main/java/xyz/tuchuan/yuejian/backup/BackupPackage.java`、`BackupService.java`、`BackupServiceTest.java`、`DECISIONS.md` |
| KI-03 | 技术债 / 低（当前无影响） | TD-001：`canonicalizeJar` 用 `LinkedHashMap` 存条目，未来若出现非豁免同名 zip 条目是 last-wins，缺 fail-fast；当前构建 0 重复（已知仅 commonmark 根 `module-info.class` 被明确丢弃） | 依赖升级/新增库若带重复条目可能静默打脏包；按 ROADMAP P2-4 在改构建脚本时加重复检测（保留已知豁免）；当前构建/运行不需紧急处理 | `Holo/build.gradle` 的 `canonicalizeJar`；`KNOWN_LIMITATIONS.md` TD-001 |
| KI-04 | 架构边界 / 中（仅多实例） | 同步互斥 `SyncMutex`、来源门禁 `SourceVisibilityGate`、分页 HMAC 密钥、`WereadGatewayClient` 内存升级告警、`TombstoneAwareWriter` nudge 熔断都在单个 JVM 内；数据库/CR 是共享的 | 单实例工作正常；**多副本 Halo 未支持/未验证**：并发同步、门禁/升级告警不一致、分页令牌跨实例失败可能。当前不要宣称集群就绪；如要集群需分布式锁/共享状态设计 | `sync/SyncMutex`、`sync/SourceVisibilityGate`、`query/PageTokenService`、`weread/WereadGatewayClient`、`repository/TombstoneAwareWriter` |
| KI-05 | 性能未验证 / 中低 | `ShelfQueryService` 用 `entries.listAll()` 后内存排序/切片；索引已声明，但真实大数据量/排序分页性能未压测（旧 R8 仍成立）；`EntryDetailService`/Annotations 等规模行为同样有限 | 个人小到中等书架大概率够用，但不能据此承诺性能；按 ROADMAP P2-2 用合成大批量数据基准（不要用真实阅读数据）；优化前先定验收指标 | `query/ShelfQueryService.java`、`repository/*`、`ModelSchemes` |
| KI-06 | 代码注释/配置文本漂移 / 低 | 多处旧注释仍写过去口径：`plugin.yaml` 注释“七模型/2026-10-24”；`YuejianPrivateNote` JavaDoc 旧 Markdown 文案；`YuejianInitializer` 注释“schemaVersion=1”；`build.gradle` 报错引用已移出公开库的 `FOLLOWUP_DELIVERY.md`；`openapi/branch-*.yaml` 中历史计数/规划路径引用 | 不改变运行行为，但会误导读代码者。按 ROADMAP P3-1 在碰对应文件时顺手对齐；**不要**把它们当真实 schema/行为依据；以代码常量/测试为准 | 上述文件及 `openapi/branch-*.yaml` 注释 |
| KI-07 | 本机 Git 可用性 / 低 | 标准 `git status` 整库扫描在 `Holo/ui` 超时（含大 `node_modules`/`build` 与 iCloud 冲突副本历史）；逐受控路径与 `git ls-files --others --exclude-standard` 可以快速得到准确结果 | 不是仓库损坏/冲突；未来操作可用 `git status -- <显式路径>` 或 `git diff -- <路径>`，避免误判为挂起；根本环境缓解见 ROADMAP P2-3（移出 iCloud/保留工具缓存） | 宿主环境、`Holo/ui/node_modules`、`Holo/ui/build`、`Holo/.local` |
| KI-08 | 构建卫生复发风险 / 中 | 仓库位于 `~/Documents` 下，macOS iCloud 历史上会生成「空格+数字」冲突副本；虽 `processUiResources`/`verifyReadingAssets` 已拦截，根因仍在宿主文件系统 | 失败优先 `./gradlew clean` 后重建，不要手工改校验绕过；长期移出 iCloud（P2-3）；不要将含 `*.cookies`/`secrets.env` 的文件放未忽略目录 | `Holo/build.gradle`、`Holo/ui/build`、`Holo/.local` |
| KI-09 | 历史环境事故教训（防复发） | ① 子任务曾在 worktree 用符号链接替代 `.local/{halo-2.26.1,tools/jdk21}`，Halo 按 work-dir 字符串定位判定插件不存在并删除 9 个插件 JAR（已恢复）；② 成员在共享树留下含明文 cookie 的 `scripts/halo-test/{session-script.txt,set-cookies.js}`（已删除） | 统一在真实主工作树使用隔离实例，不为省空间造 `.local` 软链；secret/cookie 只写忽略目录并及时清理；新增 CI/脚本不得打印凭据 | 本机历史 `.agent-teams` 归档/记忆线索；属操作规范，现行代码无此依赖 |
| KI-10 | 已解除/预防历史教训（验证方法） | ① 2026-12-02 `StatusView.upgradeWarning` 曾因 Halo 运行时 `NON_NULL` mapper 省略 null 键而单测默认 mapper 假绿；已用 `@JsonInclude(ALWAYS)` + `NON_NULL` mapper 断言修复；② 过去用插入退出码/输出或旧 JAR 证据代替被测制品产生假绿；③ Halo 删除异步 GC 后立刻重读计数可能仍旧；④ `Object.getClass()` 被 JSON Bean 反射当属性导致 NOTEBOOKS 同步失败（2026-10-15 修） | 验证必须同时满足：证据由被测对象自身产生、跑在当前构建/已装 JAR/下发资源上、可观测形状在真实运行时配置下断言；JAR 哈希按需核对，H2 文件哈希启动后会变化不可当制品哈希；不要改代码制造“通过” | `endpoint/ConsoleEndpoint`、`support/ApiResponses`；详细历史见 `PROJECT_HANDOFF.md` §6 |
| KI-11 | 历史脚本漂移 / 低-中 | 部分 `Holo/scripts/halo-test-*.sh` 验收脚本停留在旧接口口径：`halo-test-t05-acceptance.sh` 仍用 `markdown`/期望 `text/markdown` 导出；`halo-test-t10-acceptance.sh` 仍断言 `schemaVersion=1`；`weread-test-acceptance.sh` 等也可能与最新协议/字段节奏不同。脚本不在 CI 中，未被当前构建自动执行 | 不能直接把它们当现行回归套件；跑之前先读脚本与现行契约/单测，按需更新后再用；本轮未运行实例脚本，不把历史 PASS 当当前 | `Holo/scripts/*`；最近真机证据/历史说明见 `STATUS.md`、`runbook.md` §4 |

## 2. 已知数据损坏 / 安全 / 隐私风险（非新 Bug）

- **回滚/迁移**：schema v2 降级会被拒绝；只换旧 JAR 不恢复数据会阻塞。回滚必须 H2 快照 + 匹配旧 JAR 成对，不能依赖逻辑备份包或只改版本字段（`DEVELOPMENT.md` §5、`runbook.md` §5）。
- **备份不完整**：`yuejian-backup` 不含凭据/媒体/私有图片文件；恢复后图片引用可能无文件，需另行保留 `plugins/data/plugin-yuejian/media/` 与数据库备份（已知限制 KL-004）。备份包只补缺不覆盖，不能直接当“覆盖式还原”。
- **隐私图片外链**：接受 http/https 外链时浏览器直连第三方，第三方可见访问者 IP/Referer 等；服务端不抓取不代理（设计边界，KL-004）。不要把外链图片误当“本站保证隐私”。
- **图片无 GC**：删除笔记/替换正文可能留下孤儿 `YuejianMedia`/文件；相同内容共享，不要手工盲删。当前无公开媒体路由；`work/plugins/data/plugin-yuejian/media/` 不得暴露成静态目录。
- **公开新鲜度**：24 小时无成功完整书架同步会让访客内容变空（KL-003）；这是防过期公开的隐私门禁，不是数据删除，不要为体验私自放宽。来源隐私核查过期/移出也会阻断发布。
- **凭据**：真实 Key 只在 Halo Secret，历史曾误贴到对话中的 Key 已作废（不要使用/传播）；真实管理口令在 `.local/halo-2.26.1/secrets.env`，不要打印/复制到仓库。历史 DSH 记忆库/会话可能含敏感上下文，位于 `.dsh-meow/`、`~/.dsh/sessions/`（已忽略/外部），退役时按用户数据政策处理，不作为项目文档输入。
- **安全面未覆盖**：没有独立第三方渗透测试报告；历史审计/真机证据只证明已有路径，不保证未来改动。任何放宽 `HtmlSafety`、公开投影、`OwnerGuard`、CSRF/Origin、媒体权限的改动都需重新安全审查。

## 3. 测试/验证缺口（本轮 NOT_RUN 或历史上无证据）

- 本轮未启动 18090，未重跑 `halo-test-*.sh` E2E/真实同步/浏览器 GUI/视觉截图；历史结果（2026-10-29/11-04/11-18/11-19/12-20）只能证明对应历史代码/制品，引用前需按日期/制品核对（见 STATUS）。
- 未验证生产 Halo/域名/反代/Cloudflare Tunnel/真实浏览器线上闭环；历史只读不得当生产部署。
- 未验证 Halo 2.26.2+、Linux/macOS 新版全脚本、Safari/Firefox、多实例/集群、大数据量性能、多设备并发/复杂网络断连/浏览器后退缓存等。
- 无 CI 流水线；现有验证靠本地脚本/单测与人工真机。缺：前端夹具恢复后全量单测；旧/新备份在隔离实例的升级/回滚真机演练（部分历史做过，最新 G-MEDIA 媒体备份无）；`canonicalizeJar` 重复条目 fail-fast 测试；生产备份/恢复演练（禁止在生产破坏性演练）。
- 测试使用合成数据/假上游为主；真实微信读书协议验证历史上由主会话做过（Skill 1.0.6，2026-11-18），但需要有效 Key/网络/上游兼容，不应在文档中声称每次可重复。

## 4. 已接受的产品限制（不在本表重复修复）

见 `KNOWN_LIMITATIONS.md`：KL-001（宿主气泡菜单死按钮，关闭不投入）、KL-002（375px 宿主编辑器 ~471px 最小宽度，已知限制）、KL-003（24h 无成功同步公开页空）、TD-001（重复 zip 条目，见 KI-03）、KL-004（G-MEDIA 首版 PNG/JPEG、无 GC、备份不含媒体、导出不内嵌、外链隐私）。

## 5. 清理 DSH 专属依赖的审计结果

- 在受控源文件/构建/脚本/产品公开文档中 grep 未发现 DSH/Agent Team/记忆系统/DSH 插件/私有目录运行时依赖；仅两份主题适配历史记录提到 `ego-browser`（浏览器工具名），已改为通用 Chromium 表述（无实际运行依赖），其测量/补丁逻辑不依赖 DSH。
- 根 `.gitignore` 保留 `.agent-teams/`、`.dsh-meow/` 忽略项，属于**防止本地 AI 环境记录误入仓库**的卫生规则，不是业务运行依赖；退役后可保留，不构成阻塞。其它项目专属 DSH 脚本/命令/Hook 未在仓库发现。
- 业务代码/测试注释中仍有 4 处历史 Agent 身份称呼（纯注释、不影响行为）：`EntryRepository.java:40`（reviewer1）、`CredentialEndpoint.java:147`（reviewer2）、`EntryRepositoryTest.java:28`（reviewer1）、`WereadCredentialsTest.java:22`（reviewer1）。按“本轮不改业务代码”未动；未来顺带改注释时可替换为“独立复核/安全审查”等通用表述。已归档旧文档中的团队角色引用只作历史，不是现行规范。
- 本机 `.local` 历史证据、`Holo/.local/evidence`、`.agent-teams/`、`.dsh-meow/`、`~/.dsh/sessions/` 仅本地原始记录，不是项目运行或测试必需的资产；需要归档的长期知识已沉淀进本仓库文档。详细清理清单与“保留哪些原始数据”见 `handoffs/PROJECT_HANDOFF.md` §7/§8。
