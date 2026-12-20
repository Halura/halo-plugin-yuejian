# 阅间（plugin-yuejian）本地运行手册（T01 + T02 实测版）

本手册里的每一条命令**都在本机真实执行过**，并附上当时看到的结果。凡是没跑通、只是模板上抄来的命令，都不会出现在这里。
工程根：本仓库的 `Holo/` 子目录（git 仓库根的下一级）。所有命令默认在这个目录下执行；下文一律用相对写法，仓库换位置后不必改文档。

> 隔离红线（每次操作前默读一遍）：只监听 `127.0.0.1:18090`；只用 `.local/halo-2.26.1/work` 这个工作目录；不读生产配置、不碰 `halo.service`、不碰 Cloudflare Tunnel、不用 Docker、不用 Halo 默认账号口令。停止实例只用 PID 文件，绝不按进程名批量 kill。

## 0. 先做这一步：加载本地环境

```bash
source scripts/local-env.sh
```

为什么必须先做：这台机器上 `HOME` 不可写（`touch ~/.gradle_test` 会 `Operation not permitted`），Gradle/pnpm 默认往家目录写缓存会直接失败。这个脚本把 `HOME`、`XDG_*`、`GRADLE_USER_HOME` 全部重定向到工作区内的 `.local/tools/`，并把 `JAVA_HOME` 指向本工程的 JDK 21。

## 1. 后端：编译、测试、打包

```bash
./gradlew --version          # 期望：Gradle 9.4.0 + JVM 21.0.12.1
./gradlew test               # 期望：BUILD SUCCESSFUL，:test 执行 YuejianPluginTest
./gradlew clean test build --write-locks
```

实测结果（2026-10-08）：`BUILD SUCCESSFUL in 2s`，8 个 task 全部执行，产物 `build/libs/plugin-yuejian-1.0.0-alpha.1.jar`（45,439 B）。

说明：
- `--write-locks` 会更新工程根的 `gradle.lockfile`（254 条），改依赖后必须带上。
- 第一次联网解析依赖时可能遇到 `Remote host terminated the handshake`（TLS 握手被对端掐断，属网络波动），**直接重试即可**；重试时本手册附带更长超时：
  ```bash
  ./gradlew test build --write-locks \
    -Dorg.gradle.internal.http.connectionTimeout=60000 \
    -Dorg.gradle.internal.http.socketTimeout=60000
  ```
- 打包前 Gradle 会检查 `ui/build/dist` 与 `ui/build/dist-reading` 是否存在；缺了会直接报错并提示先跑前端构建（见下一节）。这是故意的，避免打出「能装但没界面」的插件包。

## 2. 前端：先构建，再打包

顺序不能反：Gradle 只是把前端产物复制进 JAR，前端本身由 pnpm 构建。

```bash
pnpm --dir ui install --frozen-lockfile     # 期望：Lockfile is up to date / Done
pnpm --dir ui run typecheck                 # 期望：无输出、退出码 0
pnpm --dir ui run lint                      # 期望：Found 0 warnings and 0 errors.
pnpm --dir ui run test:unit                 # 期望：No test files found, exiting with code 0（T01 尚无单测）
pnpm --dir ui run build                     # Console UI → ui/build/dist（ESM）
pnpm --dir ui run build:reading             # 前台阅读资源 → ui/build/dist-reading
```

实测要点：
- `build` 输出：`[ui-plugin-bundler-kit] Output: ESM (automatic; target Halo 2.26.1)`，产物 `build/dist/ui-plugin.json`、`build/dist/main.<hash>.js`、`build/dist/chunks/YuejianConsoleView.<hash>.js`。
- `build:reading` 输出：`build/dist-reading/yuejian-reading.js`（129.95 kB，gzip 40.82 kB）+ `yuejian-reading.css`（0.39 kB）。
- 两条 `Compatibility notes` 只是提示：vue provider 3.5.43 比 Halo 宿主快照 3.5.41 新（best-effort），`@halo-dev/ui-shared` 两侧一致。
- `pnpm` 的缓存目录由 `ui/.npmrc` 限定在工作区内，原因同第 0 节。

### 2.1 静态资源缓存与指纹机制（F05-8）

- **前台阅读静态资源（Thymeleaf 模板 + ReverseProxy）**：
  `src/main/resources/templates/yuejian.html` 引用 `yuejian-reading.js` 与 `yuejian-reading.css` 时，URL 携带 `?v=@readingAssetsHash@`。
  Gradle 的 `processResources` 任务在构建期读取 `ui/build/dist-reading/` 下的 JS 与 CSS 计算其确定性 SHA-256 内容哈希并完成占位符替换。
  - **自动失效**：插件升级部署后，模板中的 URL 版本号跟随内容哈希自动变化，浏览器强缓存自动失效，无需用户手动强制刷新（Ctrl+F5 / Cmd+Shift+R）。
  - **幂等构建**：前端代码未修改时多次构建，内容哈希严格相同；文件名保持不变，符合 `verifyReadingAssets` 严格 2 文件的要求。
