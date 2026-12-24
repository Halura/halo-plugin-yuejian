# 架构与产品决策记录（ADR）— 阅间

> 最后核实：2026-12-24，代码基线 `79ae16e`。这是**现行权威 ADR**；完整历史原文（含已被取代的细节、旧阶段讨论、旧路径）见 `archive/DECISIONS_legacy_2026-12-20.md`，历史只作追溯，不得当现状。状态口径：**有效**（已确定且有代码/测试/真机支撑）｜**已解决**（曾列待确认，现已落地）｜**已废弃/否决**｜**待决定**。任何与代码冲突处，以实测代码为准并在 `KNOWN_ISSUES.md` 登记。

## 1. 现行决策索引

| 编号 | 主题 | 状态 | 一句话 |
|---|---|---|---|
| DEC-001 | 仓库/工程落位 | 有效 | 外层仓库为 Git 根；Gradle 工程在 `Holo/`，不二次 `git init` |
| DEC-002 | 本地与生产分离 | 有效 | 本地隔离验收不等于生产通过；生产结论需单独证据 |
| DEC-003 | 隔离实例、无 Docker | 有效 | 本地仅 127.0.0.1:18090 + 独立 H2；不碰生产；不引入 Docker |
| DEC-004 | JDK 21 隔离 | 有效（环境相关） | 基线 Java 21；受限本机用 `.local/tools/jdk21` + `local-env.sh`，新环境可正常安装 |
| DEC-005 | Halo 兼容口径 | 有效 | 编译 2.26.0 BOM、运行 2.26.1；2.26.2+ 未验证 |
| DEC-006 | 存储选型 | 有效 | 用 Halo CR，不引入外部数据库 |
| DEC-007 | 稳定 ID | 有效 | sha256 派生 ID 不可变；新模型/媒体按各自规则 |
| DEC-008 | revision | 有效 | metadata.version 转十进制字符串；不要 JS number |
| DEC-009 | 上游删除语义 | 有效 | 划线/想法 UPSERT_ONLY，不推断删除 |
| DEC-010 | 隐私字段写入口 | 有效 | 只完整书架同步可写 `inShelf/sourceSecret/privacyCheckedAt` |
| DEC-011 | 单账号单主人 | 有效 | 单微信读书账号 + 单 Halo 主人，绑定不可换；State 不存 Secret |
| DEC-012 | 冲突处理 | 有效 | 笔记/发布 409 不自动重试覆盖 |
| DEC-013 | 内容净化 | 有效（被 F05 演进） | 旧 Markdown 白名单 + HTML 净化双层演进；现由 DEC-030/032 细化 |
| DEC-014 | 分页令牌 | 有效 | HMAC-SHA256 不透明令牌，10min TTL，绑 owner/上下文 |
| DEC-015 | 同步互斥/门禁 | 有效 | 进程内互斥 + 三重门禁；请求合并未落地，死代码已删 |
| DEC-016 | 错误模型 | 有效 | 统一 `ApiErrorCode`/Failure；瞬时错误与致命升级/认证区分 |
| DEC-017 | API 分组 | 有效 | P/O/C 三组前缀与不同门禁；原始 CR group 不对普通用户开放 |
| DEC-018 | 公开投影 | 有效 | 5 条只读匿名路由；`PublicProjection` 逐字段白名单唯一出口 |
| DEC-019 | 发布状态机 | 已解决 | `PUBLISHED/WITHDRAWN/SUSPENDED`，无 `WAIT_*`；已实现验收 |
| DEC-020 | 主题适配 | 已解决 | Jyf 2.0.10 + 主题侧 `patches/layout.html`；`/reading` 上线；导航历史未应用 |
| DEC-021 | 前端技术栈 | 有效 | Vue 3 + TS 6 + Vite 8；Console/Reading 双入口；沿用 Halo 组件 |
| DEC-022 | 依赖锁定 | 有效 | Gradle lockfile 全配置 + pnpm 精确版本；变更需重锁+回归 |
| DEC-023 | 官方脚手架 | 已采用后差异保留 | 基于 create-halo-plugin 骨架，但构建/打包有明确差异，见 versions |
| DEC-024 | Lombok | 否决 | 不引入 Lombok；模型手写 getter/setter |
| DEC-025 | Halo DevTools 运行模式 | 否决/禁用 | 只用 DevTools 依赖，不执行 `haloServer/watch`（Docker 禁令） |
| DEC-026 | 前端隐藏作隐私 | 否决 | 不以前端隐藏代替服务端边界；草稿不写浏览器持久存储 |
| DEC-027 | 冲突自动重试 | 否决 | 笔记/发布 409 自动覆盖被禁止 |
| DEC-028 | 同步作业列表占位 | 有效（占位） | `GET O/sync-runs` 保留 OpenAPI 占位，源码无此路由，不可调用 |
| DEC-029 | 主人身份 | 有效 | 主人必须 Halo 超级管理员；非超管主人不支持 |
| DEC-030 | F05 笔记编辑器/HTML | 有效（有例外，见下） | Console 富文本；`bodyHtml` 唯一真身；迁移 schema v2；Q4 展示部分被 DEC-031 覆盖；Q7/Q8 后续变化 |
| DEC-031 | Reading 导出入口 | 有效 | 移除 Reading 前台笔记导出入口；后端/共享客户端导出保留 |
| DEC-032 | G-MEDIA 私有图片 | 有效 | 外链+PNG/JPEG 私有存储；导出不内嵌、备份不含、无 GC |
| DEC-033 | 开源化仓库边界 | 有效 | 改名 halo-plugin-yuejian、历史重写脱敏、内部资料移出、GPL-3.0；保留 Java 包名/模型 group |

