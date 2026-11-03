// 书卡（通用展示组件）。
// 依据 DEVELOPMENT_PLAN.md §6.2「书架」：封面失败不改变卡片高度；本组件只接收调用方传入的
// 展示字段，不请求任何接口、不持有业务状态。封面地址也由调用方给出（B08 负责来源与校验）。
import { defineComponent, h, ref, watch, type PropType } from "vue";

import { displayBookTitle } from "../../shared/format";

import { ProgressBar } from "./progress-bar";

export const BOOK_CARD_CLASS = "yuejian-book-card";

export const BookCard = defineComponent({
  name: "YuejianBookCard",
  props: {
    title: { type: String, required: true },
    author: { type: String, default: "" },
    coverUrl: { type: String, default: "" },
    /** null = 未提供进度；undefined = 不显示进度条。 */
    progressPercent: { type: Number as PropType<number | null | undefined>, default: undefined },
    /** 状态短标签（例如「在读」「想读」）；空字符串表示不展示。 */
    stateLabel: { type: String, default: "" },
    active: { type: Boolean, default: false },
  },
  emits: {
    open: () => true,
  },
  setup(props, { emit }) {
    const coverFailed = ref(false);

    // 换书（title/coverUrl 变化）时重置封面失败标记，避免新书沿用旧失败态。
    watch(
      () => props.coverUrl,
      () => {
        coverFailed.value = false;
      },
    );

    return () =>
      h(
        "article",
        {
          class: [BOOK_CARD_CLASS, { "is-active": props.active }],
        },
        [
          h(
            "button",
            {
              type: "button",
              class: `${BOOK_CARD_CLASS}__button`,
              // BL-04：书名缺失时用占位，不显示空白，也不回退到 entryId。
              "aria-label": `打开《${displayBookTitle(props.title)}》`,
              onClick: () => emit("open"),
            },
            [
              // 固定宽高比容器：图片加载失败时卡片高度不变（§6.2）。
              h(
                "span",
                { class: `${BOOK_CARD_CLASS}__cover` },
                props.coverUrl && !coverFailed.value
                  ? h("img", {
                      class: `${BOOK_CARD_CLASS}__cover-image`,
                      src: props.coverUrl,
                      alt: "",
                      loading: "lazy",
                      decoding: "async",
                      onError: () => {
                        coverFailed.value = true;
                      },
                    })
                  : h(
                      "span",
                      {
                        class: `${BOOK_CARD_CLASS}__cover-fallback`,
                        "aria-hidden": "true",
                      },
                      "书",
                    ),
              ),
              h(
                "span",
                { class: `${BOOK_CARD_CLASS}__meta` },
                [
                  h("span", { class: `${BOOK_CARD_CLASS}__title` }, displayBookTitle(props.title)),
                  props.author
                    ? h("span", { class: `${BOOK_CARD_CLASS}__author` }, props.author)
                    : null,
                  props.stateLabel
                    ? h(
                        "span",
                        { class: `${BOOK_CARD_CLASS}__state` },
                        props.stateLabel,
                      )
                    : null,
                ],
              ),
            ],
          ),
          props.progressPercent !== undefined
            ? h(ProgressBar, {
                percent: props.progressPercent ?? null,
                label: `${displayBookTitle(props.title)} 阅读进度`,
              })
            : null,
        ],
      );
  },
});