- **Halo Console 插件资源（ui/build/dist/）**：
  Console 资源遵循 Halo 官方插件 ESM 规范。Vite 构建时文件名已自动带内容哈希（如 `main.<hash>.js`、`chunks/*.js`），并通过 `ui-plugin.json` 索引入口。Halo Console 动态读取插件清单加载入口文件，已原生具备内容哈希缓存失效能力（属于 Halo 框架侧机制，本插件无需也不应修改 Halo）。

## 3. 隔离 Halo 实例：启动、初始化、停止

```bash
scripts/halo-test-start.sh    # 期望：[halo-test-start] 已就绪（7s），http://127.0.0.1:18090
scripts/halo-test-setup.sh    # 只在第一次用；期望：POST /system/setup -> HTTP 204
scripts/halo-test-stop.sh     # 期望：[halo-test-stop] 已优雅退出（4s）。
```

脚本做了什么（都可在 `.local/halo-2.26.1/` 下查到）：
- `secrets.env`（权限 600，已被 `.gitignore` 排除）：数据库口令 24 字节随机、管理员口令 20 字节随机，都只在这台机器上生成，**从不打印**。
- `application-yuejian-test.yaml`（600）：由 `scripts/halo-test/application-yuejian-test.yaml.tmpl` 渲染，只监听 `127.0.0.1:18090`，`halo.work-dir` 指向 `.local/halo-2.26.1/work`，H2 独立文件中；actuator 只暴露 health/info。
- 控制台日志追加写 `.local/halo-2.26.1/logs/console.log`（每次启动插入 `====` 分隔标记），Halo 自身日志在 `.local/halo-2.26.1/work/logs/halo.log`。
- PID 写在 `.local/halo-2.26.1/halo.pid`；停止脚本只对这一个 PID 发 SIGTERM，60 秒不退才 SIGKILL。

### 3.1 环境隔离防线（独立审查 F01 的修复）

问题：Spring 的属性优先级里**环境变量高于配置文件**，所以父 shell 里若存在 `SPRING_R2DBC_URL`、
`HALO_WORK_DIR`、`SERVER_ADDRESS` 之类的变量，就能把隔离实例悄悄指到别的数据库、别的工作目录或非回环地址。
`scripts/halo-test-start.sh` 用两层防线处理，任何一层不满足都不会带着风险继续跑：

1. **fail-closed 拒绝（启动前，早于任何文件写入）**：`assert_env_isolated()` 扫描当前环境，
   命中 `SPRING_*`、`SERVER_*`、`MANAGEMENT_*`、`LOGGING_*`、`HALO_*`（`HALO_TEST_*` 除外）、
   `JAVA_TOOL_OPTIONS`、`JDK_JAVA_OPTIONS`、`_JAVA_OPTIONS`、`JAVA_OPTS`、`JAVA_OPTIONS`、`CLASSPATH`
   就打印被点名的变量并 **exit 1**（只打印变量名，不打印值），同时给出清理示例：
   `env -u SPRING_R2DBC_URL ... bash scripts/halo-test-start.sh`，或
   `env -i HOME=... PATH=... bash scripts/halo-test-start.sh`。
2. **用系统属性钉死（`-D` 优先级高于环境变量）**：监听地址/端口、`halo.work-dir`、`spring.config.additional-location`、
   `spring.r2dbc.url`、日志路径、actuator 暴露项全部以 `-D` 传入；数据库口令仍然只留在 600 权限的 YAML 里，
   **不上命令行**，避免被 `ps` 看到。
3. **就绪后的运行时断言**：就绪之后还会用 `lsof` 检查监听套接字非空且**全部在回环**（出现非回环监听就杀掉进程、删 PID 文件并以非 0 退出），
   并确认本实例的 `.local/halo-2.26.1/work/db/halo-next.mv.db` 存在。所以「脚本 exit 0」本身就意味着这三条断言都过了。

```bash
# 防线回归（19 项断言；要求 18090 空闲，脚本自己会起停一次实例）
scripts/halo-test-env-guard-test.sh        # 期望：通过 19，失败 0

# 完全清空父环境也能正常起隔离实例（证明不依赖任何外部注入项）
env -i PATH=/usr/bin:/bin:/usr/sbin:/sbin bash scripts/halo-test-start.sh   # 期望 exit 0，监听 127.0.0.1:18090
```

