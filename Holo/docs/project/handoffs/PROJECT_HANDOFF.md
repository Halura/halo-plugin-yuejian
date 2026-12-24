# 阅间（Holo）最终项目交接记录

> 交接日期：2026-12-24；目的：DSH/相关插件/记忆/团队环境退役前，把未来接手者无法从代码单独恢复的上下文沉淀进仓库普通 Markdown。
> **阅读策略**：先 `AGENTS.md`；恢复进度读本文 + `../STATUS.md`；具体修改再按 `Holo/docs/README.md` 导航。本文不依赖任何旧会话、记忆库或 Agent 团队；来源包括源码、Git、已有公开文档、项目归档文档、项目级长期记忆/团队归档（仅作线索，均以代码/测试/Git 复核）。

## 1. 这个项目是什么

- **名称/路径**：阅间（Yuejian），GitHub `Halura/halo-plugin-yuejian`；本地仓库根 `<local-repo-root>`（目录名 Holo 未改），Gradle 工程在同级 `Holo/` 子目录。
- **定位**：Halo 2.26.1 的个人微信读书档案插件。它把单个微信读书账号的书架、阅读进度、划线/想法、阅读统计单向同步进站长自己的 Halo 博客；**默认全部私密、逐项主动公开**。还提供私人笔记（仅主人，HTML 富文本 + 私有图片/外链）与安全备份/恢复。
- **不是**：不是独立网站/多租户阅读社区；不向微信读书回写、不支持多账号/CookieCloud、不自动发布成 Halo 公开文章、不是生产部署工程；没有 DSH 或任何 AI 运行时依赖。
- **许可/作者**：GPL-3.0，作者 Halura（公开提交身份；不要用旧历史中的真名/邮箱/本机路径）。长度/用户身份：非编程背景的个人站长，需要用通俗中文解释。

## 2. 当前做到哪里（2026-12-24 快照）

- **Git**：`main` = `origin/main` = `79ae16ef148a17ecc2b2ccbf089617f6bfbb8a2c`（2026-12-20 G-MEDIA），唯一分支/工作树、无 tag；开源重写后 106 个提交（旧 SHA 失效）。**本轮文档改动未提交**（禁止擅自 commit/push），业务代码/配置/依赖未改。
- **成熟度**：`1.0.0-alpha.1`，功能面完整并在本地隔离 Halo 2.26.1 多次真机验收过；**生产从未部署**，公开 README 仍为 alpha/早期阶段描述。
- **本轮实测（当前 HEAD）**：
  - 后端 `cleanTest test`：**69 类 / 556 用例全过**（0 失败/错误/跳过）。
  - 前端 `typecheck` PASS、`lint` PASS（0 warning/error）。
  - 前端 `test:unit`：**19 文件 15 过 4 败；352 用例 348 过 4 败；另 1 文件收集失败（0 test）**，原因全是开源移出的 UI 设计稿夹具缺失（见 §6/KI-01），不是新业务回归。
  - 隔离实例 18090 当前**未运行**（readiness 000、无监听）；本轮**未重跑** E2E/浏览器视觉/真实同步/生产验证。历史真机证据（最近 G-MEDIA 2026-12-20）在 `Holo/.local/evidence/`，本地忽略，不是公开仓库资产。
- **功能状态**：详见 `../STATUS.md` §2.2。核心同步、查询、笔记/图片、公开/撤回、备份/迁移、Console/Reading 双端都已实现；已知缺口/限制见 `../KNOWN_ISSUES.md`、`../KNOWN_LIMITATIONS.md`。

## 3. 目前正在处理什么

- **无进行中功能开发**。上一次业务开发是 G-MEDIA（HEAD 2026-12-20，已验收完成）；本轮只做全面盘点、审计、文档整理和交接（不新增功能、不改业务代码、不重构、不升级依赖、不 commit/push）。接手后不是续做某半成品分支，而是从干净基线（main）开始。

## 4. 已经决定的事（必须按此继续）

