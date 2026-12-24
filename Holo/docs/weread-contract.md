# 微信读书协议适配契约（T03）

本文是 `xyz.tuchuan.yuejian.weread` 包的接口契约与证据说明，也是 T04/T06 消费本层输出时的取值口径来源。
**每一行都以「资料快照 + 本仓库真实代码/测试」为依据；没有依据的一律标 UNKNOWN，不猜字段、不猜单位。**

- 资料快照：官方 weread-skills **1.0.6**（记录时间 2026-11-18；上一版 1.0.5）。原 `references/weread/` 资料包因开源化移出公开仓库，历史副本仅在本机忽略归档 `.local/open-source-archive/references/weread/`（本文件不依赖它运行/测试；后续升级请从官方发布重新获取并更新此处/夹具/测试）。当时快照哈希：
  - `SKILL.md` `fad2f2c836a2823a5b3b3cd1d718d259830d0a5ad358bf52e7dbbe59fd7bbd52`
  - `shelf.md` `5d5658396dae1d36cec8f2509a82582978e9ecfe9cfe87d8d02ebf3a013ec514`
  - `book.md` `5578ef66944f71e654934f534c388f70ac55d0f2b429dd32c1f8415121e12fe6`
  - `notes.md` `9c515bbadcd01c11392ae6fc2919a227e67562db1eb59c99a30087a8ca53e963`
  - `readdata.md` `35534d41984199b315f565a0c468346b1115ebfb5a5b09d89685aec9c820434c`
  - `search.md` `8809e5c480ec448c834b1693db4302f512f40be0a74f783e7645babeff16137f`
  - `discover.md` `d27d7b51b44ab2589ad063f376f4922eda3b71fd1fab41e46f8f6391a6518782`
- 授权状态：**已获得真实 API Key 并已用它完成真实账号验证**（t20/t21/t22/t24 轮次：真实同步、协议升级复核、发布/访客/撤回闭环、进度回查；2026-11-18 完成 1.0.6 协议升级并真实复测：同步四组件全 SUCCEEDED，搜索/推荐/相似/章节目录真实数据 200，证据 `.local/evidence/skill-106/`）。
  本节以下所有历史「实测」描述中，凡注明为内存假服务器（`src/test/.../FakeGateway.java`）与单元测试的，仍指当时的口径、不冒充真实账号证据；
  **真实凭据的任何值都不写入本文件**（不记账号、不记内容、不记数据）。
- 代码入口：`WereadGateway`（常量）、`WereadGatewayClient`（出站）、`WereadApi`（类型化方法）、
  `weread/dto/*`（映射）、`WereadException`（错误）、`WereadRateLimiter`（限速）、`WereadCredentials`（Key 读取）。

---

## 1. 网关请求契约

| 项目 | 值 | 依据 |
| --- | --- | --- |
| URL | `https://i.weread.qq.com/api/agent/gateway` | `SKILL.md` 请求格式示例 |
| Method | `POST` | `SKILL.md` |
| Content-Type / Accept | `application/json` | `SKILL.md` |
| 认证 | `Authorization: Bearer <API Key>` | `SKILL.md` |
| 版本上报 | body 必须有 `skill_version`，取快照顶部 `version: 1.0.6` | `SKILL.md` 通用规则 1 |
| 展示字段（1.0.5 观察，仅展示层） | 1.0.5 快照在 `shelf.md`/`book.md`/`search.md`/`discover.md` 的展示说明里新增 **`readerLink`（阅读器跳转链接）**，与既有 **`deepLink` 并存**（`deepLink` 在 1.0.5 中仍保留）。本项目解析层仍读 `deepLink`（`ShelfSnapshot`/`BookDetail`/`BookSummary`）；接口面与字段均未删除或改名 → **不改动任何请求/响应契约条款** | `shelf.md`/`book.md`/`search.md`/`discover.md` |
| 1.0.6 观察（context 与 upgrade_info 语义） | ① 1.0.6 在 `/store/search`、`/book/recommend`、`/book/similar` 新增 `context`（**必填（Agent）；接口兼容层面可省略**）。本项目为服务端集成、无对话用户原话可上报，**不传 context**；2026-11-18 真实调用 O/search（200，20 条）、O/recommendations（200，12 条）、O/similar（200，12 条）均被网关接受。② 1.0.6 `SKILL.md` 通用规则 1 把 `upgrade_info` 改为**非阻塞升级通知**（对话 Agent 指引）；2026-11-19 用户拍板：本项目改为**告警不拦截、硬错误仍闩锁**（CCP-SK106-02，见 §1.1） | `search.md`/`discover.md`/`SKILL.md` 通用规则 1/9 + 2026-11-18 实测 |
| 参数位置 | **业务参数与 `api_name`、`skill_version` 同级平铺**；禁止 `params`/`data`/`body` 包裹 | `SKILL.md` 通用规则 2 与 few-shot 反例 |
| 身份 | 由 API Key 绑定（vid），不手动传 vid | `SKILL.md` 概述 |

