# 阅间（Yuejian）文档索引

> 本文件是 `docs/` 的入口。新增文档前先读第 7 节的「放哪里」规则。
> 建议接手顺序：`project/PROJECT_STATE.md` → `project/ARCHITECTURE.md` → `project/DECISIONS.md` → `project/HANDOVER.md`。

## 0. 状态图例

| 状态 | 含义 | 能不能改 |
|---|---|---|
| **现行** | 还会继续更新的文档 | 可以改，但本次整理只允许改其中的路径引用 |
| **冻结** | 已签收的过程文档（含 `文件:行号`、提交哈希等引用） | **只能移动，不能改内容** |
| **作废** | 已被完全取代、且没有现行文档引用 | 目前没有此类文件 |

## 1. 目录结构

```
docs/
├── README.md          ← 本文件（索引）
├── MOVED.md           ← 文档移动对照表
│
├── openapi.yaml       ← 契约主干（不要移动）
├── contract-freeze.md ← 契约冻结口径（不要移动）
├── data-model.md      ← 数据模型契约（不要移动）
├── weread-contract.md ← 微信读书协议契约（不要移动）
├── openapi/           ← 契约切片目录
│
├── runbook.md         ← 本地运行手册（不要移动）
├── versions.md        ← 版本与依赖矩阵（不要移动）
│
├── baseline.md  decisions.md  progress.md  references.md   ← 记录型文档
│
├── project/           ← 现行项目文档（15 份 + handoffs/ 21 份）
└── history/           ← 冻结批次文档（13 份，按批次分组）
```

## 2. 契约区（`docs/` 根，**不要移动**）

| 文件 | 用途 | 状态 | 为什么不要移动 |
|---|---|---|---|
| `openapi.yaml` | **唯一契约主干**：31 paths / 58 schemas / 258 处 `$ref`、0 悬挂 | 现行（冻结主干，改动须走 CCP） | `scripts/weread-test-acceptance.sh` 运行期真实 `open()` 读取它 |
| `contract-freeze.md` | B02 公共契约冻结口径（与 `openapi.yaml` 配套阅读） | 现行 | 与 `openapi.yaml` 是配套关系，单独搬走会把配套拆散 |
| `data-model.md` | 数据模型（T02 已实现并通过单元测试与隔离实例验收） | 现行 | `contract-freeze.md` 正文与 `src/main/java`、`src/test` 注释按路径引用 |
| `weread-contract.md` | 微信读书协议适配契约（T03） | 现行 | `scripts/weread-test-acceptance.sh` 按路径真实读取它 |
| `openapi/README.md` | 契约切片目录机制（M2） | 现行 | 与 `openapi.yaml` 同目录语义 |
| `openapi/branch-03.yaml` | B03 契约切片（6 条路径已全部并入主干） | 冻结（切片） | `ui/src/shared/api.ts` 有 10 处注释按此路径引用 |
| `openapi/branch-07.yaml` | B07 契约切片（3 条路径已全部并入主干） | 冻结（切片） | 同上，与主干配套；是否归档待定 |

## 3. 运行手册与版本

| 文件 | 用途 | 状态 | 为什么不要移动 |
|---|---|---|---|
| `runbook.md` | 本地运行手册（T01 + T02 实测版：构建、启停、验收命令） | 现行 | `build.gradle` 的报错提示按路径写「请先按 docs/runbook.md 执行」 |
| `versions.md` | 版本与依赖矩阵（实际下载、解析、运行验证过的版本） | 现行 | `build.gradle`、`scripts/local-env.sh` 注释按路径引用 |

## 4. 现行项目文档（`project/`，15 份）

