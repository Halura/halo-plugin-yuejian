# 阅间（Yuejian）文档索引

本目录是插件的公开技术文档。内部规划、流程交接与团队复盘类文档不进入公开仓库（维护者本地归档）。

| 文档 | 用途 |
|---|---|
| `project/ARCHITECTURE.md` | 架构总览：模块划分、端点分组（C/O/P）、同步管线 |
| `data-model.md` | 七个持久化模型与字段契约 |
| `weread-contract.md` | 微信读书出站协议契约：版本、错误处理与升级语义 |
| `openapi.yaml` / `openapi/` | 公共 API 契约（OpenAPI） |
| `runbook.md` | 构建、测试与本地隔离实例运行手册 |
| `versions.md` | 依赖版本矩阵与官方模板差异 |
| `project/KNOWN_LIMITATIONS.md` | 已知限制与边界 |
| `project/DECISIONS.md` | 重要设计决策记录 |

建议阅读顺序：`project/ARCHITECTURE.md` → `data-model.md` → `weread-contract.md` → `openapi.yaml`。
构建与运行见 `runbook.md`；快速上手见仓库根 README。