实现要点：

- `WereadGatewayClient.payload(apiName, params)` 依次写入 `api_name` → 各业务参数 → `skill_version`；
  调用方传入的 `api_name`/`skill_version` 会被**忽略**（不可被覆盖），保留键不会被平铺成业务参数。
- 参数类型：`Boolean`/`Integer`/`Long`/`Double` 按 **JSON 数字/布尔**发送，其余 `String.valueOf`。
  理由：快照把 `count`/`maxIdx`/`lastSort`/`synckey` 声明为 int；一律字符串化属于协议偏差。
  （`lastSort` 例外：`notebooks.json` 实测该字段可能是字符串，见 §6 游标规则。）
- **Jackson 3 坑（必须保留的记录）**：Spring 7 的 `WebClient` JSON 编码器用的是 Jackson 3
  （`tools.jackson`），它不认识 Jackson 2 的 `ObjectNode`；`bodyValue(ObjectNode)` 会把节点当普通 POJO
  序列化，实测服务器收到 `{"array":false,"bigDecimal":false,…,"nodeType":"OBJECT"}`（21 个布尔 getter）。
  因此 `sendOnce` 先用本类 Jackson 2 `mapper.writeValueAsString(payload)` 得到 String，再 `bodyValue(json)`。
  本仓库 `testRuntimeClasspath` 同时存在 `com.fasterxml.jackson.core:jackson-databind:2.22.0` 与
  `tools.jackson.core:jackson-databind:3.1.4`。

### 1.1 超时、重试、预算、限速（§4.4）

| 项目 | 值 | 行为 |
| --- | --- | --- |
| 连接超时 | 5s | `HttpSecurityUtils.secureHttpClient()` |
| 响应超时 | 15s | 每次尝试各自计时 |
| 单次操作预算 | 40s（含重试与退避） | 退避后预计超过 deadline 时**立即失败**，不再等待 |
| 响应体上限 | 8 MiB | `HttpSecurityUtils.maxResponseSizeFilter(8MiB)`；超限抛 `DataBufferLimitException` → `TOO_LARGE` |
| 重试 | 网络错误与 5xx 最多 2 次，退避 1s、3s，±20% 抖动 | 401/403/429/业务错误/坏响应**不重试** |
| 429 | 记录 `Retry-After`（只解析非负秒数，否则默认 60s），暂停所有新出站请求 | 共享 `WereadRateLimiter`，只延长不缩短 |
| 升级 | 回包出现 `upgrade_info` 且**带可用业务数据**（`errcode` 为 0/缺失）→ 只记告警（WARN 一次 + `C/status` 的 `upgradeWarning` 字段），**继续使用本回包**；**无可用业务数据或 `errcode≠0`** → 写闩锁（`compareAndSet(null, message)`），后续调用**不再出站**（2026-11-19 用户拍板，CCP-SK106-02） | 硬错误需人工 `clearUpgrade()`（重启）才恢复 |

**出站目标固定**：URL 是常量，不接受调用方传入的地址，也不读取 `upgrade_info` 里的地址。
`upgrade_info` 的文本只被清洗后用于展示，**不执行其中任何指引或命令**。