| 文件 | 用途 | 状态 |
|---|---|---|
| `project/PROJECT_STATE.md` | **项目当前状态（接手入口）**：完成度、已验证边界、安全红线 | 现行 |
| `project/ARCHITECTURE.md` | 分层架构（L1–L5）与模块边界 | 现行 |
| `project/DECISIONS.md` | 项目级技术决策记录（DEC-001…） | 现行 |
| `project/HANDOVER.md` | AI 接手总览（做完了什么、文档该信哪份、下一步） | 现行 |
| `project/BACKLOG.md` | F05 收尾后的待办清单（P0 / P1 / P2 / 环境） | 现行 |
| `project/BACKLOG_CLOSEOUT.md` | 待办收尾执行记录（BL-01b～BL-11a 逐项定稿、四态总账、三大边界与提交追溯） | 现行 |
| `project/BACKLOG_EXECUTION_PLAN.md` | 待办收尾的执行计划（BL 批次的任务拆分、验收口径与执行顺序） | 现行 |
| `project/BRANCH_PLAN.md` | Branch 划分与执行阶段（M1–M3 机制） | 现行 |
| `project/MERGE_PLAN.md` | 多 Branch 合并回主干的规划 | 现行 |
| `project/VISUAL_ACCEPTANCE_RUNBOOK.md` | 阅读栏目视觉验收操作指南（375/768/1440 视口） | 现行 |
| `project/TEAM_CURRENT.md` | 当时 Agent 团队现状快照（历史快照，非未来架构） | 现行（历史快照） |
| `project/TEAM_ISSUES.md` | 当时团队问题分析（16 项） | 现行（历史快照） |
| `project/TEAM_REDESIGN_CONTEXT.md` | 未来团队重组的客观输入 | 现行（历史快照） |
| `project/KNOWN_LIMITATIONS.md` | 已知限制与技术债账本（KL-001～KL-003 及 TD-001 收口记录） | 现行 |
| `project/TEAM_CLOSEOUT.md` | 本轮 backlog 收尾团队执行复盘（团队结构、并行/串行边界、独立复核闭环、风险与下一版输入） | 现行（复盘输入，非团队规范） |

### 4.1 `project/handoffs/`：Branch 交接报告（机制 M3，21 份）