初始化为什么走表单：本版本 `POST /api/v1alpha1/system/setup`（JSON）在未初始化状态下也会 302 到 `/login?authentication_required`，走不通；可用的是服务端渲染的 `POST /system/setup`（实测返回 204）。已初始化的实例再跑 `halo-test-setup.sh` 会打印「实例已初始化…跳过初始化」并正常退出。

## 4. 登录与控制台接口（插件安装、启停）

```bash
scripts/halo-test-api.sh login
scripts/halo-test-api.sh plugin-list
scripts/halo-test-api.sh plugin-install build/libs/plugin-yuejian-1.0.0-alpha.1.jar
scripts/halo-test-api.sh plugin-state   plugin-yuejian
scripts/halo-test-api.sh plugin-enable  plugin-yuejian
scripts/halo-test-api.sh plugin-disable plugin-yuejian
scripts/halo-test-api.sh plugin-uninstall plugin-yuejian
scripts/halo-test-api.sh asset /plugins/plugin-yuejian/assets/reading/yuejian-reading.js
```

实测结果：`login -> HTTP 302`（成功后跳 `/uc`）；`plugin-install -> HTTP 200`；`plugin-set-enabled(true) -> HTTP 200`，2 秒内状态 `phase = STARTED`；禁用后 `phase = DISABLED, enabled = False`；`plugin-uninstall -> HTTP 200` 且 `.local/halo-2.26.1/work/plugins/` 下对应 jar 消失。

底层接口（脚本里就是这些，方便直接 curl 排查）：
- 登录页 `GET /login`；口令要用页面内嵌的 RSA 公钥（JSEncrypt，PKCS#1 v1.5）加密后再 POST。脚本用 `openssl pkeyutl -encrypt -pubin -inkey ... -pkeyopt rsa_padding_mode:pkcs1` 复现。
- Console API 前缀 `/apis/api.console.halo.run/v1alpha1`（安装插件：`POST .../plugins/install`，multipart 字段名 `file`）。
- 扩展 API 前缀 `/apis/plugin.halo.run/v1alpha1`（启用/禁用＝把 `spec.enabled` 改成 true/false 后 `PUT .../plugins/{name}`；卸载＝`DELETE`）。
- 所有写操作都要带 `X-XSRF-TOKEN` 请求头，值取自 cookie jar 里的 `XSRF-TOKEN`；写操作后 cookie 会轮换，脚本每次都重新读。

## 5. 验收检查（T01 的门禁）

```bash
# 5.1 两套前端入口都要能访问，且互不干扰
scripts/halo-test-api.sh asset /plugins/plugin-yuejian/assets/ui/ui-plugin.json          # 期望 200 application/json
scripts/halo-test-api.sh asset /plugins/plugin-yuejian/assets/reading/yuejian-reading.js # 期望 200 text/javascript
scripts/halo-test-api.sh asset /plugins/plugin-yuejian/assets/reading/yuejian-reading.css# 期望 200 text/css
scripts/halo-test-api.sh asset /                                                        # 期望 200 text/html（首页/主题正常）

# 5.2 Console 页面（要带会话）
curl -s -o /dev/null -w '%{http_code}\n' -b .local/halo-2.26.1/session.cookies \
  http://127.0.0.1:18090/console                                                        # 期望 200

# 5.3 产物审计：只有一个我们自己的 class，不夹带 Halo/Spring 另一套
jar tf build/libs/plugin-yuejian-1.0.0-alpha.1.jar | sort
jar tf build/libs/plugin-yuejian-1.0.0-alpha.1.jar | grep -cE '^run/halo|^org/springframework|^BOOT-INF|^jakarta/'   # 期望 0
jar tf build/libs/plugin-yuejian-1.0.0-alpha.1.jar | grep -c '\.class$'                                              # 期望 1
shasum -a 256 build/libs/plugin-yuejian-1.0.0-alpha.1.jar

# 5.4 敏感串扫描（解开 jar 后全量搜）
rm -rf .local/audit/yj-final && mkdir -p .local/audit/yj-final
(cd .local/audit/yj-final && jar xf "$OLDPWD/build/libs/plugin-yuejian-1.0.0-alpha.1.jar")
grep -rIloE "BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|AKIA[0-9A-Z]{16}|api[_-]?key[\"'\"' ]*[:=]|Authorization: Bearer" .local/audit/yj-final || echo "无敏感串命中"
```