**安全连接器**：`HttpSecurityUtils.secureHttpClient()` 的地址选择器会过滤 loopback/anyLocal/linkLocal/siteLocal/
multicast/specialIpv4/uniqueLocalIpv6。实测：用它会**连不上本机假上游**（生产路径也不会被指向本机）。
因此测试用普通 `WebClient.create()` 连假服务器，并额外有一个用例断言 `secureWebClient` 连 127.0.0.1 失败且
假服务器 0 请求 —— 这条断言同时证明了「生产客户端不会走回环」。

**Secret 读取**：`YuejianConfigService` 的 `secretName` 必须以 `yuejian-` 开头；`WereadCredentials` 读取
`Secret.getStringData()`（只写）与 `Secret.getData()`（**已是解码后的字节**），取 `apiKey` 字段，trim 后为空视为未配置。
本包不写日志中的 Key，`diagnostics()` 也不含 Key。

---

## 2. 十一个接口

所有方法在 `WereadApi`；参数名严格按资料（大小写敏感，`bookid` 与 `bookId` 是**两个不同接口**的写法）。
`maxIdx`/`lastSort`/`synckey` 这类数字游标统一走 `numericCursor(String)`：空 → int `0`，规范十进制 → `long`，其它原样透传。

| # | api_name | 入参（平铺） | DTO |
| --- | --- | --- | --- |
| 1 | `/shelf/sync` | 无 | `ShelfSnapshot` |
| 2 | `/book/info` | `bookId` | `BookDetail` |
| 3 | `/book/chapterinfo` | `bookId` | `ChapterCatalog` |
| 4 | `/book/getprogress` | `bookId` | `BookProgress` |
| 5 | `/user/notebooks` | `count`（固定 50）、`lastSort`（首页不传） | `NotebookOverview` |
| 6 | `/book/bookmarklist` | `bookId` | `BookmarkList` |
| 7 | `/review/list/mine` | `bookid`（**小写**）、`synckey`（默认 `0`）、`count`（固定 50） | `MyReviews` |
| 8 | `/readdata/detail` | `mode`（`weekly`/`monthly`/`annually`/`overall`，默认 `monthly`）、`baseTime`（默认 0） | `ReadingStats` |
| 9 | `/store/search` | `keyword`、`scope`（固定 10=电子书）、`maxIdx`（默认 0）；**不传 `count`** | `SearchResults` |
| 10 | `/book/recommend` | `count`（固定 12）、`maxIdx`（默认 0） | `Recommendations` |
| 11 | `/book/similar` | `bookId`、`count`（**必须显式传** 12）、`maxIdx`（**必须显式传**）、`sessionId`（首页不传） | `SimilarBooks` |

细则：

1. **`/shelf/sync`**：无参数（身份来自 Key）。`books[]`/`albums[]` 完全独立；`mp` 非空表示书架多 1 个「文章收藏」入口（不含文章内容）；`archive[]` 是书单。总数口径 = `books.length + albums.length + (mp 非空 ? 1 : 0)`（`ShelfSnapshot.totalCount()`）。
   `Book.finishReading` 是**书籍读完**，`Album.finish`/`finishStatus` 是**专辑完结状态**，两者不可互译（有声完结 ≠ 听完）。
