# 运行手册 — 阅间（plugin-yuejian）

> 更新核实：2026-12-24。环境准备、依赖版本、构建/测试和排障总览见 `project/DEVELOPMENT.md`；本手册聚焦**隔离 Halo 实例的启动/停止、插件安装与升级、验收脚本、回滚与媒体运维**。历史长版见 `project/archive/runbook_legacy_2026-12-20.md`。

## 0. 红线（每次操作前确认）

- 本地验收**只允许** `127.0.0.1:18090`、独立 `.local/halo-2.26.1/work` H2 库与本机生成的随机口令；不用 Docker，不使用 Halo 默认 `admin/123456`。
- **不接触生产**：历史生产端口 `8090`、`halo.service`、Cloudflare Tunnel、生产数据库/真实用户内容都不在本手册授权内；未经用户明确授权不部署、不卸载演练、不恢复生产数据。
- 停止只用 `.local/halo-2.26.1/halo.pid`；不要按进程名批量 kill。真实 Key/口令/会话 cookie 只在被忽略的 `.local` 中，不读取到文档、不打印、不提交。
- 操作用当前构建制品，并核对**实例里实际安装的 JAR/下发资源**与当前 HEAD/构建哈希；不要用旧证据给新制品背书。

## 1. 环境与构建快速路径

```bash
cd Holo
source scripts/local-env.sh        # 受限本机需要；新环境见 project/DEVELOPMENT.md
pnpm --dir ui install --frozen-lockfile
pnpm --dir ui run build
pnpm --dir ui run build:reading
./gradlew --no-daemon --max-workers=1 cleanTest test
./gradlew --no-daemon --max-workers=1 build
```

- 产物：`build/libs/plugin-yuejian-1.0.0-alpha.1.jar`。
- 先用 `cleanTest test` 跑当前代码；前端全量单测目前有 4 个已知缺失夹具失败，见 `project/KNOWN_ISSUES.md`。
- 构建 JAR 前必须有两个前端产物；`processResources` 自动把 `ui/build/dist-reading` 内容哈希注入模板 `?v=`；`verifyReadingAssets` 拒绝 `static/reading` 目录残留多余文件。

## 2. 隔离实例生命周期

```bash
scripts/halo-test-start.sh
# 首次仅一次；已初始化会安全返回
scripts/halo-test-setup.sh
scripts/halo-test-api.sh login
scripts/halo-test-stop.sh
```

| 项 | 位置/说明 |
|---|---|
| 实例 | `Holo/.local/halo-2.26.1/`，仅 `127.0.0.1:18090` |
| Halo JAR | `.local/halo-2.26.1/downloads/halo-2.26.1.jar`（需自备，脚本不自下载） |
| 配置 | `.local/halo-2.26.1/application-yuejian-test.yaml`（600，每次启动由模板渲染） |
| 数据库 | `.local/halo-2.26.1/work/db/halo-next.mv.db` |
| 插件与私有媒体 | `.local/halo-2.26.1/work/plugins/`；私有媒体在 `work/plugins/data/plugin-yuejian/media/` |
| 日志 | `.local/halo-2.26.1/logs/console.log`、`work/logs/halo.log` |
| 运行状态/口令 | `halo.pid`、`session.cookies`、`secrets.env`（600；`yuejian-admin` 口令只在文件内） |

启动脚本的两层隔离：先 fail-closed 拒绝会覆盖配置的危险环境变量/JVM 注入，再用 `-D` 钉死监听/工作目录/配置/H2 URL/日志，就绪后断言只监听回环并属于本实例工作目录。绕过门禁会破坏隔离，遇到阻碍应查因或报告。

## 3. 安装、升级与核验

```bash
# plugin-upgrade 参数：插件名 + 当前 JAR 路径
scripts/halo-test-api.sh plugin-upgrade plugin-yuejian build/libs/plugin-yuejian-1.0.0-alpha.1.jar
# 升级后异步 Reconciler；轮询直到 True|STARTED
scripts/halo-test-api.sh plugin-state plugin-yuejian
# 登录/资产验证（gitignore 记录见 DEVELOPMENT）
scripts/halo-test-api.sh asset /plugins/plugin-yuejian/assets/reading/yuejian-reading.js
```

