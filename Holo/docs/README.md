# 阅间（Yuejian）文档索引

> 更新核实：2026-12-24，代码基线 `main@79ae16e`。本索引区分**当前权威依据**与**历史归档**；先按任务选读，不要每次会话读完全部。仓库入口规则见根 `AGENTS.md`。

## 权威顺序

用户最新明确决定 > 当前代码/可复现执行结果/Git 状态 > 本目录现行文档 > `project/archive/` 历史文档 / 本机忽略目录里的历史记录。发现文档与代码冲突：以代码/测试为准，并在 `project/KNOWN_ISSUES.md` 登记或修正文档；不要用旧文档/旧证据覆盖现状。

## 当前有效文档（按任务）

| 文档 | 解决什么问题 / 什么时候读 |
|---|---|
| `../../AGENTS.md`（仓库根） | **默认入口**：项目简介、技术栈、关键目录、常用命令、编码/测试规范、业务红线、导航 |
| `project/handoffs/PROJECT_HANDOFF.md` | **最终交接**：这个项目是什么、做到哪、决定/禁区/未解决/怎么验证、历史教训、DSH 清理清单、原始数据位置 |
| `project/STATUS.md` | **当前事实快照**：最后核实时间、HEAD、完成度、本轮验证结果、阻塞、下一步；恢复进度先读 |
| `project/BUSINESS.md` | 产品定位/用户/边界、核心流程、用户路径、状态机、业务规则、已拍板与否决项、待决定事项 |
| `project/ARCHITECTURE.md` | 当前架构：技术栈、目录/包职责、模块依赖、数据/配置/API/安全边界、主题装配、架构风险 |
| `data-model.md` | 8 个 CR 模型字段/语义、ID/revision、配置/Secret、备份格式（含实际版本冲突）、验证状态 |
| `weread-contract.md` | 微信读书官方 Skill 协议 1.0.6、11 个 `api_name`、错误与升级语义 |
| `openapi.yaml` | **API 契约唯一主干**（33 paths / 38 operations = 37 真实 API 路由 + 1 未实现占位；另有页面路由 `GET /reading` 不在规范）；实现/验证状态看 STATUS，不把占位当可用 |
| `project/DECISIONS.md` | 现行 ADR（背景/决定/原因/影响/重评条件）与已否决方案；改设计、判断“为什么”时读 |
| `project/KNOWN_ISSUES.md` | 活跃 Bug/技术债/环境坑/测试缺口/数据安全隐私风险/DSH 审计结果；当前前端已知失败在此 |
| `project/KNOWN_LIMITATIONS.md` | 经用户明确收口的已知限制（KL-001~004、TD-001），不要重复投入已关闭项 |
| `project/ROADMAP.md` | 下一步 P0—P3/Backlog、目标/完成度/剩余/涉及文件/依赖/验收/风险，接手先做什么 |
| `project/DEVELOPMENT.md` | 新环境恢复、工具版本、安装/构建/测试/Lint/类型检查、隔离实例、端口/目录/日志、网络/代理、开发/测试/生产差异、排障 |
| `runbook.md` | 运维操作：隔离实例启停、插件升级/核验、验收脚本、回滚/灾备/迁移、媒体运维、常见误判 |
| `versions.md` | 版本/依赖锁/构建与官方模板差异/当前制品记录（不把旧 SHA 当永久约束） |
| `../theme-adapter/jyf/PATCH.md`、`compatibility.md` | Jyf 2.0.10 主题补丁/兼容性和多视口历史实测记录；部署/升级主题前按需读 |

> `docs/README.md` 即本项目的文档索引入口（不另建同名 `INDEX.md` 避免两套索引）。根 `README.md` 面向公开访问者说明功能/隐私模型/对比/环境/构建；也链到本索引。

## 历史/仅参考（不要当现状）

| 位置 | 说明 |
|---|---|
| `project/archive/` | 被重写/取代的旧版 ARCHITECTURE、DECISIONS、data-model、runbook、versions 快照（保留历史；计数/方案/链接已过时） |
| `openapi/branch-03.yaml`、`branch-07.yaml`、`openapi/README.md` | M2 契约切片与合并历史（B10 已并入主干；其中“31 path/36 op”等是历史计数，现行以主干/STATUS 为准） |
| `.local/`（仓库外层与 `Holo/.local/`） | 本机忽略的旧内部文档/设计稿/证据/工具缓存/隔离库；不是仓库分发资产，不保证跨机存在；不依赖它们才能继续开发 |
| `Holo/.local/evidence/` | 历史真机/单测/截图证据（本地，可能含真实数据图像）；引用前核对对应制品/日期，不得上传到新外部服务或据此宣称当前/生产通过 |
| 根仓库外层 `.local/open-source-archive/`、`.local/pre-open-source-20261207.git` | 开源前本地归档/镜像（旧 SHA、真实设计稿、内部资料）；仅本机历史，不在公开仓库，不指导当前实现 |

## 推荐阅读顺序

- **新 AI 接手**：`AGENTS.md` → `project/handoffs/PROJECT_HANDOFF.md` → `project/STATUS.md`；按任务再读 `BUSINESS.md`/`ARCHITECTURE.md`/`DECISIONS.md`。
- **改代码**：`DECISIONS.md` 相关决策 + `ARCHITECTURE.md`/`data-model.md` 对应模块 + `openapi.yaml` 相关 path；运行/构建见 `DEVELOPMENT.md` 与 `runbook.md`。
- **准备上线/回滚**：`runbook.md` §5、`DEVELOPMENT.md` §8、`ROADMAP.md` P1-3；**未经用户明确授权不得操作生产**。
- **只想了解项目**：根 `README.md` → `BUSINESS.md`。

## 文档维护规则（简明）

- 普通 Markdown、中文为主、技术标识符保留原文；不保存长对话原文、不复制大段源/逐行说明、不用文件绝对路径（本交接例外标注本机位置时除外）。
- 单一事实源：状态/进度只更新 `STATUS.md`；当前决定更新 `DECISIONS.md`；限制更新 `KNOWN_LIMITATIONS.md`；活跃 Bug/债务更新 `KNOWN_ISSUES.md`；详细字段在 `data-model.md`；不要各文档各写一套互相矛盾的数字。
- 改行为同步改契约/数据模型/测试，只写真正跑过的验证结果；历史文档不删除，被取代时移/复制到 `project/archive/` 并保留只读说明。
- 不为本项目引入新的运行依赖、数据库、MCP、插件或后台服务；DSH 退役后这些文档仍可直接用任意 harness 读取。
