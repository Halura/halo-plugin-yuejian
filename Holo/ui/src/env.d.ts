/// <reference types="vite/client" />

declare module "*.vue" {
  import type { DefineComponent } from "vue";

  const component: DefineComponent<Record<string, never>, Record<string, never>, unknown>;
  export default component;
}

declare module "@halo-dev/richtext-editor" {
  import type { Component, ShallowRef } from "vue";

  export const RichTextEditor: Component<{
    editor?: unknown;
    contentStyles?: Record<string, unknown>;
    locale?: string;
  }>;
  export const useEditor: (options?: unknown) => ShallowRef<unknown>;
  export const ExtensionsKit: {
    configure: (options?: unknown) => unknown;
  };
  export const VueEditor: unknown;
  export const Editor: unknown;
  /** 自定义 Tiptap 扩展工厂（用于自建受限图片节点 yuejianImage）。 */
  export const Node: {
    create: (options: Record<string, unknown>) => unknown;
  };
  export const mergeAttributes: (...attrs: Record<string, unknown>[]) => Record<string, unknown>;
}
