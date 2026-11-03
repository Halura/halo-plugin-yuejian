# 阅间（plugin-yuejian）版本与依赖矩阵

本文件只记录**实际下载、实际解析、实际运行验证过**的版本，不用「通常兼容」「官方推荐」这类推测填空。
每一条都给出可复核来源；标「未验证」的条目在没有实测前不得当作可用组合推进业务开发。

- 记录时间：2026-10-08（Asia/Shanghai），由 T01 实测更新。
- 验证环境：macOS 15.8.1 arm64，本机隔离目录 `REPO_ROOT/Holo/.local/`，不使用 Docker、不接触生产实例。

## 1. 运行时（被安装的目标）

| 组件 | 版本 | 事实与证据 |
| --- | --- | --- |
| Halo | **2.26.1** | 官方 release 资产 `halo-2.26.1.jar`，130,622,311 B，来源 <https://github.com/halo-dev/halo/releases/tag/v2.26.1>（发布 2026-09-01T08:03:42Z，非预发布） |
| Halo JAR SHA-256 | `7a1d6ea0800e8940672aab99a7328b7bd9520e297677169594328004a41991bc` | 同 release 的 `halo-2.26.1.jar.sha256` 与本地 `shasum -a 256` 逐字符一致（下载中断过，用 `curl -C -` 续传后按字节数校验） |
| Halo JAR 内嵌版本 | `Implementation-Version: 2.26.1`、`Spring-Boot-Version: 4.1.1`、`Build-Jdk-Spec: 21`、`Start-Class: run.halo.app.Application` | `unzip -p halo-2.26.1.jar META-INF/MANIFEST.MF` |
| Halo 运行时 API | **api-2.26.1.jar** | `jar tf` 列出 `BOOT-INF/lib/api-2.26.1.jar`。注意：Maven Central 上 API 只到 2.26.0，**编译用 2.26.0、运行在 2.26.1 上**这一档差异正是 T01 要实测的点，实测通过（见第 4 节） |
| 数据库 | H2 文件模式（仅本地验收） | `r2dbc:h2:file:///${halo.work-dir}/db/halo-next?MODE=MySQL&DB_CLOSE_ON_EXIT=FALSE`，数据库文件在隔离目录 `.local/halo-2.26.1/work/db/`，账号口令随机生成（见 runbook），**不使用** Halo 默认的 admin/123456 |

## 2. 构建工具链

| 组件 | 版本 | 事实与证据 |
| --- | --- | --- |
| JDK | **Eclipse Temurin 21.0.12.1+1 LTS** | `openjdk version "21.0.12.1" 2026-08-18 LTS`，来自 <https://api.adoptium.net/v3/binary/latest/21/ga/mac/aarch64/jdk/hotspot/normal/eclipse>，解压在 `.local/tools/jdk21/Contents/Home`。本机另有 Zulu 26，**不用于本项目**（`options.release = 21`，工具链锁定 21） |
| Gradle | **9.4.0**（Wrapper，bin 发行版） | `gradle/wrapper/gradle-wrapper.properties` → `distributionUrl=https\://services.gradle.org/distributions/gradle-9.4.0-bin.zip`；Wrapper 由本机 gradle 9.8.0 生成；`GRADLE_USER_HOME` 强制指向工作区内 `.local/tools/gradle-home` |
| Halo DevTools Gradle 插件 | **0.8.0** | Gradle Plugin Portal `run.halo.plugin.devtools` 的 maven-metadata：latest/release = 0.8.0。**只用于本地调试依赖**，本项目不执行 `haloServer`/`watch`（依赖 Docker，T01 明确禁止） |
| Node.js | v26.10.0（本机） | 官方文档要求 Node ≥22.0.0、含 UI 时 ≥22.12.0；26 满足下限但不是官方文档列出的验证版本，**在此记为风险**：若出现前端工具链异常，优先降到官方建议版本复测 |
| pnpm | 11.21.0 | `packageManager: pnpm@11.21.0`，缓存/存储目录通过 `.npmrc` 强制放在工作区内 |

## 3. 编译期依赖（由 `gradle.lockfile` 锁定，**256 行**；2026-10-24 `wc -l gradle.lockfile` 实测，原文写 254 条系笔误）

