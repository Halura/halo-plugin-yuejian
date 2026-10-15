# docs/openapi/ — 契约切片目录（M2 机制）

> 配套文件：主干 `docs/openapi.yaml`（唯一契约主干，B02 冻结）、冻结口径 `docs/contract-freeze.md`。

## 1. 用途

`docs/openapi.yaml` 是**最高冲突文件**：多个 Branch 同时改它必然互相覆盖。
因此 BRANCH_PLAN 的 **M2 契约文件切片机制**规定：

- **主干冻结**：`docs/openapi.yaml` 由 B02 冻结，覆盖 31 条真实路由；
- **切片扩展**：后续 Branch 需要新增/修改接口时，**各自写一个切片文件**放在本目录；
- **统一合并**：所有切片由 **B10** 在集成阶段统一合并进主干；
- **禁止**：任何 Branch **直接修改 `docs/openapi.yaml`**（以下情况除外：B02 冻结期，以及 B10 的合并动作本身）。

本目录的切片文件**在 B10 合并前不生效**：任何 Branch 不得假设自己的切片已被主干采纳；跨 Branch 依赖必须在 handoff 里写明「依赖 B10 合并后的主干」。

## 2. 命名规则

| 规则 | 说明 |
|---|---|
| 文件名 | `branch-XX.yaml`，`XX` 为 **两位 Branch 编号**，与 `docs/project/BRANCH_PLAN.md` 的分支号一致 |
| 示例 | `branch-03.yaml`（B03 T07 收尾）、`branch-04.yaml`（B04 技术债）、`branch-08.yaml`（B08 六页面连接） |
| 一个 Branch 一个文件 | 同一 Branch 的所有接口变更都写进自己的那一个切片，不要按端点拆成多个文件 |
| 只读方向 | 切片可以引用主干已有的 `components`（如 `#/components/schemas/Failure`），但**不得修改主干组件定义**；确需改组件时在切片里给出**同名的组件覆盖片段**并在头注释写明，由 B10 决定合并方式 |

## 3. 切片模板骨架

```yaml
# branch-XX.yaml — 阅间契约切片（M2）
# Branch: feat/bXX-<slug>（BXX）
# 基线 commit: <主干冻结时的 commit，例如 72523cd8c1445c5630ebb7e247a30e6d341cfc40>
# 变更理由: <一句话；引用任务编号/用户故事/DECISIONS 编号>
# 依赖: <是否需要其它切片先合并；无则写「无」>
# 合并责任: B10（本文件在合并前不生效）
#
# 必填项（评审时逐项检查）：
#   1) 每个新增/修改的 operation 必须写 summary、description（含实现来源 file:line）、
#      成功与失败的 responses（含错误码 $ref 到 #/components/schemas/Failure）；
#   2) 所有参数都要显式声明（path / query / header / body），并给出必填性；
#   3) 写端点（O/C 组）必须 $ref 门禁：parameters/CsrfToken + parameters/Origin，
#      并按需 $ref headers/NoStore；
#   4) 新 schema 放在本文件的 components/schemas 下，命名与主干风格一致（Ok*View / *Request / *Item）。

paths:
  /apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/example:
    post:
      tags: [主人接口（O）]
      summary: <一句话>
      description: |
        <行为、门禁、状态码分支>
        推导来源：endpoint/ExampleEndpoint.java:42、service/ExampleService.java:88
      parameters:
        - $ref: '#/components/parameters/CsrfToken'
        - $ref: '#/components/parameters/Origin'
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/ExampleRequest'
      responses:
        '201':
          description: 创建成功
          headers:
            Cache-Control: {schema: {type: string}}
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/OkExample'
        '400':
          description: 参数校验失败
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/Failure'

components:
  schemas:
    ExampleRequest:
      type: object
      required: [name]
      properties:
        name: {type: string}
```

> 说明：`Failure`、`Meta`、`CsrfToken`、`Origin`、`NoStore` 等复用组件定义在主干，切片只需 `$ref`。

## 4. 与主干的关系

1. **格式一致**：切片是 OpenAPI 3.1.0 片段，语法与主干相同（`ruby -ryaml` 可解析是底线，合并前请自测）。
2. **不重复定义**：主干已有的 path 不要在新切片里整段复制；只写需要新增或变更的部分，变更处用头注释说明「原 vs 新」。
3. **引用单向**：切片 → 主干 的 `$ref` 允许；主干 → 切片 的引用**不允许**（主干必须自洽）。
4. **合并由 B10 执行**：B10 负责路径去重、`$ref` 可解析、计数更新（`paths/operations/schemas`），并同步更新 `docs/contract-freeze.md` 的清单与计数。

## 5. 合并检查清单（B10 用）

- [ ] 切片可被 `ruby -ryaml` 解析；
- [ ] 与主干**无同 path + 同 method 冲突**（有冲突时按 CCP 流程裁决，不是静默覆盖）；
- [ ] 新增 `$ref` 全部可解析（主干 + 已合并切片合计）；
- [ ] 写端点的 CSRF/Origin 门禁齐备；
- [ ] 错误响应使用既有错误码（`#/components/schemas/Failure` 的 `code` 枚举），不新增码；确需新码先提 CCP；
- [ ] 合并后 `docs/openapi.yaml` 的 `paths/operations/schemas` 计数与 `docs/contract-freeze.md` 一致；
- [ ] 公开组（P）若新增字段，必须在 CCP 中说明访客可见性影响。

## 6. 当前目录内容

| 文件 | 状态 |
|---|---|
| `README.md` | 本说明（B02 建立，B10 更新） |
| `branch-03.yaml` | B03 T07 公开发布与撤回契约切片（6 条路径，已在 B10 并入主干） |
| `branch-07.yaml` | B07 T10 备份与生命周期契约切片（3 条路径，已在 B10 并入主干） |

> B10 集成说明：`branch-03.yaml`（6 路径/7 操作/3 schema）与 `branch-07.yaml`（3 路径/3 操作/14 schema）已在 B10 主干集成阶段正式合并入 `docs/openapi.yaml`，并同步补全了 B08 控制台凭据代建端点（`POST C/credential-secret`）。合并后主干覆盖 31 条 path、36 条 operation（35 条真实路由 + 1 条占位）、58 个 schema。切片文件保留在档作为 M2 审计追踪。