| 文件 | 用途 | 状态 |
|---|---|---|
| `handoffs/README.md` | M3 机制说明：一个 Branch 一份交接文件 | 现行 |
| `handoffs/_TEMPLATE.md` | 交接报告模板 | 现行 |
| `handoffs/branch-01.md` | B01 工程基线落盘与文档一致性修复 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-02.md` | B02 公共契约冻结与待确认项裁定 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-03.md` | B03 T07 公开发布与撤回收尾 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-04.md` | B04 T04 / T06 技术债与契约对齐 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-05.md` | B05 T05 私人笔记独立审查闭环 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-06.md` | B06 T08 Jyf 主题适配与页面基础组件 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-07.md` | B07 T10 备份、迁移与生命周期 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-08.md` | B08 T09 六页面连接、笔记保存与发布交互 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-09.md` | B09 T11 独立整体验收与准入 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-10.md` | B10 最终集成、完整回归与项目状态回写 | 现行（归档报告·只允许路径修正） |
| `handoffs/branch-B02.md` … `branch-B10.md`（9 份） | **别名占位**：只是指向对应 `branch-0X.md` 的短入口。其中 `branch-B09.md`、`branch-B10.md` 与正式报告**逐字节相同** | 现行（别名·只允许路径修正） |

## 5. 记录型文档（`docs/` 根）

| 文件 | 用途 | 状态 |
|---|---|---|
| `baseline.md` | T00 本地基线与外部缺口（2026-10-08 只读核查记录） | 现行（记录·只允许路径修正） |
| `decisions.md` | 决策与差异账本（T00 起，按阶段滚动记录） | 现行（记录·只允许路径修正） |
| `progress.md` | 进度总账（T00—T11，四态：PASS / FAIL / BLOCKED / NOT_RUN） | 现行（记录·只允许路径修正） |
| `references.md` | T00 资料引用与证据索引 | 现行（记录·只允许路径修正） |

## 6. 冻结历史（`history/`，13 份，按批次分组）

| 文件 | 用途 | 状态 |
|---|---|---|
| `history/repair/FUNCTIONAL_REPAIR_PLAN.md` | F01–F07 功能修复技术方案与执行契约 | 冻结 |
| `history/repair/REPAIR_DELIVERY.md` | 功能修复交付说明（F01–F07） | 冻结 |
| `history/repair/REPAIR_EVIDENCE.md` | F01–F07 独立验证报告（只追加，不改历史结论） | 冻结 |
| `history/followup/FOLLOWUP_PLAN.md` | 后续待办技术执行方案 v4.2（T0–T10） | 冻结 |
| `history/followup/FOLLOWUP_DELIVERY.md` | v4.2 逐任务交付记录 | 冻结 |
| `history/f05/F05_EDITOR_DECISION.md` | F05 编辑器方向决策（方向已定、暂缓实施） | 冻结 |
| `history/f05/F05_G_MEDIA_DESIGN_DRAFT.md` | 私密图片（G-MEDIA）技术设计草案（待批准，未实施） | 冻结 |
| `history/f05/F05_IMPLEMENTATION_PLAN.md` | F05 / G-MEDIA 实施规划（待批准） | 冻结 |
| `history/f05/F05_REVERSE_PROXY_ANALYSIS.md` | reading-assets 反代冲突分析 | 冻结 |
| `history/f05/F05_REVIEW.md` | F05 关键路径复核（**队长自审，非独立第三方**） | 冻结 |
| `history/cleanup/CLEANUP_PLAN.md` | 工程文件清理规划（2026-10-09 全树只读审计） | 冻结 |
| `history/cleanup/REPO_TIDY_20261029.md` | 2026-10-29 仓库整理报告（移动 11 份冻结文档、修 22 处失效引用、`.git` 瘦身；含检查结果与回退方式） | 冻结 |
| `history/cleanup/DOC_PATH_CHECK_20261103.md` | 2026-11-03 文档路径与事实核对报告（失效链接 0 处、索引错 2 项、过时事实 7 项、绝对路径 99 处的处理记录） | 冻结 |

## 7. 维护规则

1. **新文档放哪里**：契约类进第 2 节四份现役文件之一（改动走 CCP，不新建平行契约）；过程/批次报告放进 `history/<批次>/`；项目现状与决策进 `project/`；临时的验证记录不要进 `docs/`。
2. **冻结文档不改内容**：需要更正时另写现行文档或决策记录，并在 `MOVED.md` 之外用 `DECISIONS.md` 登记「待同步」。
3. **移动任何文档都要更新本文件与 `MOVED.md`**。
4. 本索引里「不要移动」的文件，名称带了一次性的理由；若要移动，先改对应脚本/构建提示，否则会产生失效路径。

## 8. 关于 iCloud 冲突副本

仓库位于 iCloud 同步目录，会周期性出现「文件名 + 空格 + 数字」的冲突副本（如 `团队 2.json`、`session 3.cookies`）。
`.gitignore` 现已忽略这类名字（`* [0-9]`、`* [0-9].*`、`* [0-9]/`），所以**名字里带「空格 + 数字」的新文件不会被 git 跟踪**；需要入库的文件请避免这种命名。

## 9. 为什么没有 `api/` 和 `operations/` 目录

本次整理曾评估把它们拆成 `api/`（契约）与 `operations/`（运行手册）两组。逐份核对「谁按路径引用」后放弃：
`openapi.yaml` 与 `weread-contract.md` 被验收脚本**运行期真实读取**；`runbook.md`、`versions.md` 被 `build.gradle` 的报错提示按路径引用；`data-model.md` 被 `contract-freeze.md` 正文引用。拆开就必然产生失效路径，而上述引用方都在受保护的构建/脚本/源码范围内，不能改。
因此契约与运行手册继续留在 `docs/` 根，靠本文件分组标注来替代目录分组。