1. **隐私三红线（用户原话/长期有效）**：私人笔记始终私密；内容逐项主动公开；单微信读书账号、单 Halo 主人（绑定不可换）。DEC-011/017/018/026/029。
2. **存储/ID**：用 Halo CR，不引入外部 DB；sha256 派生稳定 ID 与十进制字符串 revision 不可乱改；划线/想法只 UPSERT 不推断删除；隐私三字段只完整书架同步可写（DEC-006~010）。
3. **并发/一致性**：笔记/发布 409 不自动重试覆盖；保存、迁移、旧备份导入三路径统一 HTML 白名单净化；迁移 v2 只增量、降级 fail-closed；回滚必须 H2 快照 + 匹配旧 JAR 成对（DEC-012/030）。
4. **笔记/图片**：`bodyHtml` 是唯一真身，`legacyMarkdown` 只用于迁移回滚/备份、读取导出不返回；Console 编辑、Reading 只读；Reading 前台移除笔记导出入口但后端/OpenAPI/共享客户端保留（DEC-030/031/UX-04）；图片外链只 http/https，本地仅 PNG/JPEG 私有存储、导出不内嵌、备份不含媒体、无 GC（DEC-032/KL-004）。
5. **公开**：公开 API 只有 5 条匿名只读路由，唯一出口 `PublicProjection` 白名单；公开默认关；预览→确认两步；24h 完整书架新鲜度 + 隐私核查门禁；撤回保留记录但隐藏（DEC-018/019/KL-003）。
6. **安全/运行**：主人必须超管、非超管不支持（DEC-029）；凭据只在 Halo Secret（代建 `yuejian-weread`），ConfigMap 六键白名单，不落日志/备份/文档；无 Docker，本地隔离 18090，不碰生产（DEC-003/004/005/025）。
7. **界面/交互**：UI-R2 后主色用 Jyf 变量 `var(--link-color)` 系 + 薄荷绿/墨绿后备；前台文案面向普通人，无工程黑话/内部 ID/ISO 原文；匹配设计稿布局/结构/动效但不照抄旧暖色板；P2-6 接受身份探测等待、P2-9 保持 320 可滚/375 五 Tab 全显（用户 2026-11-15/17/12-01/12-03 决定）。
8. **开源边界（DEC-033）**：公开仓库保留 Java 包名 `xyz.tuchuan.yuejian`、模型 group `yuejian.tuchuan.xyz`、插件名 `plugin-yuejian`；内部文档/真实设计稿/参考快照已移到本地忽略归档，不再公开；GPL-3.0；GitHub 当前可见性以用户/GitHub 为准（历史曾私有待检查，本地不能证明已公开）。

## 5. 哪些事不能随意改

- **不要改**：稳定 ID/revision 契约、模型 group/version/kind/plural、插件 `metadata.name`/配置名、Secret 前缀规则、原文公开白名单字段、OwnerGuard/CSRF/Origin/`HtmlSafety`/媒体权限校验、`UPSERT_ONLY`、24h 新鲜度门禁、墓碑写保护、备份只补缺与恢复后私密姿态。
- **改前必须评估/先问**：`Holo/docs/openapi.yaml`（单一契约）、`YuejianConstants`、`ModelSchemes`、`ApiResponses`/`ApiErrorCode`、`EntryRepository`、`YuejianPlugin`、`role-templates.yaml`、`settings.yaml`、`build.gradle`/锁文件、`PrivateNoteEditor`/宿主编辑器过滤、`PublicationService`。不要同时改多个分支/工作树覆盖同一文件。
- **不要复活的已否决方案**：Lombok、DevTools haloServer/watch/Docker、前端隐藏/浏览器草稿、自动重试覆盖、未接线 `WhitelistMapper`/`RequestCoalescer`、Markdown 当真身、patch node_modules/硬隐藏宿主气泡按钮、放宽统计 from/to、多账号/多主人、为 P2-9 调回 Tab 间距等（完整见 `../DECISIONS.md` §3）。
- **数据/环境红线**：不清理未提交改动、不 reset/clean/stash/checkout 覆盖用户工作、不删除真实 H2/媒体/证据、不在生产演练破坏性恢复、不写真实凭据到任何文档/Git/日志；本机 `.local` 历史记录不在仓库内，不要把它当源码或本轮验证。
- **不要误信**：`Holo/docs/project/archive/*` 是被取代的旧说明（含过时数字/方案，只作历史）；DSH 记忆/旧会话自述不构成证据；历史“待确认”多数已落地（以代码/现行文档为准）。当前仍有冲突见 §6。