升级/验证后至少核对：
1. 实例里插件 JAR 的 SHA-256 与 `build/libs/...jar` 一致；若只比较文件大小/名称不算证据。
2. `/plugins/plugin-yuejian/assets/reading/yuejian-reading.js` 响应正文哈希与 `ui/build/dist-reading/yuejian-reading.js` 一致（实际下发的资源就是当前构建）。
3. `plugin-state` 到 `True|STARTED`，Console/reading 资源可访问；检查日志无本插件 `NoClassDefFoundError`/`NoSuchMethodError`/`NoClassDefFoundError`/`InstanceAlreadyExistsException` 等类错误。
4. 升级后重新核对页面/接口实际行为；历史 JAR 哈希与截图只作回归线索。

> 注意：HALO 的 `plugin-state` 是异步的，升级后不应连续猛刷；`PUT` 配置/重启的失败恢复由插件自身处理。测试文件里的合成数据必须清理/自清理；不要把真实阅读内容写入测试库。

## 4. 验收脚本清单（本机真实执行工具，不是 CI 的必要部分）

> 脚本为历史累积验收工具，部分断言依赖当时数据集/版本/外部环境；下表中的“用途”来自脚本头注释。**本轮 2026-12-24 未启动 18090 重跑这些脚本**，最近真机证据见 `project/STATUS.md` 与本地 `Holo/.local/evidence/`。运行前先读脚本头部/前提，脚本可能有写库/迁移/重启行为，不要当只读检查。

| 脚本 | 用途/前提 |
|---|---|
| `halo-test-env-guard-test.sh` | F01 环境隔离防线回归；18090 空闲、自启停 |
| `halo-test-acceptance.sh` | T01 生命周期验收：装/启/禁/卸/重装/重启、资源与日志；需已构建 JAR、已初始化、18090 空闲 |
| `halo-test-t02-acceptance.sh [--skip-jar]` | 三身份权限、稳定 ID/revision、CSRF/Origin、幂等初始化/重启；需运行实例，可能重装 JAR |
| `weread-test-acceptance.sh [--skip-test]` | 微信读书协议本地假上游/单测/静态检查；不需要实例；真实账号验证原为 BLOCKED，后来通过主会话真机另证 |
| `halo-test-t05-acceptance.sh` | **历史旧版 Markdown 口径脚本**（仍提交 `markdown`、断言 text/markdown 导出）；当前 HTML 口径以本轮单测/新验证为准，勿直接期待其全过 |
| `halo-test-t06-smoke.sh` | 主人查询十端点冒烟（合成凭据；需运行实例） |
| `halo-test-t07-acceptance.sh` | 公开发布/撤回（合成数据；会启用公开开关并清理；需运行实例） |
| `halo-test-t10-acceptance.sh` | 历史备份/恢复/迁移/生命周期/安全模式端到端脚本（仍断言 schemaVersion=1，与当前 v2 不一致，需按现行契约更新后才可当回归；本轮未跑）；会重启，禁止用于生产 |
| `b08-t05-e2e.sh` | `/reading` 接口级闭环与错误路径（合成条目/划线，写测试数据） |
| `halo-test-api.sh` | 常用 API 封装：`login`、`plugin-state`、`plugin-upgrade`、`asset` 等 |
| `visual-fixtures.sh` | 历史视觉验收造数/清理（合成 fixture 标签）；用于 18090，勿误用生产 |
| `halo-test-t02... / halo-test-f01-blocked...` | 剧情化/专项脚本；以文件头说明为准 |

不要在文档里写死“PASS=N”；断言数会随数据和版本变化。需要引用时写清命令、日期、commit/制品哈希、实际退出码和输出位置。

## 5. 回滚、灾备与迁移（数据安全最关键）

### 5.1 回滚必须成对

- `YuejianConstants.SCHEMA_VERSION=2`（笔记 HTML 迁移）；旧 JAR 遇到 schemaVersion 更高的数据会进入 `FAILED` 迁移阻塞，拒绝改写数据。**不能只换旧 JAR**。
- 回滚 = 停止实例 → 用升级前的**整份 H2 数据快照**（`work/db/` 目录，连 `.trace.db` 若有）恢复 + 换回匹配的旧 JAR → 启动核对 `schemaVersion`/状态/笔记。H2 文件运行时会变化，不能拿运行中随手复制的半份库；快照前先正常停实例（或按 H2 备份机制），记录哈希。
- 单备份 `yuejian-backup` 是逻辑数据包，不是 H2 整库备份，也没有私有媒体；它不能替代灾备快照。恢复数据包不会回滚旧代码，也不含凭据。

