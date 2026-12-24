# 版本、依赖与构建矩阵 — 阅间

> 最后核实：2026-12-24。记录**实际解析/运行验证过**的版本与有依据的历史证据；未实测的组合不要写成支持。旧版记录见 `project/archive/versions_legacy_2026-12-20.md`。

## 1. 运行时与工具链

| 组件 | 版本/来源 | 核实方式与备注 |
|---|---|---|
| Halo | **2.26.1** 官方 release `halo-2.26.1.jar`（130,622,311 B；SHA-256 `7a1d6ea0800e8940672aab99a7328b7bd9520e297677169594328004a41991bc`） | 历史从官方 release 下载并核对 SHA；本机隔离实例基线；`plugin.yaml` 声明 `requires >=2.26.1`，2.26.2+ 未测 |
| Halo 运行时 API | `api-2.26.1.jar`（JAR 内嵌） | 启动 JAR 内确认；编译使用 Maven Central 的 2.26.0（无 2.26.1 platform POM） |
| JDK | Eclipse Temurin **21.0.12.1+1 LTS** | 当前实测 `java -version`；`build.gradle` 工具链 21、`options.release=21` |
| Gradle | **9.4.0**（Wrapper，bin） | `gradle/wrapper/gradle-wrapper.properties`；当前 `./gradlew --version` 实测；Kotlin 2.3.0；JVM 21 |
| Halo DevTools | `run.halo.plugin.devtools:0.8.0`（Gradle Plugin Portal） | 仅调试依赖；不使用 `haloServer`/`watch`（Docker 禁令，DEC-025） |
| Node.js | 要求 `>=22.12.0`；当前实测 **v26.14.0** | `ui/package.json`；Node 26 不是官方唯一验证版本，前端工具异常时降 Node 22 LTS 复测 |
| pnpm | **11.21.0** | `ui/package.json#packageManager`；当前实测；store/cache 通过 `ui/.npmrc` 放 `Holo/.local/tools/` |
| 本地数据库 | H2 文件模式（仅隔离验收） | 由 Halo 2.26.1 自带；非插件依赖；生产用 Halo 自身数据库 |

## 2. 编译期依赖（`Holo/build.gradle` / `gradle.lockfile`）

- `gradle.lockfile` 当前 **256 行**；`dependencyLocking { lockAllConfigurations() }`；改依赖后须用 `--write-locks` 更新并提交。
- `run.halo.tools.platform:plugin:2.26.0`（platform BOM）；`run.halo.app:api`（`compileOnly` + test）；`run.halo.tools.platform:application:2.26.0` 传递。
- `org.commonmark:commonmark:0.27.1`、`org.commonmark:commonmark-ext-gfm-tables:0.27.1`：旧 Markdown 迁移/安全转换保留的成熟解析器。
- `org.jsoup:jsoup:1.23.1`：HTML 白名单净化（F05 起 HTML 唯一真身及旧 Markdown 二次防线）。
- 测试：`run.halo.app:api`、`org.springframework.boot:spring-boot-starter-test`（Spring Boot 依赖线 4.1.x，由 BOM 传递）、`org.junit.platform:junit-platform-launcher`；JUnit Jupiter 6.0.3/Mockito 5.23.0 等由锁文件锁定。
- 当前 JAR 版本 `1.0.0-alpha.1`（`build.gradle#version`；`ui/package.json` 同号）。

## 3. 前端依赖（`Holo/ui/package.json` + `pnpm-lock.yaml`，lockfileVersion 9.0）

| 包 | 版本 | 包 | 版本 |
|---|---|---|---|
| `vue` | 3.5.43 | `@halo-dev/api-client` | 2.26.0 |
| `@halo-dev/components` | 2.26.0 | `@halo-dev/ui-shared` | 2.26.0 |
| `@halo-dev/ui-plugin-bundler-kit` | 2.26.0（dev） | `vite` | 8.3.3（dev） |
| `typescript` | 6.0.3（dev） | `vue-tsc` | 3.3.12（dev） |
| `vitest` | 5.0.3（dev） | `oxlint` | 1.87.0（dev） |
| `@types/node` | 26.6.4（dev） | | |

- 全部为精确版本（无 `^` 浮动）；`@halo-dev/richtext-editor` 等编辑器能力由 Halo 2.26.0 组件包/宿主提供（`PrivateNoteEditor.vue` 从 `@halo-dev/components` 的 `RichTextEditor` 和 `ExtensionsKit` 接入），不要用私有 `node_modules` patch；宿主升级后必须复核编辑器扩展点。
- Console 打包提示“Halo 2.26.1 is newer than bundled host snapshots; reusing 2.26.0”属预期（编译 2.26.0，目标 2.26.1），不是失败。

## 4. 与官方 `create-halo-plugin` 模板的主要差异（均是有意决定，不要随手还原）

| 差异 | 原因/来源 |
|---|---|
| 双前端产物 `ui/build/dist`（Console）与 `ui/build/dist-reading`（Reading），`processUiResources` 复制前清空目标目录 | Reading 独立入口；清残留避免 iCloud 冲突副本/旧文件进入 JAR，导致 Halo ReverseProxy 并发写卡 STARTING（T33） |
| `processResources` 计算 Reading JS+CSS 内容 SHA-256，替换模板 `?v=@readingAssetsHash@` | 静态资源由 Halo 全局长缓存服务，只能换 URL 失效；构建需幂等（F05-8） |
| `verifyReadingAssets` 三层检查（源目录/资源目录/JAR）只允许 2 个文件且拒绝「空格+数字」冲突副本 | 构建卫生门禁；失败优先 `./gradlew clean` 重建 |
| `canonicalizeJar`：丢弃根 `module-info.class`，条目排序、清单居首、时间戳固定 1980-02-01 | 依赖块顺序不确定 + 同名根 module-info；规范化产物以便逐字节核对（BL-01b）；已知不处理重复条目的技术债 TD-001 |
| `compileOnly 'run.halo.app:api'` + 2.26.0 BOM，运行 2.26.1 | Maven Central 无 2.26.1 platform POM；实测组合，不是官方支持矩阵（DEC-005） |
| 额外依赖 commonmark/jsoup 及 lock 全配置 | 私密笔记 HTML 安全/旧 Markdown 兼容；DEC-013/030 |
| `halo { version = '2.26' }` + 不执行 `haloServer/watch` | DevTools 仅保留调试依赖，遵循不引入 Docker（DEC-003/025） |

## 5. 验证与制品记录

- **2026-12-24 本轮**：代码 HEAD `79ae16e`；JDK 21.0.12.1 / Gradle 9.4.0 / Node v26.14.0 / pnpm 11.21.0；后端 `cleanTest test` = 69 类/556 用例全过（见 `STATUS.md`）；前端 `typecheck`/`lint` 见 STATUS。
- **2026-12-20 历史构建**：`Holo/build/libs/plugin-yuejian-1.0.0-alpha.1.jar`，1.3M，SHA-256 `e2a0f0b7459a55cbc455134024f5b4e014d039a71c4dd0b5c77800c5e3fbf8f7`；在隔离实例做过 G-MEDIA 真机验收（本地证据 `.local/evidence/`）。**本轮未重打整体 JAR**；若从新环境构建，哈希可能因环境/构建工具差异变化，按实际构建重新记录，不要硬编码旧 SHA 当永久约束。
- 本轮未验证：Halo 2.26.2+、H2 以外的本机数据库、Linux 全套脚本、生产部署、Safari/Firefox、多实例；不要把“jdeps/单测通过”写成兼容矩阵已覆盖。
