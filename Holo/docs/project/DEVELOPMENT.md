# 开发与运行环境手册 — 阅间（Yuejian）

> 最后核实：2026-12-24（当前机器实测工具版本 + 代码/脚本核对）。详细隔离实例启停/验收/回滚命令见 `../runbook.md`；依赖矩阵与官方模板差异见 `../versions.md`。所有命令默认在 `Holo/` 内执行。

## 1. 环境要求（已验证组合）

| 组件 | 当前验证版本 | 说明 |
|---|---|---|
| OS | macOS 15.8.1 arm64（本机历史实测）/ 当前 2026-12-24 运行 macOS | 开发脚本的 JDK 目录用 macOS `Contents/Home` 布局；Linux 未在该脚本上验证，但 Java 代码无平台依赖 |
| JDK | Eclipse Temurin 21.0.12.1+1 LTS | 这是构建/运行基线；`build.gradle` 工具链锁 21、`options.release=21`。不要用系统 Java 26 代替 |
| Node.js | 要求 `>=22.12.0`；当前实测 v26.14.0 | 官方列出的验证版本更低；若前端工具异常，先按 `ui/package.json` engines 降到 Node 22 LTS 复测 |
| pnpm | 11.21.0（`packageManager` 固定） | `ui/.npmrc` 把 store/cache 放 `Holo/.local/tools/`；新环境可用 corepack 或全局 pnpm |
| Gradle | 9.4.0（Wrapper） | `./gradlew` 自动使用；Wrapper 发行版缓存位于 `GRADLE_USER_HOME` |
| Halo | 2.26.1 官方 JAR（本地需自备） | 编译用 Halo API/BOM 2.26.0；`plugin.yaml` 声明 `>=2.26.1`。2.26.2+ 未验证 |
| 数据库 | 本地 H2 文件库；生产由 Halo 自己管理 | 插件不引入独立 DB；不要修改 H2 文件（除按 runbook 整文件恢复外） |

**不要做的事**：不引入 Docker，不执行 Halo DevTools `haloServer`/`watch`（需要 Docker），不改系统全局 JDK/Node 版本，不使用生产 Halo 默认账号/生产库做测试。

## 2. 当前机器的特殊环境

本机真实 `HOME` 在沙箱/受限环境可能不可写，所以历史脚本用 `Holo/scripts/local-env.sh` 统一重定向：

- `HOME` → `Holo/.local/tools/home`；`XDG_*` → 其子目录；`GRADLE_USER_HOME` → `Holo/.local/tools/gradle-home`。
- 若 `Holo/.local/tools/jdk21/Contents/Home/bin/java` 存在，则设为 `JAVA_HOME` 并置于 PATH 前。
- 这些目录都在 `.gitignore` 内，不随仓库分发；`local-env.sh` 会创建 XDG/Gradle 目录。

**新环境恢复方法**：

1. 装好 JDK 21、Node ≥22.12、pnpm 11.21.0（例：用 corepack 启用 pnpm；具体以团队/用户环境为准）。
2. 若使用本仓库脚本且沿用当前布局：把 Temurin 21 放到 `Holo/.local/tools/jdk21/`（macOS 布局需 `Contents/Home`），首次 `pnpm install` 会填充 `.local/tools` 缓存。
3. Gradle 会按 `gradle/wrapper/gradle-wrapper.properties` 下载 Gradle 9.4.0；依赖按 `gradle.lockfile` 解析。
4. 本地隔离实例：把官方 `halo-2.26.1.jar` 放到 `Holo/.local/halo-2.26.1/downloads/halo-2.26.1.jar`（脚本不会自动下载；校验官方 release 的 SHA-256 后再放）。`Holo/.local/halo-2.26.1/` 里的数据库、配置、secrets 都是本机生成/忽略的，不复制真实生产凭据。
5. 如果宿主环境 HOME 正常可写，通常不必 `source local-env.sh`；但运行 `scripts/halo-test-start.sh` 时脚本会内部 source 它，需确保能找到 JDK21 或继承有效的 `JAVA_HOME`。

## 3. 安装依赖与构建

