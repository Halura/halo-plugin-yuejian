// 发布确认面板（BOOK / ANNOTATION / STATS 共用）。
//
// 为什么抽出来：F01 与 Q17（决策 3A）要求「先预览、用户确认、再提交」，三个发布入口必须是
// **同一套**界面与文案——字段清单来自服务端预览快照，没有逐字改写；任何页面都不得绕过它直接提交。
// 只有点「确认发布」才会写；点「取消」不发任何请求。
//
// DEC-018 白名单语义（保持不变）：确认框只列服务端预览快照里出现的字段（未列出的字段不会公开），
// 并且始终展示固定的撤回提示；这里不新增/删减字段，也不改提交动作。
//
// UI-R2（t2）：按 docs/design/ui-refresh 01/05 重做确认框视觉（卡片 + 逐字段清单 + 右下角二次确认），
// 输入参数、回调时机与 DOM 语义（role="dialog"）保持向后兼容。

import { h, type VNode, type VNodeChild } from "vue";
import type { PublicationPreview } from "../../shared/contract";
import { describePublicSnapshot } from "./publication";

export interface PublishConfirmPanelInput {
  /** 动作名（出现在标题里），例如「发布统计」「发布摘录」「发布本书」。 */
  label: string;
  /** 服务端预览结果：逐字段快照 + 固定 warning + 可能的父书依赖。 */
  preview: PublicationPreview;
  /** 提交进行中（按钮禁用）。 */
  busy: boolean;
  /** 用户点「确认发布」。 */
  onConfirm: () => void;
  /** 用户点「取消」：调用方只需清掉待确认状态，不得发任何请求。 */
  onCancel: () => void;
  /** 额外区域（BOOK 的「同时公开阅读进度」勾选框与说明）；其它类型传 null。 */
  extra?: VNodeChild | null;
}

export function renderPublishConfirmPanel(input: PublishConfirmPanelInput): VNode {
  const fields = describePublicSnapshot(input.preview.snapshot);
  // extra 允许传数组（BOOK 的勾选框 + 说明），这里摊平进 children，保持子节点结构简单
  const extra = Array.isArray(input.extra) ? input.extra : [input.extra];
  return h(
    "section",
    {
      class: "yuejian-confirm-panel",
      role: "dialog",
      "aria-label": `确认发布：${input.label}`,
    },
    [
      h("h3", { class: "yuejian-confirm-panel__title" }, `确认发布：${input.label}`),
      h(
        "p",
        { class: "yuejian-confirm-panel__lead" },
        "以下字段将公开给匿名访客（来自服务端预览，逐字段列出；未列出的字段不会公开）：",
      ),
      h(
        "ul",
        { class: "yuejian-confirm-fields" },
        fields.map((field) =>
          h("li", { key: field.key, class: "yuejian-confirm-field" }, [
            h("strong", { class: "yuejian-confirm-field__label" }, field.label),
            h("span", { class: "yuejian-confirm-field__value" }, field.value),
          ]),
        ),
      ),
      ...extra,
      input.preview.parentBookPublicationId
        ? h(
            "p",
            { class: "yuejian-confirm-panel__dependency" },
            "依赖父书：需先发布本书，本条摘录才可能发布成功（父书已发布才可公开）。",
          )
        : null,
      h("p", { class: "yuejian-notice is-warn", role: "status" }, input.preview.warning),
      h("div", { class: "yuejian-confirm-panel__actions" }, [
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button is-primary",
            disabled: input.busy,
            onClick: () => input.onConfirm(),
          },
          "确认发布",
        ),
        h(
          "button",
          {
            type: "button",
            class: "yuejian-feature__button",
            disabled: input.busy,
            onClick: () => input.onCancel(),
          },
          "取消",
        ),
      ]),
    ],
  );
}