实测结果：4 条资源全部 200；`/console` 带会话 200、不带会话 302 到登录页；核心库命中数 0；敏感串无命中。**注（2026-10-24）**：原文「JAR 19 个条目、class 文件仅 `YuejianPlugin.class`」是 T01 时代的事实，当前 JAR 含全部业务类（830 个 zip 条目 / 741 个 `.class`，见 T7 校验），已作废。

### 5.5 全生命周期与资源验收（一条命令、37 项断言）

```bash
scripts/halo-test-acceptance.sh            # 期望：结果：通过 37，失败 0（exit 0）
```

它按顺序做完并**逐项断言真实响应/异步状态**（不是看脚本退出码）：启动隔离实例并核对 PID/readiness/监听/独立库 →
登录并核对会话（带会话 200、不带会话 302）→ 重启后插件自动 `True|STARTED` → 首页与两套资源、`/console`、负向 404 对照 →
禁用轮询到 `False|DISABLED` → 启用轮询回 `True|STARTED` → 卸载轮询到「插件对象与 JAR 都消失」→ 重装后为未启用 →
启用到 `STARTED` → 重启后仍自动 `STARTED` → 本轮日志类加载错误 0、`ERROR` 0、含
`Plugin plugin-yuejian started with state STARTED.`。

两条需要写进结论的实测行为（不是缺陷，避免下次误判）：
- **路由按插件对象注册，与运行状态无关**：插件处于 `DISABLED` 时 `/plugins/plugin-yuejian/assets/reading/yuejian-reading.js` 仍是 200（129952 B）；
  只有**卸载**（扩展对象消失）后才变 404。验收时不要把「禁用后资源仍可访问」当成漏配。
- `/` 首页体积在 20681–20997 B 之间波动（主题渲染含时间/随机片段），断言用「>15000 B」而不是精确值。

### 5.6 环境隔离防线回归（F01）

```bash
scripts/halo-test-env-guard-test.sh        # 期望：通过 19，失败 0（exit 0）
```

第 1 层用 `.local/audit/f01/` 下的**无害本地值**注入 10 个变量（`SPRING_R2DBC_URL`、`HALO_WORK_DIR`、`SERVER_ADDRESS`、
`SERVER_PORT`、`SPRING_CONFIG_ADDITIONAL_LOCATION`、`SPRING_APPLICATION_JSON`、`JAVA_TOOL_OPTIONS`、`JDK_JAVA_OPTIONS`、
`_JAVA_OPTIONS`、`JAVA_OPTS`），断言脚本拒绝启动且点名变量、不留进程/PID/被注入的数据库；
第 2 层带着同样的注入直接跑脚本里那套 `-D` 命令，断言仍监听 `127.0.0.1:18090`、监听全在回环、注入的 db/work 都没被创建、本实例 db 文件确实被使用。

### 5.7 T02 验收：模型、绑定、权限、凭据校验与 CSRF（一条命令、95 项断言）

```bash
scripts/halo-test-t02-acceptance.sh              # 期望：通过 95，失败 0（exit 0）；先升级安装 build/libs 里的新 jar
scripts/halo-test-t02-acceptance.sh --skip-jar   # 期望：通过 94，失败 0（exit 0）；只验不装
```

覆盖并**逐项断言真实响应**：实例就绪 → 超管登录 → 升级安装 jar → `True|STARTED` →
`C/session`（64 位 token、`settingsRevision`）→ `YuejianState/main`（`boundOwnerUsername`、`schemaVersion=1`）→
66 字符 ID 条目创建/按名读取 → **匿名 302**（无数据泄露）→ 外部账号（无角色）**403** →
临时授予本插件主人角色后重新登录 → `O/session`、`C/status` 命中**第二层 `OWNER_REQUIRED`** →
撤销授权 → 写保护矩阵（无 token 403、错 token 403、跨站 Origin 403、同站不同主机名 Origin 403、
非 JSON `Content-Type` 400、缺 `expectedRevision` 428、白名单外字段 400、正确 revision 200、过期 revision 409）→
首次初始化（清空 ConfigMap 内容 → `expectedRevision=null` 200 → 再传 `null` 409）→
同步记录置 `RUNNING` → 停用（`DISABLED`）→ 启用 → 重启后幂等初始化（`YuejianState` 版本不变、主人绑定保持、
条目与同步记录仍可读、配置内容保留、`RUNNING` 被标记 `INTERRUPTED`）→ 日志类加载错误 0、本插件 `ERROR` 0。