| 依赖 | 锁定版本 | 说明 |
| --- | --- | --- |
| `run.halo.tools.platform:plugin` | **2.26.0** | 平台 BOM。Maven Central metadata 的 latest/release = 2.26.0，**没有 2.26.1**（计划里记录的 2.26.1 POM 404 已复现） |
| `run.halo.tools.platform:application` | 2.26.0 | 由上面的 BOM 传递引入 |
| `run.halo.app:api` | **2.26.0** | `compileOnly` + 测试依赖，只用于编译；运行时由 Halo 自身提供 |
| `org.springframework.boot:spring-boot-dependencies` | 4.1.0 | 传递引入的平台 BOM（Halo 2.26.1 运行时是 Spring Boot 4.1.1，同一小版本线） |
| `org.junit.jupiter:junit-jupiter` | 6.0.3 | 测试 |
| `org.mockito:mockito-core` / `mockito-junit-jupiter` | 5.23.0 | 测试 |

锁定方式：`dependencyLocking { lockAllConfigurations() }` + `./gradlew test build --write-locks`，锁文件随工程提交。

## 4. 兼容性实测结论（T01 的核心产出）

- 把本工程打出的 `plugin-yuejian-1.0.0-alpha.1.jar` 安装进**真实运行的 Halo 2.26.1**，安装 → 启用 → 禁用 → 卸载 → 重新安装 → 启用 全部 HTTP 200，插件状态机走到 `STARTED`。
- 启用日志链完整（`PluginReconciler` → `DefaultSpringPlugin` → `Started xyz.tuchuan.yuejian.YuejianPlugin`），日志中 `NoSuchMethodError` / `NoClassDefFoundError` / `ClassNotFoundException` 计数均为 **0**。
- 重启 Halo 实例后插件自动恢复 `STARTED`，首页与两套前端资源仍可访问。
- 前端打包器 `@halo-dev/ui-plugin-bundler-kit` 输出：`Output: ESM (automatic; target Halo 2.26.1)`，并提示 `Halo 2.26.1 is newer than bundled host runtime snapshots; reusing 2.26.0`（即 bundler kit 内置的快照是 2.26.0，按 2.26.1 目标构建）。
- **未验证**：官方没有 2.26.1 版的 API/BOM/bundler kit，因此「2.26.1 编译依赖」不存在；本组合是「2.26.0 编译 + 2.26.1 运行」的实测结论，不是官方声明的支持矩阵。若将来 Halo 发布 2.26.2+，需要重新做一次安装实测。

## 5. 前端依赖（`ui/pnpm-lock.yaml`，全部精确版本、无 `^` 浮动）

| 包 | 版本 | 包 | 版本 |
| --- | --- | --- | --- |
| `@halo-dev/ui-plugin-bundler-kit` | 2.26.0 | `vite` | 8.3.3 |
| `@halo-dev/api-client` | 2.26.0 | `typescript` | 6.0.3 |
| `@halo-dev/components` | 2.26.0 | `vue-tsc` | 3.3.12 |
| `@halo-dev/ui-shared` | 2.26.0 | `vitest` | 5.0.3 |
| `vue` | 3.5.43 | `oxlint` | 1.87.0 |
| `@types/node` | 26.6.4 | | |

已知提示（不是错误，但要记账）：bundler kit 报告 Console UI 的 vue provider 为 3.5.43，而 Halo 2.26.0 宿主快照是 3.5.41，属「provider 更新、best-effort」；`@halo-dev/ui-shared` 两侧一致（2.26.0）。

## 6. 与官方脚手架的差异（必须可追溯）

骨架依据 **halo-dev/create-halo-plugin v1.6.0**（commit `d713a6c14b5060e8f76a76a4579a7b6ac5896efb`，其 `src/constants.js` 里 `DEFAULT_HALO_VERSION = "2.26.0"`）的模板原文手写等价文件。
为什么不是让脚手架生成：官方生成器只能通过 `pnpm dlx` 运行，而本机 HOME 不可写（沙箱限制），`pnpm dlx` 会在 `~/Library/Caches/pnpm/dlx/...` 建目录并直接 `EPERM` 失败；试过 `--store-dir`、`--cache-dir`、项目 `.npmrc` 都不能阻止。因此按模板原文落地，并在此逐条记录差异：

