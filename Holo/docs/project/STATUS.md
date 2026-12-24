# 当前项目状态（STATUS）

> **最后核实：2026-12-24 14:50（Asia/Shanghai）**。本文是当前进度、验证结果、阻塞与下一步的主要事实来源；接手先读本文与 `handoffs/PROJECT_HANDOFF.md`。技术定位见 `ARCHITECTURE.md`，业务规则见 `BUSINESS.md`，下一步见 `ROADMAP.md`。

## 1. Git 基线

| 项 | 值 |
|---|---|
| 仓库根 | `<local-repo-root>`（本地目录名保留 Holo；远程仓库 `Halura/halo-plugin-yuejian`） |
| 当前分支 / HEAD | `main` / `79ae16ef148a17ecc2b2ccbf089617f6bfbb8a2c`（2026-12-20，`feat(notes): support external and owner-only private images (G-MEDIA)`） |
| 基准/主分支 | `main`；`origin/main` 与本地 `main` 同一提交；`origin/HEAD -> origin/main`；无其他本地/远程分支，无 tag（开源重写后旧 SHA 已失效） |
| Worktree | 仅主工作树（`git worktree list` 单条）；无 `.worktrees` 活动目录 |
| 本轮代码状态（文档改动前） | 323 个受控文件无 diff；无未跟踪非忽略文件；`Holo/ui` 下 `node_modules/`、`build/` 与根 `.local/` 等均为忽略本地产物。`git status` 整库命令在本机被 `Holo/ui` 忽略目录拖慢/超时（只读核验改用逐受控文件 + `git ls-files --others --exclude-standard`），不是代码冲突 |
| 本轮文档改动后 | **未提交**（用户禁止擅自 commit/push）：修改 12 份 + 新增 13 份（以 `git status` 实际为准，主要是 Markdown；另有 `Holo/docs/openapi.yaml` 仅头部说明文字订正）；无业务代码/配置/依赖改动。详见 `handoffs/PROJECT_HANDOFF.md` §9 |

## 2. 当前完成度与验证结果

### 2.1 本轮真实执行（HEAD `79ae16e`，2026-12-24）

| 检查 | 命令 | 结果 |
|---|---|---|
| 后端单测 | `Holo/`: `source scripts/local-env.sh && ./gradlew --no-daemon --max-workers=1 cleanTest test --console=plain` | **PASS**：BUILD SUCCESSFUL；`build/test-results/test/TEST-*.xml` 汇总 **69 个测试类 / 556 用例 / 0 failures / 0 errors / 0 skipped** |
| 前端类型检查 | `pnpm --dir ui run typecheck` | **PASS**（退出码 0） |
| 前端 Lint | `pnpm --dir ui run lint` | **PASS**：Found 0 warnings and 0 errors（36 files / 96 rules） |
| 前端单测 | `pnpm --dir ui run test:unit` | **FAIL（既有夹具缺口，非本轮代码回归）**：19 个测试文件中 15 过、4 失败；Vitest 统计 352 用例中 **348 过 / 4 过不了**；另 `notes-readonly.test.ts` 因缺设计稿在收集阶段报 ENOENT（0 test）；合计 4 个测试文件失败（3 文件 4 用例 + 1 文件收集失败）。缺的均是被开源化移出仓库的 `Holo/docs/design/ui-refresh/{01-shelf,03-private-notes,05-stats,06-discover}.html` 与 `README.md`。详见 `KNOWN_ISSUES.md` KI-01 |
| 本轮未重跑 | 隔离实例 E2E/浏览器视觉验收/真实微信读书同步/生产验证 | **NOT_RUN**（18090 当前未运行：readiness 000、无监听；不把历史结果当本次） |

### 2.2 功能完成度清单