第 8 节（T19 追加，30 项）覆盖**凭据真实性与隐私字段写入边界**：用**纯合成 Secret** 验
`secretConfigured` 四态（无引用 / 指向不存在的 Secret / 存在但 `apiKey` 为空 / `apiKey` 非空），
`C/session` 与 `C/status` 两处一致；两个响应体与插件、Halo 日志都不含合成 Key；原始模型匿名
`POST`/`PUT`/`DELETE` 302 且 `Location` 指向登录页、响应体为空；已登录非主人 403；带 Cookie 无 `Origin` 403；
跨子域 `Origin` 403；正确 `Origin`+CSRF 200 对照；结束后复原 `secretName=null` 并删除合成 Secret 与条目
（脚本可重复执行）。

两个**脚本自身**的实测经验（不是产品缺陷，重复执行时别再误判为失败）：

- Halo 对 `/login` 有速率限制，短时间连续登录会被瞬时限速（现象：口令正确但拿不到 302 或跳到
  `/login?error`）。`login_as` 已内置 3 次退避重试（每次间隔 20 秒），日志里出现
  `[login] ... 第 N 次登录未成功` 属正常重试，不是失败；
- 插件启动后 `YuejianInitializer` 是**异步**建 `YuejianState` 的，升级安装 jar 后立即断言会 404。
  脚本已在第 1 节后等到 `yuejianstates/main` 可读（最多 60 秒）。

实测中确认的 Halo 2.26.1 行为（**不是缺陷，别再误判**）：

| 现象 | 说明 |
| --- | --- |
| 重名创建返回 **400「名称重复」** | 不是 409。验收脚本按「已存在（重复执行）」接受 |
| `spec.enabled=false` 后 phase 是 **`DISABLED`** | 不是 `STOPPED`；约 2 秒内到位 |
| `/login` 口令错误也返回 **302** | 只是跳到 `/login?error=...`。判登录成功必须看 `Location`（非 `/login`）或做会话探针 |
| 登录用户**新建角色授权后必须重新登录** | Spring Security 的 `Authentication` 在登录时固化在会话里；不重登会一直停在 Halo RBAC 的纯文本 403，到不了第二层 `OwnerGuard` |
| 角色聚合是**异步**的 | 新 RoleBinding 生效要十几秒，用轮询等待错误码而不是 `sleep` 猜 |
| Halo 按 `plugin.yaml#spec.configMapName` **预建 ConfigMap** | 删除后还会被 finalizer/GC 拖住，`settingsRevision` 不会立刻归 0；要构造「首次初始化」应改为清空 `data` |
| ConfigMap 写入会一次跳 2 个版本 | 观测到 `21 → 23`；断言用「revision 前进且不等于旧值」，不要断言 +1 |
| `/apis/uc.api.*`、`/apis/console.api.*` 对**普通登录用户**的 403 是 Halo 纯文本 | 本插件的 JSON 错误体只有在通过 Halo RBAC 后才会出现（这也证明角色没有把主人才有的权限整体放给 `authenticated`） |

### 5.8 手工核对 O/C 端点（curl）

```bash
J=.local/halo-2.26.1/session.cookies
source scripts/local-env.sh                     # 取 HALO_TEST_ADMIN_* 与实例地址
scripts/halo-test-api.sh login                  # 管理员登录（口令不打印）
C=http://127.0.0.1:18090/apis/console.api.yuejian.tuchuan.xyz/v1alpha1
curl -s -b $J -c $J "$C/session" -D -           # 200，body.data.csrfToken / settingsRevision，Cache-Control: no-store
curl -s -b $J "$C/status"                       # 200，绝不含 Key
# 写请求：三个头缺一不可（token 取上面的 csrfToken，Origin 必须精确等于 publicOrigin）
curl -s -b $J -X PUT "$C/settings" \
  -H 'Content-Type: application/json' \
  -H "X-Yuejian-CSRF: <64 位 token>" \
  -H 'Origin: http://127.0.0.1:18090' \
  --data-binary '{"expectedRevision":"<status 里的 settingsRevision>","syncEnabled":false}'
```

预期：缺 `X-Yuejian-CSRF` → 403 `CSRF_REJECTED`；Origin 不匹配 → 403；非 JSON `Content-Type` → 400；
缺 `expectedRevision` → 428；版本过期 → 409 `VERSION_CONFLICT`。


## 6. 日志检查（每次启停后都要看）

```bash
grep -cE "NoSuchMethodError|NoClassDefFoundError|ClassNotFoundException" .local/halo-2.26.1/logs/console.log
grep -cE "NoSuchMethodError|NoClassDefFoundError|ClassNotFoundException" .local/halo-2.26.1/work/logs/halo.log
grep -nE "ERROR" .local/halo-2.26.1/work/logs/halo.log
grep -n "plugin-yuejian" .local/halo-2.26.1/work/logs/halo.log | tail -20
```

