// 自建受限图片节点（不启用宿主 image/figure/upload，不经公开附件库）。
//
// 节点名 yuejianImage 由 ExtensionsKit 的 customExtensions 注入；宿主 image、figure、upload
// 仍然显式禁用。宿主自带 ImageView 会显示「上传到附件库／从附件库选择」并返回公开 permalink，
// 因此不能复用宿主 image 扩展。本节点：
// - 只接受后端 HtmlSafety 同规则的 src（http/https 外链或本站私有媒体路径）；
// - 只保留 src/alt/title/width/height，绝不产出 style、事件属性、class 或附件库地址；
// - 外链只作为引用保存，不会抓取或上传远程图片。
import { Node, mergeAttributes } from "@halo-dev/richtext-editor";
import {
  isAllowedImageSrc,
  isValidImageDimension,
  type PrivateImageAttrs,
} from "./private-note-editor-logic";

function parseDimension(raw: string | null): number | null {
  if (raw === null || !/^[1-9][0-9]{0,3}$/.test(raw)) {
    return null;
  }
  const value = Number(raw);
  return isValidImageDimension(value) ? value : null;
}

/** 从 Tiptap 节点的 HTMLAttributes 只挑出白名单属性；src 不合法时返回 null（不渲染不可信图片）。 */
export function safeImageRenderAttributes(attrs: Record<string, unknown>): Record<string, string> | null {
  if (!isAllowedImageSrc(attrs.src)) {
    return null;
  }
  const out: Record<string, string> = { src: String(attrs.src) };
  if (typeof attrs.alt === "string" && attrs.alt !== "") {
    out.alt = attrs.alt;
  }
  if (typeof attrs.title === "string" && attrs.title !== "") {
    out.title = attrs.title;
  }
  const width = Number(attrs.width);
  if (attrs.width !== null && attrs.width !== undefined && attrs.width !== "" && isValidImageDimension(width)) {
    out.width = String(width);
  }
  const height = Number(attrs.height);
  if (attrs.height !== null && attrs.height !== undefined && attrs.height !== "" && isValidImageDimension(height)) {
    out.height = String(height);
  }
  return out;
}

export function createPrivateImageNode(): unknown {
  return Node.create({
    name: "yuejianImage",
    group: "inline",
    inline: true,
    atom: true,
    selectable: true,
    draggable: true,
    addAttributes() {
      return {
        src: {
          default: null,
          parseHTML: (element: Element) => element.getAttribute("src"),
          renderHTML: (_attrs: Record<string, unknown>) => ({}),
        },
        alt: {
          default: null,
          parseHTML: (element: Element) => element.getAttribute("alt"),
          renderHTML: (_attrs: Record<string, unknown>) => ({}),
        },
        title: {
          default: null,
          parseHTML: (element: Element) => element.getAttribute("title"),
          renderHTML: (_attrs: Record<string, unknown>) => ({}),
        },
        width: {
          default: null,
          parseHTML: (element: Element) => parseDimension(element.getAttribute("width")),
          renderHTML: (_attrs: Record<string, unknown>) => ({}),
        },
        height: {
          default: null,
          parseHTML: (element: Element) => parseDimension(element.getAttribute("height")),
          renderHTML: (_attrs: Record<string, unknown>) => ({}),
        },
      };
    },
    parseHTML() {
      return [
        {
          tag: "img[src]",
          getAttrs: (element: Element): false | null =>
            isAllowedImageSrc(element.getAttribute("src")) ? null : false,
        },
      ];
    },
    renderHTML({ node }: { node: { attrs: PrivateImageAttrs } }) {
      const safe = safeImageRenderAttributes({ ...node.attrs });
      if (!safe) {
        return ["span", {}, ""];
      }
      return ["img", mergeAttributes(safe)];
    },
  });
}
