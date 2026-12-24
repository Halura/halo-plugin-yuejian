# AGENTS.md — 阅间（Holo / halo-plugin-yuejian）

本文件是 AI/开发者接手项目的默认入口，只放长期有效、必须遵守的规则和导航。详细事实按需阅读，不要每次会话全部加载。

## 项目是什么

- **阅间（Yuejian）** 是 Halo 2.26.1 的个人阅读档案插件：把单个微信读书账号的书架、进度、划线/想法、阅读统计单向同步进自己的 Halo 博客。
- **默认全部私密，逐项主动公开**：访客只能看到主人显式发布并仍满足新鲜度门禁的内容；私人笔记始终只有主人可见。
- 仓库根就是 Git 根；Gradle 工程在 `Holo/`。GitHub 仓库名 `Halura/halo-plugin-yuejian`，本项目为 GPL-3.0（同类项目对照见 README）。

## 技术栈

- 后端：Java 21、Gradle 9.4 Wrapper、Halo Plugin DevTools 0.8.0、Spring WebFlux/Reactor；编译用 Halo API/BOM 2.26.0，运行验证基线 Halo 2.26.1。
- 数据：8 个 Halo 自定义模型（CR）+ ConfigMap + Secret + 私有媒体文件；不引入外部数据库。
- 前端：Vue 3.5.43、TypeScript 6.0.3、Vite 8.3.3、Vitest 5.0.3、oxlint 1.87.0、pnpm 11.21.0；双入口 Console UI + Reading 前台。
- 微信读书：官方 Skill 协议 1.0.6，调用 `https://i.weread.qq.com/api/agent/gateway` 的 11 个 `api_name`；协议细节见 `Holo/docs/weread-contract.md`。

## 关键目录

| 路径 | 内容 |
|---|---|
| `Holo/src/main/java/xyz/tuchuan/yuejian/` | 后端源码；包职责见 `Holo/docs/project/ARCHITECTURE.md` |
| `Holo/src/main/resources/` | `plugin.yaml`、Setting/Role/ReverseProxy、前台模板 `templates/yuejian.html` |
| `Holo/ui/src/` | `console/` 管理端、`reading/` 前台、`shared/` 客户端与契约；测试在 `Holo/ui/tests/` |
| `Holo/scripts/` | 构建环境、隔离 Halo 实例、验收脚本（仅本地测试用） |
| `Holo/docs/` | 项目文档；索引 `Holo/docs/README.md` |
| `Holo/theme-adapter/jyf/` | Jyf 2.0.10 的最小布局补丁与兼容性记录 |
| `Holo/.local/`、`.local/`、`.agent-teams/`、`.dsh-meow/` | 本机工具/证据/历史记录，均已忽略，**不依赖它们才能开发或运行** |

## 常用命令（默认在 `Holo/` 内执行）

```bash
source scripts/local-env.sh                  # 本机受限环境需要；新机器若 JDK21/缓存正常可不执行
pnpm --dir ui install --frozen-lockfile
pnpm --dir ui run typecheck
pnpm --dir ui run lint
pnpm --dir ui run test:unit
pnpm --dir ui run build                      # Console → ui/build/dist
pnpm --dir ui run build:reading              # Reading → ui/build/dist-reading
./gradlew --no-daemon --max-workers=1 cleanTest test
./gradlew --no-daemon --max-workers=1 build  # 先构建两个前端，否则 Gradle 故意失败
```

- **构建顺序**：先两个 `pnpm build*`，再 Gradle `build`；Gradle 只复制前端产物，不会自动构建前端。打包前会检查 `static/reading` 恰为两个文件，残留的 iCloud 冲突副本会让构建失败，必要时 `./gradlew clean` 后重建。
- **测试假绿防护**：后端用 `cleanTest test`，不要只看 `UP-TO-DATE`；验证运行中的实例时必须核对实际安装的 JAR/下发资源就是当前构建。
- 前端全量单测当前有 4 个测试文件失败（3 个文件中的 4 个用例 + `notes-readonly.test.ts` 收集期缺夹具，19 文件中 15 过/4 败、352 用例 348 过/4 败）；原因见 `Holo/docs/project/KNOWN_ISSUES.md` KI-01。不要为它擅自改业务代码，先读账本。
- 本地隔离实例仅 `127.0.0.1:18090`：`scripts/halo-test-start.sh`、首次 `scripts/halo-test-setup.sh`、停止 `scripts/halo-test-stop.sh`。账号/口令在 `Holo/.local/halo-2.26.1/secrets.env`，**不打印、不入库、不写进文档**。

## 不可违反的业务红线