- 前三类致命错误计数实测为 **0**。
- `ERROR` 不是恒为 0：**Halo 自带的 `ai-foundation` 插件在进程关闭时**会抛
  `run.halo.app.extension.exception.SchemeNotFoundException: Scheme not found for aifoundation.halo.run/v1alpha1/AiProvider`
  （栈顶 `AiFoundationPlugin.stop`）。这是 Halo 自带插件的问题，与阅间无关；同一时刻本插件的日志是
  `Stopped xyz.tuchuan.yuejian.YuejianPlugin` → `Closed plugin context` → `Reset plugin context`，干净退出。
  验收时如果看到这条 ERROR，要先确认它属于 `ai-foundation`，不要把它算成本插件通过或失败。

## 7. 本机环境限制（踩过的坑，别再踩）

| 现象 | 原因与对策 |
| --- | --- |
| `gradle: Could not initialize native services` | HOME 不可写。先 `source scripts/local-env.sh`，把 `GRADLE_USER_HOME` 指到工作区 |
| `pnpm dlx ... EPERM ... ~/Library/Caches/pnpm/dlx` | `dlx` 的缓存目录写死在 HOME，本沙箱不可用；官方脚手架生成器因此没法跑，骨架按模板原文手写（见 `docs/versions.md` 第 6 节） |
| 大文件下载中途 `curl` 退出码 18 | 部分传输。用 `curl -C -` 续传，再比对官方 `.sha256` 与字节数 |
| macOS 没有 `timeout` 命令 | 用工具自带超时，或 `gtimeout` |
| 依赖解析偶发 `Remote host terminated the handshake` | 网络波动，重试并加长 HTTP 超时（见第 1 节） |
| 脚本里 `$VAR` 后面紧跟中文全角字符 | 在 `set -u` 下全角字符会被当成变量名的一部分并报 `unbound variable`；一律写 `${VAR}` |
| `curl -w '%{http_code} %{redirect_url}'` 读 `Location` | 判断登录成败只能这样读，`-o /dev/null` 里没有响应头 |
| 手工 `curl` 写 ConfigMap 前要 `python3` 去掉 `managedFields`/`deletionTimestamp` | 带上 `managedFields` 会被 Halo 拒绝或造成版本跳动 |

## 8. 明确不做的事

- 不执行 `haloServer` / `watch`（DevTools 的这两个任务可能需要 Docker，T01 禁止）。
- 不使用 Halo 的默认账号口令，不读生产工作目录，不接生产数据库。
- 不把真实阅读内容、账号 Cookie、微信读书凭据写进任何工程文件或日志。
- 不改动、不重启生产博客（`halo.service`）与 Cloudflare Tunnel；本手册所有命令都只作用于 `127.0.0.1:18090` 的隔离实例。
- **计划里提到的 `test:e2e` 在 T01 还不存在**（没有 e2e 框架、没有测试文件），本手册故意不把它列成可用命令；等真正落地后再补进来，避免留下「写了跑不了」的命令。

### 5.9 失败后把隔离实例恢复到「旧数据 + 旧 JAR」（整文件恢复）

> 何时用：某次升级把库结构改了（如 F05 的 `schemaVersion` 1→2）但升级本身要撤回，
> 需要把实例退回升级前的状态。**只做整文件替换，不对 H2 执行任何 SQL、不手工编辑 CR。**
>
> 为什么写在 runbook 而不是 `VISUAL_ACCEPTANCE_RUNBOOK.md`：这是**实例运维动作**（备份/替换/启停），
> 与视觉验收无关；验收手册只描述截图与视口。

1. **另存失败现场**（先保住证据，再动手）
   ```bash
   cd "$(git rev-parse --show-toplevel)/Holo"   # 工程根 = 仓库根下的 Holo/
   source scripts/local-env.sh
   lsof -nP -iTCP:18090 -sTCP:LISTEN          # 必须无输出（实例已停）
   DEST=.local/backup/f05-migration/v2-failed-$(date +%Y%m%d-%H%M%S); mkdir -p "$DEST"
   cp -p .local/halo-2.26.1/work/db/halo-next.mv.db "$DEST/halo-next.mv.db"
   shasum -a 256 "$DEST/halo-next.mv.db" | tee "$DEST/sha256.txt"
   ```