## 2. 关键 ADR（背景—决定—原因—影响—重评条件）

### DEC-006：用 Halo 自定义模型持久化，不引入外部数据库

- **背景**：插件运行在 Halo 内，已有 CR/ConfigMap/Secret 与备份恢复机制；个人站点不希望再运维数据库。
- **决定**：8 个模型走 `SchemeManager` 动态注册，group `yuejian.tuchuan.xyz/v1alpha1`；不建外部 DB。
- **原因**：随 Halo 部署/备份；数据本地；零额外运行时。**影响**：注销不等于删除；`ModelSchemes` 是唯一注册入口；H2 只用于本地隔离验收，生产用 Halo 自己的数据库。
- **重评**：数据量/查询性能成为实际瓶颈，且 Halo CR 索引无法满足时再评估。

### DEC-007 / DEC-008：稳定 ID 与字符串 revision

- **背景**：同步会反复 upsert，不能用随机/自增 ID；长整型 revision 超出 JS 安全整数。**决定**：`StableIds` 用 sha256 派生 `e-/a-/s-/p-`，媒体 `med_<32hex>`；revision 一律十进制字符串（`Revisions.of`，null→"0"），写请求 `If-Match`/`expectedRevision`。
- **影响**：改 ID 算法或 revision 类型会导致重复数据/丢更新/前端精度错误；不得擅自改动。旧模型 name 规则与 Halo name 兼容性已在真机验证。**重评**：只有提供全量迁移+回滚方案且未来模型确需更换键结构时。

### DEC-009：划线/想法只 UPSERT，不推断删除

- **背景**：虽然旧计划描述了完整快照可标记删除，但微信读书 notebook/review 接口并未证明会返回完整集合；误判缺页为删除会永久丢用户标记。
- **决定**：只 upsert；不因某页没有某条就标 `sourcePresent=false` 或删除。代码中已有 `sourcePresent/lastSeenRun/sourceHash` 不代表启用了删除检测。
- **影响**：上游已删除的条目可能长期留在本地缓存，UI 文案需避免声称“已核实删除”。**重评**：只有拿到官方明确完整快照语义并处理分页失败/空页，且有独立真机证明后才可改。

### DEC-010：隐私三字段唯一写入口

- **背景**：书架增量/发现/单书详情都可能写条目，如果这些路径能用 null/默认值覆盖，会把私密书误公开或将移出书写回书架。
- **决定**：`inShelf/sourceSecret/privacyCheckedAt` 只允许完整书架同步专用仓库入口写；其它来源入口（`mergeFromSource`）若提交这三个字段则整单 `VALIDATION_FAILED`，其它字段按白名单非 null 合并。
- **影响**：新增写入路径必须遵守该分流，否则测试/待发布校验会给出错误隐私状态。**重评**：只有重新设计条目来源模型并迁移全部字段时。

### DEC-011 / DEC-029：单账号单主人；主人必须是超级管理员

- **背景**：设计定位是个人独立博客的专属档案，不是多租户；Halo RBAC 的路由分组与 owner 角色模板对普通用户有缺口（旧 C1/N2 缺口未完整补齐），而超级管理员能通过 Halo 原生权限，再由 `OwnerGuard` 精确绑 `boundOwnerUsername`。
- **决定**：只支持一个微信读书账号、一个 Halo 主人；绑定首次写入后不可换；主人必须 Super Admin；`role-templates.yaml` 的 owner 模板故意不完整、保留作历史/非超管参考，不能据此开放普通用户。
- **影响**：非超管主人明确不支持；不要把 `requireConsoleAccess` 或 OwnerGuard 改成“有 owner 角色即可”。**重评**：若产品决定支持普通账号，先补全 uc 读/备份规则、OwnerGuard 不依赖超管假设并由用户确认、独立安全测试通过。

### DEC-012 / DEC-027：409 不自动重试覆盖