```bash
cd Holo
source scripts/local-env.sh    # 受限本机需要；普通新环境可跳过
pnpm --dir ui install --frozen-lockfile
```

前端构建（**必须在 Gradle build 之前**）：

```bash
pnpm --dir ui run build            # Console UI → ui/build/dist
pnpm --dir ui run build:reading    # Reading 前台 → ui/build/dist-reading
./gradlew --no-daemon --max-workers=1 build
```

- Gradle `build` 只复制前端产物，不执行 pnpm；缺 `ui/build/dist*` 会故意报错。
- `processResources` 计算 `ui/build/dist-reading/{yuejian-reading.js,css}` 的 SHA-256，填入模板 `?v=@readingAssetsHash@`；未变时确定性、变了自动失效强缓存。
- `verifyReadingAssets` 要求 `static/reading` 恰为两个文件（JS/CSS），`canonicalizeJar` 规范化打包消除重复 `module-info.class`/固定时间戳排序；若 iCloud 产生「 2」副本，先清理构建目录并 `./gradlew clean` 重建，不要改脚本绕过。
- 产物：`build/libs/plugin-yuejian-1.0.0-alpha.1.jar`。2026-12-20 记录的 G-MEDIA 候选包 SHA-256 `e2a0f0b7459a55cbc455134024f5b4e014d039a71c4dd0b5c77800c5e3fbf8f7` 仍在 `build/libs`（当前代码 HEAD 未超过该提交；本轮未重建整体 JAR，仅跑测试）。核对“实例运行的是不是当前制品”要比较实际 JAR 哈希/zip 条目与下发资源，而不是只信文件名。

## 4. 测试、Lint、类型检查

```bash
source scripts/local-env.sh
pnpm --dir ui run typecheck
pnpm --dir ui run lint
pnpm --dir ui run test:unit
./gradlew --no-daemon --max-workers=1 cleanTest test
```

- 后端用 `cleanTest test` 防测试缓存假绿；本轮 2026-12-24 实测 **69 类 / 556 用例 / 0 失败 0 错误 0 跳过**。
- 前端全量 `test:unit` 的既有 4 个失败与缺失的 `docs/design/ui-refresh/*.html|README.md` 夹具有关，不是业务代码回归；详见 `KNOWN_ISSUES.md`。`typecheck`/`lint` 与本轮结果记在 `STATUS.md`。
- 没有 `test:e2e` npm 脚本；原仓库验收是 `scripts/halo-test-*.sh` 等真实实例脚本（见 `../runbook.md`）。它们依赖已启动实例/合成或测试数据，有的会写测试数据并清理，不要误当只读。
- 不要用 `.local` 历史日志/记忆中的用例数代替本次真实结果；跑完记录命令、日期、退出码、计数/失败项及对应 commit/制品。

## 5. 本地隔离 Halo 实例

仅用于开发/验收；**只监听 `127.0.0.1:18090`**，独立 H2 与 work 目录，绝不接触生产（历史 8090、`halo.service`、Cloudflare Tunnel）。

| 项目 | 位置/值 |
|---|---|
| 安装目录 | `Holo/.local/halo-2.26.1/`（忽略目录） |
| Halo JAR | `.local/halo-2.26.1/downloads/halo-2.26.1.jar` |
| 配置 | `.local/halo-2.26.1/application-yuejian-test.yaml`（由模板渲染，600） |
| 数据库 | `.local/halo-2.26.1/work/db/halo-next.mv.db`（H2 文件） |
| 插件运行数据 | `.local/halo-2.26.1/work/plugins/`（含已装 JAR）；私有媒体在 `work/plugins/data/plugin-yuejian/media/` |
| 日志 | `.local/halo-2.26.1/logs/console.log`、`work/logs/halo.log` |
| PID/会话 | `.local/halo-2.26.1/halo.pid`、`session.cookies`；`secrets.env`（600，随机管理员口令/DB 口令） |
| 端口 | `18090`（备选 `18091` 仅文档预留，脚本固定 18090） |
| 测试管理员 | 用户名 `yuejian-admin`；口令只在 `secrets.env`，**不要打印/提交/写文档** |
| 模板 | `scripts/halo-test/application-yuejian-test.yaml.tmpl`；要改 DEBUG/配置应改模板再启动，生成物每次会被重渲染 |