2. **停实例**（若还在跑）：`scripts/halo-test-stop.sh` —— 必须看到「已优雅退出」，并确认 18090 释放。
3. **整文件恢复 H2**，并**在替换前后各核对一次 sha256**（源文件不符就停手）：
   ```bash
   SRC=.local/backup/f05-migration/20261024-134137/halo-next.mv.db
   shasum -a 256 "$SRC"                      # 期望 ae8f7c6b…bdd3
   cp -p "$SRC" .local/halo-2.26.1/work/db/halo-next.mv.db
   shasum -a 256 .local/halo-2.26.1/work/db/halo-next.mv.db   # 必须与源文件一致
   ```
4. **换回匹配的 JAR**（新数据配旧 JAR 会触发迁移器的降级保护，必须成对）：
   ```bash
   shasum -a 256 .local/halo-2.26.1/work/plugins/plugin-yuejian-1.0.0-alpha.1.jar
   # 期望 cf96c7bd93f9d848df7469076c05980d1dcdf7034d6f71f5f6f0b8971e39485f（如需换回）
   ```
5. **启动并验证**（§2.7 快照 + 8090 守卫）：
   ```bash
   bash .local/evidence/T2/snap_logs.sh <任务> before-start
   scripts/halo-test-start.sh && scripts/halo-test-api.sh login
   curl -s -b .local/halo-2.26.1/session.cookies \
     http://127.0.0.1:18090/apis/console.api.yuejian.tuchuan.xyz/v1alpha1/session
   ```
   - 期望 `schemaVersion=1`、插件 `phase=STARTED`；
   - 本次启动段落里 **不应**出现 `SchemaViolationException` / `Failed to validate plugin.halo.run`；
   - 若出现同类循环：等 5–10 分钟再判定（Halo 的 PluginReconciler 会自愈重试，参见 10-15 的历史日志）。
6. **收尾**：`scripts/halo-test-stop.sh` → `snap_logs <任务> after-stop` → 确认 18090 释放、8090 未监听。

> ⚠️ 一个容易误判的点：**恢复后启动一次，H2 文件的 sha256 会变**（Halo 打开库会写回）。
> 「恢复成功」的判据是**替换那一刻**的 sha256 相等 + 启动后接口 `schemaVersion` 与预期一致，
> 而不是运行后文件哈希不变。

### 5.10 回滚硬规则（schemaVersion 迁移之后，2026-10-24）

> 适用于任何「已把库结构升到更高版本」的升级（本仓库当前是 F05：`schemaVersion` 1 → 2，笔记正文 Markdown → HTML）。

1. **回滚 = 数据 + 代码成对回退，不能只换 JAR。**
   迁移后 `markdown` 键已被清空、正文只在 `bodyHtml` 里；旧 JAR 只认 `markdown`，只换 JAR 会让**笔记正文读成空**。
   正确顺序：停实例 → 用迁移前的 H2 副本整文件覆盖 → 装回匹配的旧 JAR → 启动验证。
2. **代价必须提前讲清**：迁移之后新写入的数据在回滚后会**丢失**（因为恢复的是迁移前的库副本）；
   旧 JAR 也读不了 v2 的新备份包。所以回滚是"回到升级前那一刻"，不是"降级但保留新数据"。
3. **旧 JAR 遇 v2 数据进入「迁移阻塞」是预期保护行为，不是故障**：
   日志会出现 `检测到 schema 降级：库中 schemaVersion=v2，当前插件只支持到 v1；已进入迁移阻塞`，
   `migrationState` 置 `FAILED`。这说明迁移器的降级保护生效了（宁可阻塞也不让旧代码写坏新数据），
   **不要**因此去手工改 CR 或改配置绕过。
4. 升级前务必留两份底：**数据包**（`POST C/backups/export`）+ **停机后的 H2 副本**（`work/db/halo-next.mv.db`），
   并把两者的 sha256 记进当次交付记录（示例见 `FOLLOWUP_DELIVERY.md` 的 F05-4a 节）。

### 5.11 本地前台预览须知（为什么未登录时 /reading 书架为空）

本地隔离实例启动后，在浏览器访问 `http://127.0.0.1:18090/reading` 时：
1. **未登录访客视角（书架显示「还没有公开的书目」）**：
   这是本插件的核心隐私安全红线（主动公开原则，DEC-018）：从微信读书同步导入的书目默认属于站长私密资产，未在后台显式点击发布前绝对不对外公开。因此普通访客访问公开前台看到的书架为空，**属于预期防御行为，绝非数据丢失或接口异常**。