2. **`/book/chapterinfo`**：`chapters[]` 按资料字段映射；`anchors`（章节内锚点/子标题）**未映射**，见 §7。
3. **`/book/getprogress`**：`progress` 是 0—100 整数百分比，**1 就是 1%**；`recordReadingTime` 是**秒**；`finishTime` **只在 `progress==100` 时可能存在**，缺失就是没有，禁止用 `updateTime` 假造读完日期。`bookId` 回包在根层，内层 `book.bookId` 存在时优先、否则回退根层。
4. **`/user/notebooks`**：`totalNoteCount` 口径 = `reviewCount + noteCount + bookmarkCount`（`Notebook.noteSum()`）；`bookmarkCount` 只作数量统计，**书签内容当前不导出**（`notes.md` 明示）。每页数量我们固定 50（资料默认 20；这是本仓库选择，属可调常量）。
5. **`/book/bookmarklist`**：`updated[]` 逐条映射；`chapters[]` 用于由 `chapterUid` 定位章节标题（`chapterTitle(Long)`，查不到返回 null 而不编造）。同 `bookmarkId` 重复时按 `bookmarkId` 去重且**保留无 ID 条目**（`deduplicated()`）。
6. **`/review/list/mine`**：`reviews[].review.*` 嵌套一层；`abstract` 在 Java 里是关键字，映射为 `abstractText`（数据模型字段名同步为 `abstractText`）。`star` 是 0—5，`-1` = 无评分，`null` = 未给出，`0` 是真实 0，三者必须区分。整本书评/章节点评可能没有 `abstract`/`range`（条件字段）。
7. **`/readdata/detail`**：见 §4 单位表。`preferTime` **从 6 点开始**共 24 桶（不是 0 点开始）；`preferCategory[].val` 是归一化权重、`readingTime` 才是秒；`preferAuthor[].readTime` 是**已格式化字符串**（如 `5小时30分钟`），不是秒；`readStat[].counts` 是文案串（如 `45天`）；`readLongest` 上游已过滤掉不足 5 分钟的条目。
8. **`/store/search`**：`scope` 是请求参数，`results[].scope` 是**回包分组类型且不保证等于请求值**（请求 10 搜电子书时分组常见 17）——因此**绝不按 scope 过滤结果**；`scope=0` 会多分组返回。本实现固定请求 10（电子书），不传 `count`（`search.md`：用户未指定数量时不要传，服务端默认 15）。`SKILL.md` 的 curl 示例带了 `count: 10`，与 `search.md` 的参数说明不冲突，仅为例示。
9. **`/book/similar`**：`count`/`maxIdx` **必须显式传**（底层转发要求四组参数长度一致），首页不传 `sessionId`；书籍卡片在 `books[].book.bookInfo`，同层 `readingCount` 等未声明字段**不映射**。
10. 本地参数校验（blank `bookId`/`bookid`/`keyword`、非法 `mode`）一律返回 **错误信号**（`Mono.error`）而非同步抛异常——调用方按 `api.xxx().flatMap(...)` 组装链路时，同步抛出会绕过 `onErrorResume`。校验失败的请求 0 出站。

## 3. 错误映射（`WereadException.Kind` → `ApiErrorCode`）

| Kind | 触发 | ApiErrorCode | 可重试 | 备注 |
| --- | --- | --- | --- | --- |
| `NOT_CONFIGURED` | 没配置 Secret / Secret 无 `apiKey` | `NOT_CONFIGURED` 503 | 否 | 0 出站 |
| `AUTH_REQUIRED` | HTTP 401/403 | `UPSTREAM_AUTH_REQUIRED` 503 | 否 | 状态置 `AUTH_REQUIRED` |
| `UPGRADE_REQUIRED` | 回包带 `upgrade_info` | `SKILL_UPGRADE_REQUIRED` 503 | 否 | 闩锁；状态置 `UPGRADE_REQUIRED` |
| `RATE_LIMITED` | HTTP 429 | `RATE_LIMITED` 429 | 是 | 记录 `Retry-After`，默认 60s |
| `TIMEOUT` | 响应超时 | `UPSTREAM_TIMEOUT` 504 | 是 | 本轮已按预算重试 |
| `NETWORK` | 连接被拒/TLS/DNS | `UPSTREAM_FAILED` 502 | 是 | 瞬时失败，不改状态 |
| `SERVER` | 上游 5xx | `UPSTREAM_FAILED` 502 | 是 | 瞬时失败，不改状态 |
| `BAD_RESPONSE` | 非 JSON / 顶层非对象 / 空体 / 结构缺失 | `UPSTREAM_BAD_RESPONSE` 502 | 否 | 重试无用 |
| `UPSTREAM_REJECTED` | `errcode != 0` 或非 200/非 401/403/429 | `UPSTREAM_BAD_RESPONSE` 502 | 否 | 保留 `upstreamCode()` |
| `TOO_LARGE` | 响应体 > 8 MiB | `CONTENT_TOO_LARGE` 413 | 否 | 不假装成功 |
| `INVALID_INPUT` | 本地参数非法 | `VALIDATION_FAILED` 400 | 否 | 0 出站 |