```bash
cd Holo
source scripts/local-env.sh
scripts/halo-test-start.sh        # 首次生成随机 secrets、配置并启动；只允许回环
scripts/halo-test-setup.sh        # 仅首次初始化（已初始化会跳过）
scripts/halo-test-api.sh login    # 登录拿到会话 cookie
scripts/halo-test-api.sh plugin-state plugin-yuejian
scripts/halo-test-stop.sh         # 只按 PID 文件发 SIGTERM，60s 不退才 SIGKILL
```

启动脚本 fail-closed 拒绝危险的 `SPRING_*`、`SERVER_*`、`MANAGEMENT_*`、`LOGGING_*`、`HALO_*`（`HALO_TEST_*` 除外）、JVM 注入变量；用系统属性钉死地址/工作目录/数据库/配置，并在就绪后断言只监听回环与数据库文件正确。遇到环境阻碍应停下查清，不要绕过门禁。

安装/升级插件（注意 `plugin-upgrade` 是插件名 + JAR 两个参数）：

```bash
scripts/halo-test-api.sh plugin-upgrade plugin-yuejian build/libs/plugin-yuejian-1.0.0-alpha.1.jar
# 升级后异步重启，轮询 plugin-state 到 True|STARTED；核对实例内 JAR 与构建产物哈希一致
scripts/halo-test-api.sh asset /plugins/plugin-yuejian/assets/reading/yuejian-reading.js
```

2026-12-24 审计时 18090 未运行（readiness HTTP 000、无监听）；`curl`/`lsof` 提示见 `runbook.md`。本轮未在 18090 上重跑破坏性/写数据的 E2E 脚本。

## 6. 配置、端口、数据目录

- **配置入口**：Halo Console → 插件 → 阅间设置；保存到 ConfigMap `plugin-yuejian-config` 的 `basic` JSON（六键白名单，见 `../data-model.md` §4）。微信读书 Key 通过 Console 代建/轮换端点写 Halo Secret `yuejian-weread` 的 `apiKey`；**不要**直接把 Key 写到文件/配置/文档/日志。
- **运行时端口**：插件没有自己的监听端口，跟随 Halo；本地测试 Halo 18090。生产端口由 Halo 部署决定（历史提到 8090，本仓库不配置/不改动它）。
- **数据目录**：Halo 工作目录 `work/db` + 插件 CR；私有媒体目录 `<pluginsRoot>/data/plugin-yuejian/media/`；日志由 Halo 管理。仓库内 `.local`/`build`/`node_modules` 均为本地产物，不提交。
- **环境变量**：产品运行没有自定义必需环境变量；安全模式用 JVM/Spring 属性 `-Dyuejian.safe-mode=true|false`（认不出的值按开启，fail-closed）。本地脚本使用 `HALO_TEST_*`（管理员/DB/安全模式）与 `local-env.sh` 的重定向变量，仅测试用。
- **日志**：不打印真实 Key/令牌/正文；Halo 关闭时自带 `ai-foundation` 插件可能报 `AiProvider` Scheme 缺失 ERROR，与本插件无关；`halo-test-stop.sh` 退出时本插件应干净停止。

## 7. 网络与外部依赖

- 同步/发现需要能访问 `https://i.weread.qq.com/api/agent/gateway` 且配置有效 API Key；应用使用安全 HTTP 客户端过滤 loopback/私网/链路本地等地址，**不要为了连通关闭 SSRF 过滤**。
- 本机历史踩坑（2026-11 恢复真同步时）：代理 fake-IP 把 `i.weread.qq.com` 解析到 `198.18.x`，被安全地址过滤拒绝；当时通过本机 `/etc/hosts` 指向真实地址绕过解析问题（属宿主网络运维，不在仓库脚本里；换机需重新确认 DNS/代理）。测试离线单测不依赖该域名；真实同步依赖可用网络与有效凭据。
- 微信读书 Skill 升级：协议版本常量 `WereadGateway.SKILL_VERSION=1.0.6`；`upgrade_info` 带可用数据时软告警、无数据/errcode≠0 才硬闩锁。升级需改插件+重建/部署并重启，不是只替换本机 Agent 技能文件。官方资料快照因开源化不在公开仓库中，历史副本在本地忽略归档 `.local/open-source-archive/references/weread/`；后续以官方发布为准并更新 `weread-contract.md`/夹具/测试。