## 6. 历史经验/踩坑（代码本身读不出来的）

1. **假绿三条件**（用户/项目反复强调）：证据必须由被测对象自身产生；必须跑在**实际待验证的当前制品**上（核对已装 JAR SHA-256、下发 JS 哈希/版本，而非文件名/旧日志）；契约可观测形状必须在**真实运行时配置**验证。实例：`StatusView.upgradeWarning` 用默认 ObjectMapper 单测输出 `"key": null` 通过，真机 Halo 的 NON_NULL mapper 省略该键导致 Console 读不到；修法是 `@JsonInclude(JsonInclude.Include.ALWAYS)` + 用 NON_NULL mapper 断言。H2 文件哈希启动后会变，不能当制品哈希；旧 SHA 在开源重写后全部失效，只用于历史故事。
2. **iCloud 冲突副本/打包卫生**：仓库在 `~/Documents` 下，iCloud 会产 `xxx 2.js` 等副本；残留进 JAR/反代资源会导致 Halo 启动卡 `STARTING`（ReverseProxy 并发写）。`processUiResources` 先清目标目录；`verifyReadingAssets` 检查源目录/资源目录/JAR 只有两文件且无「空格+数字」；`canonicalizeJar` 去根 `module-info.class`、排序固定时间戳。TD-001：未来同名 zip 条目仍 last-wins，需 fail-fast（未做）。当前可选环境缓解：把仓库移出 iCloud。
3. **Halo 删除是异步 GC（墓碑）**：删除 CR 后对象可能暂存 `deletionTimestamp`，立即重读计数可能仍是旧值；旧写路径 nudge 可能让墓碑复活。现有三层：读过滤（`ExtensionLiveness`）→ `TombstoneAwareWriter` 对墓碑等待/nudge/复活熔断 → 启动后 `StartupTombstoneSweeper` 补扫（Halo 重启补扫会因索引未就绪漏掉）。测试/脚本需轮询/等待状态收敛，不要立即断言硬数字。
4. **CSRF `Mono.empty()` 的坑**：`CsrfGuard.verify` 成功路径是 `Mono.empty()`；必须紧贴 `peek(exchange)` 检查 token，再 `flatMap` 比较，否则比对成功会被 `switchIfEmpty` 当失败。历史首次真机写入就踩过；改安全代码要保持该顺序并有测试。
5. **网络/SSRF**：微信读书网关经代理 fake-IP 可能解析到 `198.18.x`，被安全地址过滤拒绝；当时用宿主 `/etc/hosts` 指向真实地址解决（环境操作，不在仓库）。**不允许**为连通关闭 SSRF 过滤；换机需查 DNS/代理。
6. **Halo/脚本环境坑**：登录密码错也可能 302 且有限流；角色/ConfigMap/插件状态异步，需轮询并重取 revision（ConfigMap 写入常一次 +2 版本）；`plugin-upgrade` 参数是插件名+JAR 路径；禁用插件后资源未必立刻消失/卸载才删；关闭停实例只用 PID；`Object.getClass()` 曾被误当 JSON 属性导致 NOTEBOOKS 同步失败（已于 2026-10-15 修）。升级/验证看 `DEVELOPMENT.md`/`runbook.md`。
7. **环境事故**：曾在 worktree 里用符号链接替代 `.local/{halo-2.26.1,tools/jdk21}`，Halo 按 work-dir 路径字符串判插件不存在，删了 9 个插件 JAR（已恢复）；共享主树还出现过含明文会话 cookie 的未跟踪文件（已删）。教训：不伪造 `.local` 软链，所有实例操作在主树真实目录；含 secret/cookie 的临时文件只落忽略目录并立即清理；git add 前确认忽略规则，不 `git add -A`。
8. **开源化脱敏**：旧历史有真名/本机路径/内网 IP/真实书架截图/官方文档快照；2026-12-07 镜像备份→移出内部材料/设计稿→filter-branch 重写 170 提交→强推/删旧远程 master→改名；后续任何新增文档/夹具不得重新带入真实书目截图、本机敏感路径、Key、Cookie、私有 Token。公开视频/截图如要放需先确认无真实数据。