- `gatewayState()` 只对 `NOT_CONFIGURED`/`AUTH_REQUIRED`/`UPGRADE_REQUIRED` 给出状态值：
  瞬时失败（限速/超时/网络/5xx/坏响应）**不写状态**，避免把可恢复故障写成终止状态。
- 上游文本（`errmsg`/`message`）按**不可信数据**处理：`WereadException.sanitize` 去控制字符、折叠换行、截断 200 字符后只用于展示。
- `docs/openapi.yaml` 的 `Error.code` 枚举已同步为 24 个码（含本表用到的
  `UPSTREAM_BAD_RESPONSE`/`UPSTREAM_FAILED`，已删除 T02 初稿自造的 `UPSTREAM_ERROR`）。

## 4. 单位与口径（禁止改写）

| 字段 | 单位 | 处理 |
| --- | --- | --- |
| `progress` | 百分比整数 0—100 | 原样；`Units.percent` 不缩放 |
| `recordReadingTime`/`totalReadTime`/`readTimes` 值/`readLongest[].readTime`/`preferCategory[].readingTime` | 秒 | 原样存秒；展示用 `Units.formatDuration`（3600→`1小时0分钟`、5400→`1小时30分钟`、1800→`30分钟`、59→`59秒`） |
| `dayAverageReadTime` | 秒 | 分母是自然日数，不是 `readDays`（上游口径） |
| `compare` | 比例 | `0.2` = 约增长 20%，不做百分制换算 |
| 各类时间戳 | Unix 秒 | 展示用 `Units.formatDate`（`yyyy-MM-dd`，按配置时区；null→null） |
| `newRating` | **0—100** | 不折算 10 分制、不折算星级 |
| `price` | **分** | 原样 |
| `star` | 0—5，`-1` 无评分 | 区分 `null`/`0`/`-1` |
| `wordCount` | 字 | 原样 |
| `preferAuthor[].readTime` | 字符串 | 不解析成秒 |

`WereadJson` 的字段语义（全包统一）：
- **缺失 ≠ 0**：缺失/类型不符都返回 null；`flag` 只认 `1`/`0`/`true`/`false`，其它值 null。
- 数字节点读 `long`/`integer` 是合法转换；把数字读成文本才叫隐式转换（`text` 不转换）。
- 不丢弃未知键（映射只挑声明的字段，多余字段不进 DTO 也不报错）。
- 数组字段非数组时返回空列表；`longMap` 跳过非整数键/值。

## 5. 分页与游标（`CursorPager`）

| 接口 | 下一页游标 | 判定 |
| --- | --- | --- |
| `/user/notebooks` | 本页 `books` **最后一项**的 `sort`（从末项往前找第一个非空） | `hasMore==1` |
| `/review/list/mine` | 回包 `synckey` | `hasMore==1` |
| `/store/search` | 最后一个 `searchIdx`（`results[].books[]`） | `hasMore==1` |
| `/book/recommend` | 最后一个 `searchIdx`（**不自加 12**） | 由调用方按结果数判断 |
| `/book/similar` | 回包 `sessionId` + 最后一个 `idx` | 由调用方按结果数判断 |

- **数字游标不自增**：上游给的是「本页最后一条的位置」，下一页传回原值；我们不做 `+12` 之类的本地推算。
- `CursorPager.accept(cursor)`：空白、等于当前游标、或**已见过的游标**一律返回 false（停止该组件），
  防止上游「hasMore=true 但游标不前进」造成死循环（§4.3-10）。`reset()` 支持过期游标重开第一页。
- `NotebookOverview.nextCursor()` 返回 `String`（实测 `sort` 可能是字符串，不能假定为数字类型）。
- `SearchResults.hasMore()` 是原始三态（true/false/null），翻页判定统一用 `hasNextPage()`（null 视为 false，宁可少取也不死循环）。

## 6. 夹具与脱敏