2. **切换为主人视角检查完整书架**：
   若需检查同步落库的图书、阅读进度、划线、笔记等完整数据：
   - 先在同一浏览器中访问 `http://127.0.0.1:18090/console`；
   - 输入测试管理员账号 `yuejian-admin` 与口令（见 `.local/halo-2.26.1/secrets.env` 中的 `HALO_TEST_ADMIN_PASSWORD`）完成登录；
   - 登录成功后再刷新 `http://127.0.0.1:18090/reading`，前台页面探测到主人会话（`O/session`）后会自动解锁主人视图，呈现完整书架网格并开放私人笔记、划线和发布等交互。

## 9. 私人笔记图片（G-MEDIA）运维与验收（2026-12-20 实测）

### 9.1 私有媒体存储与权限

- 物理文件：`<隔离实例 work>/plugins/data/plugin-yuejian/media/<contentHash 前2位>/<contentHash>.bin`（按内容 SHA-256 去重，相同内容共享同一文件）。
- 记录：Halo 扩展模型 `YuejianMedia`（`metadata.name = med_<32位小写十六进制>`，只建 `spec.entryId` 索引）。
- **不写入** Halo 公开附件库（`work/attachments` 或 `/upload/**`）；宿主编辑器 `image/figure/upload` 扩展保持禁用，前端通过 `ExtensionsKit.customExtensions` 注入自建受限节点 `yuejianImage`。
- 隔离实例实测文件权限为 `-rw-------`（目录 `drwxr-xr-x`）；权限随宿主进程 umask，部署时请确认运行 Halo 的系统账号与备份账号权限。
- 首版无删除/GC：删除笔记或替换正文不会清理已上传图片，可能留下孤儿媒体；相同内容共享物理文件，清理时需按引用计数另行设计。

### 9.2 限制与边界

- 仅接受有效 PNG / JPEG（按文件内容识别并完整解码）；单张 ≤5 MiB、每边 ≤4096 像素、总像素 ≤16,000,000；超 5 MiB 返回 413 `CONTENT_TOO_LARGE`，格式/损坏/尺寸问题返回 400 `VALIDATION_FAILED`。
- 外链只接受 `http`/`https` 引用并原样保存，服务端不抓取/不代理；打开笔记时浏览器直接向第三方请求。
- 单文件 HTML 导出保留安全外链，但**不内嵌私有图片**（导出文件内已加说明）；旧 Markdown 路径仍不显示图片。
- 备份仍只含原有七个模型，**不含 `YuejianMedia` 记录与私有图片文件**；`SCHEMA_VERSION` 保持 `2`。若需完整灾备，应另行备份 `plugins/data/plugin-yuejian/media/` 目录与 Halo 数据库。
- 读取仅主人：未登录访问 `/apis/**` 由 Halo 返回 302 登录页；已登录但无权限/非主人返回 403，均不返回图片字节；不存在/不属于该条目/文件缺失统一 404「图片不存在」。

### 9.3 验收命令（隔离实例 18090）

```bash
# 1) 上传（需主人会话 cookie、X-Yuejian-CSRF、Origin 与 multipart 的 file 字段）
curl -s -b .local/halo-2.26.1/session.cookies \
  -H "X-Yuejian-CSRF: <从 GET O/session 读取>" -H "Origin: http://127.0.0.1:18090" \
  -F "file=@sample.png;type=image/png" -w '\nHTTP %{http_code}\n' \
  http://127.0.0.1:18090/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/<entryId>/images
# 期望 201，data.relativeUrl = /apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/<entryId>/images/med_<32hex>

# 2) 主人读取（期望 200 image/png，字节一致，带 private, no-store / nosniff / CSP sandbox / X-Frame-Options: DENY）
curl -s -b .local/halo-2.26.1/session.cookies -D - -o out.png "<relativeUrl>"
# 3) 匿名读取（期望 302 到 /login?authentication_required，0 字节）
curl -s -D - -o /dev/null "<relativeUrl>"
# 4) 非主人已登录（期望 403，无图片字节）
curl -s -b <非主人 cookie> -D - -o /dev/null "<relativeUrl>"
```

2026-12-20 隔离实例实测结果：PNG/JPEG 上传 201 且读取字节一致；匿名 302、非主人 403；缺 CSRF/错 Origin 403、非 multipart 400；GIF/伪造 PNG/截断 PNG 400、>5 MiB 413；缺字段/多文件/重复 file 400；不存在或跨条目 mediaId 404；恶意 `<img>`（javascript:/data:/公开附件/协议相对/带凭据/onerror/style/超大 width）保存后被净化，安全外链保留；重启 Halo 后图片字节与笔记仍可读；Console 真机完成外链插入、本地 PNG 上传、粘贴 JPEG 上传、保存、刷新重读与只读阅读页显示；导出 HTML 含安全外链与私有图片引用但不内嵌 base64，并带说明与 `img-src http: https:` CSP。