## 8. 开发/测试/生产环境差异

| 方面 | 本地 | 生产 |
|---|---|---|
| Halo/存储 | 官方 Halo 2.26.1 + 独立 H2 文件 | 由站点 Halo 管理，未在本仓库部署/验证；上线前需 Halo 内置备份 |
| 配置/Origin | `.local` 生成配置，external-url=loopback | 必须正确配置 `publicOrigin` 或 Halo external-url，否则写请求安全模式拒绝 |
| 凭据 | 合成/测试凭据；历史真实 Key 仅存本机 Secret，不入库 | 站长通过 Console 绑定自己的 Key；主人账号必须超管 |
| 主题 | 历史 18090 实装 Jyf 2.0.10 + `patches/layout.html` | 需按 `theme-adapter/jyf/PATCH.md` 在自己的主题重做/验证；第三方主题升级会覆盖补丁 |
| 自动同步 | 开关默认关；至少手动成功一次才会跑 | 同理；需保持服务在线、凭据有效，否则 24h 后公开过期（KL-003） |
| 安全模式 | 可 `-Dyuejian.safe-mode=true` 演练恢复；出站/公开关闭，私人笔记仍可用 | 正常生产无需；恢复演练时使用，勿对生产做未授权破坏演练 |
| 备份 | 可随意导出/恢复；H2 可整文件快照 | 破坏性恢复/回滚需用户明确授权并预先整站+H2+媒体备份 |

## 9. 常见问题速查

| 现象 | 原因/处理 |
|---|---|
| `Could not initialize native services` / Gradle 卡在下载 `.part` | 未 `source scripts/local-env.sh` 或缓存不可写；先 source，检查 `GRADLE_USER_HOME` 与 `.local/tools/jdk21`；不要放任 wrapper 重新下载 |
| Gradle build 报缺 `ui/build/dist-reading` | 先跑两个 `pnpm build*`；Gradle 不会替你构建前端 |
| `verifyReadingAssets` 失败 / Halo 卡 STARTING | iCloud/构建残留多出「 2/3」副本；清副本并 `./gradlew clean` 重建，不要改校验绕过 |
| 前端构建报 Node/pnpm 不兼容 | 核对 Node>=22.12、pnpm 11.21.0，按 lockfile 安装；当前 Node 26.14 实测可用但不是官方唯一版本 |
| 升级后 `plugin-state` 暂未 STARTED | Halo 异步 Reconciler，轮询到 `True|STARTED`；核对实例内 JAR 哈希与下发资源 |
| 本地 `/reading` 书架为空 | 未登录是访客，只看到已发布且新鲜的公开内容；要检查完整档案先在同一浏览器登录 Console 管理员再刷新（登录后 5 tab vs 访客 3 tab） |
| 登录 302 但没会话 / 短时多次失败 | Halo `/login` 不一定返回 401，密码错也 302 到 error；有速率限制，退避重试；角色变更后需重新登录/等异步生效 |
| 真实同步一直失败 | 检查凭据 Secret/ apiKey、网络与 DNS、`gatewayState`/`upgradeWarning`（Console 状态/接口）；升级闩锁需升级到支持版本并重启清内存闩锁；不要绕过协议强制成功 |
| 公开数据突然空 | 看 `lastSuccessfulShelfAt` 是否超过 24h / `sourceVisibilityReady` / `publicEnabled` / 发布状态/条目隐私是否过期（KL-003）；先做真实完整书架同步恢复，不要伪造状态字段 |
| 回滚后笔记为空/迁移阻塞 | 只换了 JAR 没回滚数据；必须按 `../runbook.md` 成对回退 H2 快照 + 匹配旧 JAR |
| 依赖升级/新增 | 先确认授权；同步更新 `gradle.lockfile`/`ui/pnpm-lock.yaml`，重跑双构建+全量测试+真机验证；不要手改锁文件或跳过锁 |