### 5.2 回滚/恢复验收

1. 先在隔离实例做：导出当前备份、正常停实例、复制 `work/db/`（灾备快照）、必要时额外备份 `work/plugins/data/plugin-yuejian/media/`。
2. 若要验证旧 schema 兼容，先用快照在隔离实例换旧 JAR + 旧库；不要在生产演练破坏性卸载。
3. 新版本重启后核对：`migrationState=COMPLETED`、`schemaVersion=2`、笔记正文抽样/迁移未迁移数=0、私有媒体哈希可读、公开/同步开关符合恢复后私密姿态、同步记录无遗留 RUNNING。
4. 记录最终 JAR/配置/数据库/媒体目录哈希与命令输出；不要把真实笔记正文或 Key 写进报告。

### 5.3 备份/恢复产品行为

详见 `data-model.md` §5 与 `BUSINESS.md` §4.5：
- 导出包含 7 个模型（6 类业务数据模型 + State 单例）+ config，不含 `YuejianMedia`/图片、不含 Secret/Key；信封 `schemaVersion` 实际代码为 1（与旧 DEC-030 Q8 文字冲突，见 `project/KNOWN_ISSUES.md` KI-02）。
- 恢复只补缺、不覆盖现有记录；恢复后强制回私密姿态（同步/公开关，门禁关，gateway=UNCONFIGURED），需人工检查后再开。
- 旧 Markdown 备份兼容路径保留并有单测；任何改备份解析/合并的修改都要重跑 `BackupServiceTest` 并做隔离实例闭环。

## 6. 私有媒体运维（G-MEDIA）

- 存储：`<pluginsRoot>/data/plugin-yuejian/media/<内容 sha256 前2位>/<sha256>.bin`；`YuejianMedia` CR 记录 `mediaId/entryId/ownerUsername/mimeType/byteSize/width/height/contentHash/storageKey/createdAt/updatedAt`。同内容共享文件。
- 权限：目录/文件继承宿主进程 umask；隔离实例实测文件为 `-rw-------`。不要把此目录设为 Web 静态目录或公开附件目录。
- 灾备：当前**备份包不含媒体**；完整灾备必须把 H2/数据库快照 + `plugins/data/plugin-yuejian/media/` 一起备份，并验证恢复后可读。首版无删除/GC，孤儿文件可能累积（KL-004），不要手工删除仍被引用的 `contentHash` 文件。
- 只读验证（隔离实例）：对一个已上传文件核对 CR 字段、文件 SHA-256/大小、主人 GET 字节一致、匿名 302、非主人 403（历史结果见 STATUS；本轮未重跑）。

## 7. 常见运维现象（避免误判）

- **重启/升级后临时无法访问**：Halo 插件异步加载；轮询状态、看日志，不要用 1 秒内一次 302/502 判断失败。
- **登录失败仍返回 302**：Halo `/login` 对密码错也可能 302；有速率限制，降频并使用会话 cookie；角色更新异步，需重新登录。
- **ConfigMap 版本一次 +2**：Halo 写 ConfigMap 可能增加两个 metadata.version；乐观锁比较实际值/条件，不比较“+1 假设”。
- **H2 文件哈希每次启动变化**：数据库真正被打开写入，属正常；需要稳定制品证据用 JAR/构建产物哈希，不要用运行中数据库文件哈希。
- **关停时日志有 `ai-foundation`/`AiProvider` ERROR**：Halo 内置插件相关，非本插件失败；但要确认本插件停止日志/进程行为正常。
- **公开页为空**：优先核对登录身份（访客 vs 主人）、`publicEnabled`、发布状态、`lastSuccessfulShelfAt` 24h 新鲜度、隐私核查是否过期；不要直接改 CR 伪造 `sourceVisibilityReady`（详见 `BUSINESS.md`）。
- **真实同步失败**：核对 Secret/Key、网关网络/DNS（不要绕过 SSRF 防护）、`gatewayState`、`upgradeWarning`/Skill 版本；升级闩锁需升级插件+重启清内存闩锁。
- **测试/脚本写坏状态**：仅隔离实例可清；匿名/登录会话来自 `.local`；不要复制含 cookie/secret 的文件到工作树可见处，历史事故见 `KNOWN_ISSUES.md`。
