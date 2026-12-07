# 阅间 Yuejian · halo-plugin-yuejian

[Halo](https://www.halo.run/) 博客的个人阅读档案插件：把微信读书的书架、划线与想法、私人笔记和阅读统计同步进你自己的博客。**默认私密、逐项主动公开。**

> 本项目为个人开源项目，与腾讯 / 微信读书官方无关。阅读数据仅用于个人档案与展示，使用时请遵守微信读书的服务条款。

## 功能

- 书架同步：书目、封面、阅读进度、读完状态
- 划线与想法：微信读书划线、书评的查询、分页与主动同步
- 私人笔记：挂在划线下的私人笔记，仅主人可见
- 阅读统计：多周期阅读足迹汇总
- 发现：搜索 / 推荐 / 相似书
- 逐项公开：书目、划线、想法可单独发布到公开页，随时撤回
- 备份恢复：插件数据导出 / 导入（备份包不含凭据）

## 隐私与安全模型

- 全部阅读数据默认私密；公开端只返回重新构造的白名单 DTO，不序列化原始实体
- 微信读书凭据以 Halo Secret 承载，不落插件配置、不进备份包
- 写操作受 CSRF + Origin 双重校验；单主人绑定
- 公开页 `/reading` 只展示你主动公开的内容

## 环境要求

- Halo >= 2.26.1
- Java 21（构建后端）
- Node.js >= 22.12 与 pnpm（构建前端）

## 构建与安装

插件的 Gradle 工程位于仓库的 `Holo/` 子目录，以下命令在 `Holo/` 内执行：

```bash
pnpm --dir ui install --frozen-lockfile
pnpm --dir ui run build            # Console UI
pnpm --dir ui run build:reading    # 公开阅读页资源
./gradlew clean test build
```

产物为 `build/libs/plugin-yuejian-<版本>.jar`。在 Halo Console → 插件 中上传并启用，再通过插件的安全配置界面绑定微信读书凭据。
本地隔离实例的调试与验收脚本见 `Holo/docs/runbook.md` 与 `Holo/scripts/`。

## 文档

入口：[Holo/docs/README.md](Holo/docs/README.md) —— 架构、数据模型、API 契约、运行手册、已知限制与设计决策。

## 仓库结构

- `Holo/`：插件工程本体（`src/` 后端、`ui/` 前端、`scripts/` 本地脚本、`docs/` 文档）
- `LICENSE`：GPL-3.0 全文

## 许可证

[GPL-3.0](LICENSE)，与 `plugin.yaml` 中声明的许可证一致。

## 作者与联系

- 作者：Halura
- 问题与建议欢迎走 GitHub Issues / PR。