| 功能模块 | 当前状态 | 实现位置 | 验证依据 | 剩余问题 | 优先级 |
|---|---|---|---|---|---|
| 8 模型/数据层/迁移 v2 | 已实现 | `model/`、`repository/`、`migration/` | 本轮后端单测；历史隔离验收 | 备份信封版本文档冲突；无生产演练 | P1/P2 |
| Halo 生命周期/墓碑保护 | 已实现 | `YuejianPlugin`、`TombstoneAwareWriter`、`StartupTombstoneSweeper` | 本轮单测；历史 T10 验收 | 多实例不适用（JVM 状态） | P2/Backlog |
| 凭据/设置/安全模式 | 已实现 | `config/`、`security/`、`CredentialEndpoint`、`ConsoleEndpoint` | 本轮单测；历史真实实例验证 | 新生产环境需重新验证 | P1（上线前） |
| 微信读书协议 1.0.6/同步 | 已实现 | `weread/`、`sync/` | 本轮单测/夹具；2026-11-18 隔离实例真实账号四组件 SUCCEEDED（历史）；升级软告警 2026-12 已提交/有单测 | 真实同步依赖有效 Key/网络/上游协议；本轮未重跑；请求合并未做（非 bug） | P1（如上线） |
| 书架/详情/目录/划线/统计/发现 | 已实现 | `query/`、`ui/src/reading/` | 本轮前端单测；历史浏览器验收；2026-11-19 P2-8/P2-9 验收 | 大数据量索引性能未测；Safari/Firefox 未承诺 | P2 |
| 私人笔记富文本/HTML/导出 | 已实现 | `note/`、`PrivateNoteEditor.*`、`PrivateNoteEndpoint` | 本轮单测（含 F05/冲突/净化）；历史真机验收 2026-10-29 | Reading 前台无编辑/导出入口为已决定（DEC-031/UX-04）；宿主死按钮 KL-001 不接受修复 | 已收口 |
| 私人图片 G-MEDIA | 已实现并做过真机验收（历史） | `PrivateMediaService`、`YuejianMedia`、`PrivateNoteEndpoint`、Console 编辑器 | 本轮 `PrivateMediaServiceTest`/`PrivateNoteEndpointTest`/`note-editor-images.test.ts`；2026-12-20 隔离实例 PNG/JPEG/权限/重启/导出真机（本地证据，本轮未重跑） | 无 GC/媒体备份；仅 PNG/JPEG；外链隐私边界 KL-004 | P2（长期） |
| 主动公开/白名单/撤回 | 已实现 | `publication/`、`Publication*Endpoint` | 本轮单测；历史 18090 匿名五态闭环 2026-11-04；UI 两步确认 | 24h 新鲜度到期页面空的体验是 KL-003；生产未验 | P1（如上线）/Backlog |
| 备份/恢复 | 已实现 | `backup/`、`ConsoleEndpoint` | 本轮 `BackupServiceTest` 等；历史隔离 E2E | 实际 `BackupPackage.SCHEMA_VERSION=1` 与旧 DEC-030 Q8 写 2 冲突（待收口）；不含媒体/凭据；不覆盖本地 | P1/P2 |
| Console/Reading 双前端 | 已实现 | `Holo/ui/`、`templates/yuejian.html`、`reading-assets.yaml` | 本轮 typecheck/lint/单测（4 个夹具缺口）；历史 UI-R1/R2 与 G-MEDIA 真机 | 全量单测夹具缺口；无 CI；浏览器兼容范围有限 | P1 |
| Jyf 主题适配 | 已实现（部署者需应用主题补丁） | `theme-adapter/jyf/` | 历史 2026-11-16 实装/多视口验证；本轮代码/文档核对 | 主题升级覆盖补丁；插件禁用时菜单死链未自动处理；本轮未浏览器复验 | P1（如上线） |
| 开源与仓库卫生 | 已完成（历史 2026-12-07/08） | 根 README/LICENSE/.gitignore/docs | 本轮 Git 状态/文件审计 | 旧历史细节只在本地归档；公开可见性状态以 GitHub 为准（本地不能证明） | — |
| 生产部署 | **未部署 / NOT_RUN** | 无自动部署脚本范围 | 无生产访问与证据 | 需用户明确授权 + 真实环境/域名/Key/主题/备份/回滚方案 | P1（需拍板） |

## 3. 进行中的工作与阻塞项

- **代码开发状态**：无进行中功能分支、无活动 worktree、无未完成阶段性任务；HEAD 为 G-MEDIA 完成提交，本轮只做文档整理/审计。
- **阻塞当前离线开发/交接的项**：无。项目不依赖 DSH/任何 Agent 团队/记忆服务；运行和开发只需常规 Java/Node/Halo 环境与仓库文档。
- **真实阻塞/风险（不是 DSH 依赖）**：
  1. 前端单测全绿需要处理缺失设计稿夹具（公开仓库不含真实书目设计稿）；
  2. 生产上线未做，且真正阻塞上线的外部条件是用户环境/授权（真实域名、superadmin、微信 Key、Jyf 补丁、生产备份与回滚）。
- **环境事实**：本地隔离 18090 在 2026-12-24 审计时**未运行**；`Holo/.local` 中的 JDK21/Gradle 缓存/H2/历史证据仍在本机（大目录已忽略）；新机器需按 `DEVELOPMENT.md` 重建环境。测试凭据/真 Key 只在本地忽略目录，不应复制到文档或新环境未授权处。

## 4. 下一步（必读顺序与 1—3 件事）

详细验收标准见 `ROADMAP.md`。新人先在目标机器按 `DEVELOPMENT.md` 复现 build/test；接手后最该先做：

1. **确认基线能复现**：在 `Holo/` 按顺序构建两个前端 + `cleanTest test`；接受后端 556 通过、前端 4 个夹具失败为已知事实，不要先改业务逻辑。
2. **修复前端测试夹具基线**（若用户同意改代码）：为 4 个测试提供不泄露真实书目的合成/最小夹具，或把断言改为自包含（设计档案已被开源移出，不能直接把含真实书目的本地归档重新提交）。验收：`pnpm --dir ui run test:unit` 19 文件全绿、348+ 用例无回归。
3. **拍板备份信封版本与后续发布路线**：先与用户确认是仅本地维护、修债还是准备生产上线；若上线，按 `ROADMAP.md` 的 P1 前置条件做生产备份/回滚/主题/公开闭环，不要未经授权直接动生产。上线前不要新增功能（尤其媒体 GC/备份）以免扩大风险。

## 5. 证据位置与边界

- 本轮可复现证据：手动命令结果（上面表）、`Holo/build/test-results/test/TEST-*.xml`（本地生成、忽略）；当前 HEAD、`git worktree list/branch -v` 等。
- 历史真机证据保存在 `Holo/.local/evidence/`（包括 F05、G-MEDIA、P2 等，本地忽略、非公开仓库）；历史规划与详细旧记录在 `.local/open-source-archive/`、`.local/pre-open-source-20261207.git`（开源前镜像）。这些是**保留的原始数据**，不应当作现行文档或依赖；未来清理前如想留档，先由用户决定是否保存到项目外安全位置。
- 无法在本轮核实的：生产环境/域名/Tunnel/生产库/真实生产内容、GitHub 当前可见性、2026-12-20 之后是否有外部改动（本地 HEAD 未变）；完整 DSH 历史对话未逐条读（仅用与项目直接相关的记忆、归档文档、代码/Git 作为依据）。未核实项均不计为已完成。