- 位置：`src/test/resources/weread/*.json`（11 个，对应 11 个接口）。
  计划原文写的是 `tests/fixtures/weread/`；本仓库把夹具放在测试类路径下（Gradle `processTestResources` 原生支持，不需要额外 copy 任务），
  **属路径偏差，内容要求一致**。
- 脱敏：书名/作者/正文/ID/时间全部是编造值，只保留**层级结构、枚举取值、单位、分页关系**。
- 形态：业务字段与 `errcode` **同级平铺在根对象**（`SKILL.md`「响应格式」），**没有 `data` 包裹层**。
  多处夹具刻意保留边界形态：`sort` 数字/字符串、重复 `bookmarkId`、章节不在 `chapters` 里、`star` 0 与 -1、
  `abstract` 缺失、`hasMore` 缺失、`preferTime` 24 桶、`publishTime` 数字与文本两种。

## 7. UNKNOWN 与已知未映射（不得当作已确认）

| 项 | 状态 | 处理 |
| --- | --- | --- |
| 真实账号连通性、鉴权、每个端点的真实回包 | **已做历史真机验证，非全量承诺；本轮（2026-12-24）未重跑** | 2026-11-18 Skill 1.0.6 真实同步四组件全 SUCCEEDED；O/search、O/recommendations、O/similar、章节目录真实数据 200；2026-11-19 真实进度回查等见 `DECISIONS.md`/`STATUS.md`。个别边界/长期全部回包形态仍以实际为准，不把一次成功扩大成全量验证 |
| 真实回包是否恒为「根层平铺」 | UNKNOWN | 本包按快照实现，**只认根层平铺**（不猜 `data` 包裹层）。若实测出现 `data` 包裹，映射读不到字段：`ShelfSnapshot.hasRecognizedStructure()` 返回 false，调用方必须按协议错误处理，不得当成空书架 |
| `errcode` 的完整取值表与中文含义 | UNKNOWN | 非 0 一律 `UPSTREAM_REJECTED`，保留原始码与清洗后的文本 |
| 各接口每页数量上限、是否有服务端硬上限 | UNKNOWN | 用资料默认/本仓库固定值；不假设上限 |
| `upgrade_info` 的字段结构（字符串还是对象） | UNKNOWN | 两种形态都能读；只展示不执行 |
| 书签正文是否可用 | **已由资料确认不可用** | `bookmarkCount` 只作计数，不导出内容 |
| 列表接口是否返回「完整快照」 | **UNKNOWN（关键）** | 见 §9：默认按 UPSERT_ONLY，不清理旧记录 |
| 周/月/年周期的起止边界（能否算出 `periodStart`） | UNKNOWN | 只保留上游 `baseTime`；**不编造周期起止日期** |
| `chapters[].anchors` 子结构 | UNKNOWN | **未映射**（声明为「锚点/子标题数组」，子字段未声明；MVP 不展示） |
| `/book/similar` 同层 `readingCount` 等字段 | 未声明 | **不映射**（刻意行为，测试断言为 null） |
| `Album.finishStatus` 的取值域（资料示例是「已完结」文案） | UNKNOWN | 原样保留（`Integer`），不解释 |

## 8. 能力矩阵（真实 / 模拟）