## 7. 尚未解决的问题（按现行状态）

- **未验证/未部署**：生产环境与公网真实使用（NOT_RUN）；本轮未重跑实例 E2E/真实同步/浏览器视觉；不要把历史验收当本轮或生产。生产上线前置需用户授权/环境（见 `../ROADMAP.md` P1-3）。
- **测试基线债务**：前端 4 个测试因缺设计稿夹具失败（KI-01）；后端全绿 556。
- **备份信封版本冲突**：实际 `BackupPackage.SCHEMA_VERSION=1`，旧 DEC-030 Q8 写升 2（KI-02）；旧 markdown 包导入有单测，当前未发现丢数据，但未来改格式前必须先决策。
- **已知限制**：KL-001/KL-002 宿主编辑器问题已关闭；KL-003 24h 过期公开页变空；KL-004 图片无 GC/备份不含媒体/导出不内嵌/仅 PNG/JPEG/外链隐私；TD-001 重复 zip 条目；多实例不支持（KI-03~05）。
- **可选/未确认**：媒体备份/GC、真实大数据性能、非超管主人、图片更多格式、集群支持、CI 等均未立项，见 `../ROADMAP.md`。没有未合并分支/worktree/未推送提交；没有 pending 业务需求。
- **不可确认**：生产/域名/Tunnel/生产库实际状态、GitHub 当前 visibility、DSH 原始会话中未读部分；本轮未访问项目外私人数据，也没有虚构。

## 8. 下一步从哪里开始 & 如何验证修改

1. 读 `AGENTS.md` → 本文 → `STATUS.md`；确认 `git rev-parse HEAD` 仍是 `79ae16e` 或用户新提交，读 `git status` 时按显式路径以免 iCloud/大目录拖慢。
2. 按 `DEVELOPMENT.md` 准备环境（JDK21/Node≥22.12/pnpm11.21.0；本机可 `source scripts/local-env.sh`；新机器装标准工具或恢复 `.local/tools/jdk21` 与 `.local/halo-2.26.1` 环境，不复制真实生产凭据）。
3. 验证命令：双前端构建 → `pnpm --dir ui run typecheck`、`lint`、`test:unit`（预期 4 个夹具失败，见 KI-01）→ `./gradlew --no-daemon --max-workers=1 cleanTest test`（预期 69 类/556 过）→ 需要真机时按 `runbook.md` 启 18090/安装当前 JAR，核对实际 JAR 哈希和下发资源再宣称 E2E 通过。修改后至少跑受影响单测 + 全量后端/前端（除已知缺口），必要时隔离实例验证；**不要改业务代码来让测试假绿**。
4. 下一步任务优先级见 `ROADMAP.md`：先确认基线；经用户同意修前端夹具；备份版本先请用户决定；上线需用户授权并完成 P1-3 前置。当前任务只文档，不自动改代码/commit/push。

## 9. 本次交接文档改动与 DSH 清理清单

**新增/更新（全部 Markdown，未提交、未 push）**：