- **决定**：私人笔记与发布写冲突返回 409（含 `expectedRevision` 不匹配、创建已存在、删除冲突等），前端保留用户输入并让用户重新载入/确认；不自动重试写。**原因**：后台/多标签页并发下自动覆盖会把用户唯一私密正文冲掉；隐私与数据丢失比“少弹一次窗”重要。**重评**：除非产品提供明确的合并/版本历史能力，否则不改。

### DEC-013 / DEC-030 / DEC-031：HTML 唯一真身与安全净化；导出入口分离

- **背景**：原 T05 私人笔记是 Markdown；F05 用户审阅后选 Console 宿主富文本编辑器 + HTML 存储（方案 B），Reading 只读。Markdown 往返、私有图片等被反复评估。
- **决定（DEC-030）**：`bodyHtml` 唯一真身、`bodyFormat=HTML`、上限 512KiB/超限 413（迁移不截断）；`legacyMarkdown` 仅冻结用于回滚/备份，读取/导出不返回；保存/迁移/旧备份导入三条路径必须走 `HtmlSafety`；Console 自建受限 `yuejianImage` 节点并禁用会产不安全内容的宿主扩展；Markdown 旧客户端 400；迁移 schema 1→2 逐版本，旧 JAR 拒降级；不新增错误码（F05 范围）；备份要含旧正文且旧备份可导。
- **案例例外/更正**：
  - **Q4**“本批只导出 HTML、Reading 有导出入口”被 **DEC-031** 覆盖：用户 2026-11-14 决定移除 Reading 前台笔记导出入口；**后端端点/OpenAPI/共享客户端能力保留**。
  - **Q7**“暂不做图片”已被 **DEC-032** 取代。
  - **Q8** 历史影响写“`BackupPackage.SCHEMA_VERSION` 1→2”，但当前源码实际为 **1**（`BackupPackage.java`），旧 v1 markdown 包靠解析兼容；这是待收口冲突，见 `KNOWN_ISSUES.md` KI-02，不要照搬旧文字。
- **原因**：HTML 富文本在宿主编辑器下体验好，但必须用最严白名单防 XSS/隐私外泄；旧 Markdown 只作迁移回滚路径。**影响**：改 `HtmlSafety`、`PrivateNoteEditor`、`NoteHtmlMigration`、`BackupService` 均需同步三路径测试与安全回归；不要把 `legacyMarkdown` 返回给前端。**重评**：宿主编辑器提供稳定安全过滤 API 时可重新评估菜单限制（KL-001 已关闭，不反复提）。

### DEC-015：同步互斥与可见门禁

- **背景**：同步会改书架/笔记/统计与公开可用状态，同时跑两轮会互相覆盖，出站配额也有限。
- **决定**：进程内 `SyncMutex`（同请求复用、不同请求 409 `SYNC_BUSY`）+ `SourceVisibilityGate` 内存门禁 + 库内 `sourceVisibilityReady`/`lastSuccessfulShelfAt` 三重门禁；同步开始就关内存门禁、库内先置 false，完整书架成功才重开；定时循环 60s tick、需手动成功过一次、失败冷却 30min；**请求合并 `RequestCoalescer` 未落地并已删除**。
- **原因/影响**：保证公开面绝不在同步中间/失败时露出半成品数据；互斥/门禁不是分布式锁，多实例共享数据库时仍可能竞态（已列风险）。**重评**：多实例部署前必须换成分布式协调；单实例可保持简单实现。

### DEC-017 / DEC-018：API 三组与公开白名单

- **决定**：P=`api.yuejian.tuchuan.xyz`、O=`uc.api...`、C=`console.api...`，原始模型 group 不给 anonymous/authenticated；P 只有 5 条只读 GET，唯一出口 `PublicProjection` 逐字段构造；O/C 写验证 CSRF+Origin；公开页默认关，发布需预览确认与 24h 新鲜度；原始模型 CRUD 是 Halo 超管通用 API，不在本插件 OpenAPI 重复描述。
- **原因**：安全边界靠服务端/契约，不靠前端隐藏；公开面不能无意增加字段。**影响**：给 P 加路由/字段必须先说明访客可见性影响并改 OpenAPI/测试；详见 `openapi.yaml` 与 `BUSINESS.md`。**重评**：产品增加公开类型时。

### DEC-019：发布状态机（已解决的历史待确认）

- **决定**：`PUBLISHED/WITHDRAWN/SUSPENDED`，无 `WAIT_*`；预览→确认两步；BOOK/摘录/STATS 全覆盖；发布 `sourceHash` 防内容变化误发；撤回改状态保留记录；父/子发布关联。原 B02 中“owner/时点未定”等已由 T07/B03 落地，不再待确认。

### DEC-020：Jyf 主题适配（已解决）