1. **私人笔记始终私密**：不进入任何公开 DTO；草稿不写 `localStorage`/`sessionStorage`/IndexedDB；不改造成公开 Post。
2. **逐项主动公开**：只有主人显式发布的条目/字段才可被访客看到；匿名面只有 5 条只读 API，唯一投影出口是 `publication/PublicProjection`，不得直接序列化原始模型；未勾选字段不返回。
3. **单微信读书账号 + 单 Halo 主人**：绑定后不可更换；主人必须是 Halo 超级管理员（DEC-029），不要放宽成普通登录用户。
4. **凭据只进 Halo Secret**：不写 ConfigMap、模型、备份包、日志、响应或文档；只记录 Secret 名称和配置方式（Console 插件设置/凭据代建端点）。
5. **内容与删除语义**：划线/想法同步只做 UPSERT，**绝不推断删除**（DEC-009）；隐私三字段 `inShelf/sourceSecret/privacyCheckedAt` 只能由完整书架同步的专用仓库入口写入（DEC-010）。
6. **乐观并发**：笔记和发布的 revision 冲突返回 409，交用户处理，**绝不自动重试覆盖**（DEC-012）。
7. **私有图片**：只允许 PNG/JPEG 存 `<plugins>/data/plugin-yuejian/media/`（绝不写公开附件库）；外链只允许 http/https；导出不内嵌、备份暂不含媒体（DEC-032）。
8. **稳定 ID 与 revision**：`StableIds` 的 sha256 派生 ID、revision 十进制字符串是既有数据契约；改动会导致重复数据或前端精度问题，未经迁移方案不得改。
9. **生产隔离**：未经用户明确授权，不部署、不启停/修改生产 Halo（历史提及 8090、`halo.service`、Cloudflare Tunnel）、不执行生产破坏性卸载/恢复演练；不要在真实阅读内容或真实 Key 上做测试。

## 编码与验证规范

- 精准改动：只改与任务直接相关的内容；不顺手重构、升级依赖、改契约或删除既有废弃代码。新增依赖/改 `openapi.yaml`、`YuejianConstants`、`ModelSchemes`、`ApiResponses`、`plugin.yaml`、`build.gradle` 等共享契约文件前先确认授权。
- 契约单一来源：API 以 `Holo/docs/openapi.yaml` 为准；模型字段以 `Holo/docs/data-model.md` 和 `model/` 为准；项目级决定以 `Holo/docs/project/DECISIONS.md` 为准。行为变化同步文档与测试，不改 `.local` 里的旧证据来冒充新验证。
- 验证四态：`PASS / FAIL / BLOCKED / NOT_RUN` 只表示是否真实执行。不要把计划、历史汇报或 Agent 自述写成事实；单元测试通过也不等于真机/生产通过。
- 安全相关改动必须保留：写端点 CSRF + Origin + 主人/Console 门禁；统一 `ApiResponses.wrap` 错误映射与 `no-store`；HTML 净化统一走 `HtmlSafety`；媒体上传校验内容而非文件名；日志/错误/备份不得泄密。
- 默认中文说明，首次出现的术语用通俗表述；完成时报告改动、验证命令/结果、未验证部分和风险。

## 文档导航（按任务读）

| 你要做什么 | 先读 |
|---|---|
| 接手/恢复当前进度 | `Holo/docs/project/handoffs/PROJECT_HANDOFF.md` → `STATUS.md` |
| 理解产品、流程与用户决定 | `Holo/docs/project/BUSINESS.md` |
| 改代码前定位模块 | `Holo/docs/project/ARCHITECTURE.md` → 对应包/文件；数据看 `Holo/docs/data-model.md` |
| 开发/运行/恢复环境 | `Holo/docs/project/DEVELOPMENT.md` → `Holo/docs/runbook.md` |
| 为什么这样设计/不能乱改什么 | `Holo/docs/project/DECISIONS.md` |
| 已知 Bug/债务/限制 | `Holo/docs/project/KNOWN_ISSUES.md`、`KNOWN_LIMITATIONS.md` |
| 下一步优先级与验收标准 | `Holo/docs/project/ROADMAP.md` |
| 全部文档与历史归档说明 | `Holo/docs/README.md` |

权威顺序：用户最新明确决定 > 当前代码 + 可复现执行结果 + Git 状态 > 现行文档 > 历史归档/本地证据。归档（`Holo/docs/project/archive/`）只作历史追踪，不能当成现状依据。本项目**不依赖 DSH、任何模型供应商、任何 Agent 团队或记忆系统**；所有续接信息都在仓库文档与代码中。