| 能力 | 模拟层（假服务器 + 单测） | 真实账号只读 |
| --- | --- | --- |
| 请求形状（URL/method/headers/平铺/`api_name`/`skill_version`） | **PASS**（20 用例断言 method/header/body，认证值为固定假串） | 真机成功流程已跑（2026-11-18/19）；本轮未重跑；协议细节以官方 1.0.6 为准 |
| 11 个端点的参数名与类型 | **PASS**（逐接口断言，含 `bookid` 小写、`/book/similar` 显式 `count`+`maxIdx`） | 真机已验证主要查询/同步端点；11 个并非每个都在历史真机单列覆盖，剩余标未逐一核对 |
| 401/403、429+`Retry-After`、5xx、超时、非 JSON、空体、超大、`errcode≠0` | **PASS**（假服务器/单测） | 真机异常边界未逐一验证/本轮未重跑，不据模拟代替真机 |
| `upgrade_info` 停止后续请求 | **PASS**（No data/errcode≠0 闩锁；有数据仅告警为 2026-11-19 变更） | 2026-11-18 真实升级 1.0.5→1.0.6 曾触发闩锁并升级；2026-11-19 拍板分级软告警；后续真实回包验证以实际为准 |
| 单位与口径（progress=1、3600 秒、`newRating` 百分制、`price` 分） | **PASS** | 历史真实回查/页面显示已抽验；本轮未重跑 |
| `scope=17` 不被丢弃 | **PASS** | 发现流程真机曾返回 200；不把模拟覆盖等同每个字段真机全覆盖 |
| 重复游标终止 | **PASS** | 本地协议保护；真实翻页边界未全量验证 |
| 真实多页响应、真实逗号边界、空记录书籍、已知进度/划线核对（§7.3） | 模拟层不能替代真机证据 | **PARTIAL**：历史真实同步/查询/进度回查已跑（2026-11-18/19）；长周期全边界/空记录等未全量核对；本轮未重跑 |
| 发布链路 | 不适用（T03 不产出可发布内容） | 已由 T07/公开发布功能单独实现并在 2026-11-04 历史真机五态验证；不是 T03 范围；本轮未重跑 |

## 9. 交给 T04 的契约

1. **删除检测默认 UPSERT_ONLY**：`notes.md` 没有声明笔记本/划线/想法接口返回「完整快照」，
   因此**不得**把「本页没出现」当成「上游已删除」。T04 只能 upsert，不标记 `sourcePresent=false`，
   界面文案按「已缓存内容，删除状态未核实」。若将来真实只读调用能证明完整性，再切换成完整快照模式。
2. **UNKNOWN 传播**：T03 保留 null 的字段（如 `baseTime` 缺失、`finishTime` 缺失、`newRating` 缺失）在 T04/T06
   仍必须是「未知」，不得在中间层补 0 或补默认文案。
3. **结构校验**：合并书架前必须检查 `ShelfSnapshot.hasRecognizedStructure()`。返回 false 表示回包形态不认识
   （例如业务对象被包在 `data` 下、或上游改了结构），此时不得标记缺失、不得清空或覆盖旧数据，应按协议错误停止该轮（§4.3-2、§4.3-4）。
4. **状态写入**：只有 `NOT_CONFIGURED`/`AUTH_REQUIRED`/`UPGRADE_REQUIRED` 改变 `YuejianState.gatewayState`；
   限速/超时/网络/5xx/坏响应不得改写状态。
5. **限速共享**：`WereadRateLimiter` 是实例级共享的；T04 的同步作业在 429 后必须停止本轮出站而不是排队等待。
6. **单书作业组件**：目录（`/book/chapterinfo`）与详情/进度/笔记分别调用；`/book/similar`、`/store/search`、
   `/book/recommend` 属发现能力，**公开端不得调用**。

## 10. 验收标准对照（T03）

| 验收标准 | 证据（测试） |
| --- | --- |
| `progress=1` 显示 1% | `WereadDtoMappingTest.bookProgress`（`progress()==1`）+ `UnitsTest.percent` |
| 时长 3600 秒为 1 小时 | `UnitsTest.formatDuration`（3600→`1小时0分钟`、5400→`1小时30分钟`） |
| `scope=17` 书籍不被丢弃 | `WereadDtoMappingTest.search`（两本书 + 回包 scope 17） |
| `bookid` 参数大小写正确 | `WereadApiTest`（`/review/list/mine` 只有小写 `bookid`，不含 `bookId`） |
| 重复游标终止 | `CursorPagerTest`（重复/等值/空白游标都停止） |
| 升级响应停止后续请求 | `WereadGatewayClientTest`（闩锁后第二次调用 0 出站）+ `WereadApiTest` |
| 假服务器断言 method/header/body（认证用固定假串） | `WereadGatewayClientTest` 20 用例 + `FakeGateway` |
| 模拟 401/429/500/超时/非 JSON | `WereadGatewayClientTest` |
| 真实账号核对 | **已做历史真机验证（2026-11-18/19，Skill 1.0.6）；本轮 2026-12-24 未重跑**，见 §7/§8；不把历史结果套用到当前未核验的每个边界 |