- **历史问题**：Jyf 2.0.10 根目录没有 `templates/layout.html`，Halo 回退核心布局导致 `/reading` 无主题导航；Planet/Earth 等也被验证过存在布局缺口。**决定**：采用路径 A——Jyf 2.0.10 重打包并加一份主题侧最小 `patches/layout.html`（组合主题 header/footer/样式，不复制全量主题），插件模板 `yuejian.html` 用 layout 契约；主菜单在 Console 外观→菜单加「阅间」→ `/reading`；`nav-entry.html` 未应用。**影响**：主题升级会覆盖补丁，需重打并复测；插件禁用时主菜单可能留死链（未自动移除，NOT_RUN）；第三方主题需各自验证。

### DEC-028：`GET O/sync-runs` 列表占位

- **背景**：计划/旧契约提过作业列表，但实际只有创建与单条查询；B04 讨论过删除占位还是保留。
- **决定**：保留 OpenAPI 占位说明、源码不实现，调用者不得依赖；当前 37 条真实 API 路由不含该列表。**重评**：用户明确需要作业历史列表并接受契约变更时，另按 CCP/测试实现。

### DEC-032：G-MEDIA 私人笔记图片

- **背景**：F05 因安全/范围暂缓图片；用户授权后补齐本地图片与外链能力。**决定**：外链 http/https 原样保存、服务端不抓不代理；本地仅 PNG/JPEG（内容识别+完整解码），≤5MiB/边≤4096/总像素≤16M，按 SHA-256 存私有 media 目录，仅主人按归属+哈希读取；HTML 白名单/custom node/导出/备份按 `BUSINESS.md` §4.2；首版不做删除/GC/媒体备份/格式转换。
- **影响/原因**：满足隐私红线且不新增依赖；外部链接打开会向第三方暴露访问者 IP/请求信息（已知边界）；备份恢复后图片可能缺文件。**重评**：未来若用户需要 GC/媒体备份/WebP，分别评估，不擅自扩。当前实现/测试接入见 `PrivateMediaService`、`PrivateNoteEndpoint`、`PrivateNoteEditor`、`ui/tests/note-editor-images.test.ts`。

### DEC-033：开源化仓库边界（2026-12-07/08/10）

- **背景**：开源前审计发现旧历史有真名/邮箱/本机路径/内网 IP/真实书架截图/官方文档快照/缺 LICENSE 等敏感与合规问题；用户选择重写历史脱敏并把内部材料移出公开库。
- **决定**：仓库改名 `Halura/halo-plugin-yuejian`，默认分支 `main`（旧 `master` 已并入/删除），使用 `LICENSE` GPL-3.0；全部提交历史重写（旧 SHA 失效，镜像备份在本地 `.local/pre-open-source-20261207.git`，内部文档在 `.local/open-source-archive/`）；**保留 Java 包名 `xyz.tuchuan.yuejian`、模型 group `yuejian.tuchuan.xyz`、插件 metadata.name `plugin-yuejian`**；公开文档不再引用旧内部规划/真实数据设计稿/官方资料快照。
- **影响**：不要用旧 SHA 找代码，不要要求恢复被移出的内部文档进 git；私有图片/设计稿/真实书架数据绝不重新提交；GitHub 可见性由用户确认（历史上保持私有待检查，后续公开状态以 GitHub 实际为准，本仓库不能证明）。**重评**：仅用户决定更改开源/发布策略时。

## 3. 已否决/不要再提的方案

- DEC-024 Lombok、DEC-025 DevTools `haloServer/watch`、DEC-026 前端隐藏/浏览器草稿存储、DEC-027 自动重试覆盖、未接线的 `WhitelistMapper`/`RequestCoalescer`（T6.6 已删除，源码从历史提交找）、把 Markdown 直接当最终体/返回 `legacyMarkdown`、把宿主编辑器高亮/字体颜色死按钮硬隐藏/patch node_modules（KL-001）、374px 以下乱调 Tab 间距（P2-9 保持 320 可滚/375 全显）、为 P2-6 给访客首帧多发 books 请求（用户决定接受身份探测等待）。这些决定背后的用户目标比“代码更优雅”优先；除非用户明确改变范围，不要重新提出或擅自实施。

## 4. 无法恢复的决策与限制

- 旧 DSH 会话/团队记录/记忆只能作为线索，已把对代码和未来维护有影响的部分沉淀进本仓库；未能读取的私有历史不作为现状依据。生产部署相关决定未在代码里发生（本机从未部署到生产），仍待用户拍板（见 ROADMAP）。
- 完整旧记录细节在 `archive/DECISIONS_legacy_2026-12-20.md`；其中 T02/T04 等历史“待确认”若与现行代码/本文冲突，以现行代码+本文为准。