| 差异 | 理由 |
| --- | --- |
| 不用 `io.freefair.lombok` 9.2.0 | T01 骨架没有 Lombok 需求，少一个注解处理器就少一层 JDK 21/26 工具链风险；后续真要用再加并重测 |
| 不把 `ui/` 做成 Gradle 子项目、不用 `com.github.node-gradle.node` | 计划 §9.4 的命令接口本来就是 `pnpm --dir ui ...`；少一个插件依赖，也让前端构建失败时的报错更直白 |
| 增加 `processUiResources` 任务 | 官方 `build.gradle.template` 并没有把前端产物打进 JAR；官方 UI 构建文档给了等价片段。本工程把 `ui/build/dist` → `ui/`、`ui/build/dist-reading` → `static/reading`，并加了「缺产物直接报错」的防呆 |
| `plugin.yaml` 的 `spec.requires` 写 `>=2.26.1` | 只声明已实测的版本，不照抄模板的 `>=2.26.0` |
| 版本号 `1.0.0-alpha.1` | 骨架阶段，明确不是可交付正式版 |

## 7. 产物指纹

| 产物 | 大小 | SHA-256 |
| --- | --- | --- |
| `.local/halo-2.26.1/downloads/halo-2.26.1.jar` | 130,622,311 B | `7a1d6ea0800e8940672aab99a7328b7bd9520e297677169594328004a41991bc` |
| `build/libs/plugin-yuejian-1.0.0-alpha.1.jar`（最终产物，含 T8 前端修复，HEAD 构建 = 实例安装） | 1,314,957 B | `cf96c7bd93f9d848df7469076c05980d1dcdf7034d6f71f5f6f0b8971e39485f` |
| 同文件（T7 时代构建产物，历史参考，已被 T8 修复后的构建取代） | 1,315,181 B | `07d961a564c3f3e0b5473c9c14f47653eec549a762130cc1bf90b0677115cc13` |
| 同文件（**2026-11-03 复测构建，当前基线**：`clean build` 后 839 个 zip 条目，与基线逐条 CRC 一致） | 1,338,599 B | `1539fedf3f8fda597609ea75116cdc5aa7f87f5ab5a479bb3937ef95c9f7a0bf`（构建相关，见下方说明） |
| 同文件（T01 时代指纹，历史参考） | 45,439 B | `61bc1f8ec1264e3d1f9e2d34c6bef6ee2ad9d4a821266d5debfd720572cb5d03` |
<!-- 2026-10-24 历史基线: JAR 1,314,957 B / 830 条目 -->
<!-- 2026-11-03 复测基线: JAR 1,338,599 B / 839 条目；整体 SHA-256 会随构建变化（fat-jar 内 module-info.class 覆盖顺序），验收判据是逐 zip 条目 CRC，不是整体 SHA -->

产品 JAR 在 `./gradlew clean test build` 重跑后字节完全一致（可复现构建）。

**jsoup（2026-10-24，F05-2 记录）**：版本跟随 Halo 自带版本（当前 **1.23.1**，见 Halo 发行 JAR 的 `BOOT-INF/lib/jsoup-1.23.1.jar`）；声明方式保持 `implementation`（用户 2026-10-24 裁定，不改 build.gradle），因此插件 JAR 内会自带一份。**升级 Halo 时同步核对**：若 Halo 自带的 jsoup 主/次版本变化，须重新评估白名单 API 兼容性（`org.jsoup.safety.Safelist`）后再跟随。**注（2026-10-24 校正）**：跨不同机器/不同构建目录重建时整体 SHA 会因打包时间戳不同而不同，判「实例里跑的是不是提交代码」应比对**全部 zip 条目的 CRC（包含 static/reading、ui 等前端资源）**，只允许构建元数据差异；不要只比 `.class`，也不要只比 JAR 整体 SHA。本次 Halo 实例安装的 JAR 与当前 HEAD 构建 JAR 经 830 个 zip 条目比对 100% 逐条完全一致。