- 新增根 `AGENTS.md`（未来 AI 默认入口/规则/导航）。
- 更新 `Holo/docs/README.md`（文档索引/权威层级）——见该文件；若与下方列表有出入，`git status` 为准。
- 更新 `Holo/docs/data-model.md`、`Holo/docs/runbook.md`、`Holo/docs/versions.md`、`Holo/docs/weread-contract.md`（补注）；更新 `Holo/docs/project/ARCHITECTURE.md`、`DECISIONS.md`、`KNOWN_LIMITATIONS.md`（补注/头部）、`README.md`（根，补交接入口如已加）。
- 新增 `Holo/docs/project/STATUS.md`、`BUSINESS.md`、`DEVELOPMENT.md`、`ROADMAP.md`、`KNOWN_ISSUES.md`、`handoffs/PROJECT_HANDOFF.md`。
- 新增 `Holo/docs/project/archive/` 下 5 份被取代旧文档副本 + `archive/README.md`（仅历史）。
- 修改 `Holo/theme-adapter/jyf/PATCH.md`、`compatibility.md`：把 DSH 浏览器工具名 `ego-browser` 改为通用 Chromium 表述（文档引用，无运行时依赖）。
- `openapi.yaml` 只订正了头部标题/端点类数/历史文档引用的说明文字，**未改任何 path/schema/operation**；未改任何业务代码/配置/脚本/依赖；未 commit/push；未删除用户历史资产。

**DSH 专属依赖审计结果**：

- 业务代码/构建/配置/脚本/运行依赖：**无 DSH/Agent Team/记忆插件/DSH 私有目录引用**。除了 `.gitignore` 里 `.agent-teams/`、`.dsh-meow/` 防误提交忽略项（可保留，非运行依赖）外，公开文档中的 DSH 工具痕迹已转通用表述。未发现仅 DSH 可运行的项目管理脚本（`Holo/scripts/` 是 bash/curl/Halo HTTP 本地测试脚本，与 DSH 无关）。
- **本机原始数据位置（仅本机、忽略/外部，不是项目资产，退役清理前若需留档请用户确认）**：
  - DSH 记忆库：仓库根 `.dsh-meow/memory.db`（及 `sessions/`）；本机 `.dsh-meow`。
  - Agent Team 归档：仓库根 `.agent-teams/archive/*/team.json` 等（历史团队过程记录）。
  - DSH 会话日志：`~/.dsh/sessions/--Users-zhengyouzhen-Documents-Deepseek-Holo--/`（项目历史会话目录；本机 `~/.dsh`）。
  - 旧内部文档/真实设计稿/协议快照：`.local/open-source-archive/`（根仓库外层）；开源前 git 镜像 `.local/pre-open-source-20261207.git`；此前证据 `Holo/.local/evidence/`（如 `backlog-closeout`、F05、G-MEDIA、p28 截图）以及 `Holo/.local/audit/`。
  - 本地测试环境：`Holo/.local/tools/`（JDK/Gradle/pnpm 缓存）、`Holo/.local/halo-2.26.1/`（H2、实例、secrets）；均忽略，不应提交/公开。
- 未来 DSH 退役后，只需保留项目仓库+上述原始数据由用户决定留档；**继续开发不需要 DSH 的记忆/会话/团队/插件**（项目运行也不依赖它们）。如需清理 DSH 相关目录，应由用户明确授权后在 DSH 外进行，本轮未删除任何历史记录/会话/记忆，也未改全局配置。

## 10. 给新 AI 的接手简述（一页版）

> 你在维护一个 Halo 2.26.1 的 Vue+Java 插件“阅间”：单微信读书账号→单站长博客的私人阅读档案，默认私密、逐项主动公开；本地只有隔离 18090 可测，绝不能动生产。当前 main@`79ae16e` 已做完 G-MEDIA；后端 556 单测全绿，前端 typecheck/lint 绿但 4 个测试因开源移出的设计稿夹具而失败（已知，不是 bug）。先读 `README.md` 索引/`STATUS.md`/本交接，按 `DEVELOPMENT.md` 复现；修改前读 `DECISIONS.md` 与相关模块文档，不改稳定 ID/revision/安全门禁/公开白名单/凭据路径，不擅自加功能/依赖/commit/push/碰生产。疑问先向用户确认；用户非程序员，用中文通俗解释。交接结论：**READY（仓库文档已自洽，可脱离 DSH 开发；未做生产上线是未授权外部步骤，不是 DSH 依赖）**。
