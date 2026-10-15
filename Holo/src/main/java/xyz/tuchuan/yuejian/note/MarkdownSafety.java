package xyz.tuchuan.yuejian.note;

import java.util.List;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;

/** 私人 Markdown 的唯一预览入口：成熟解析器 → 严格白名单净化；不输出 img。 */
public final class MarkdownSafety {
    private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
        .extensions(EXTENSIONS).escapeHtml(true).sanitizeUrls(true).build();

    private MarkdownSafety() {
    }

    /** 原始 HTML 节点不属于可保存的 Markdown 语法；代码块中的示例只作为文本。 */
    public static void requireNoHtml(String markdown) {
        Node document = PARSER.parse(markdown == null ? "" : markdown);
        if (hasHtml(document)) {
            throw new IllegalArgumentException("笔记正文包含原始 HTML，仅支持 Markdown 语法");
        }
    }

    public static boolean containsHtml(String markdown) {
        return hasHtml(PARSER.parse(markdown == null ? "" : markdown));
    }

    /** 输出只可用于主人私有预览；禁止原始 HTML、事件属性、危险链接与远程图片。 */
    public static String renderPreview(String markdown) {
        Node document = PARSER.parse(markdown == null ? "" : markdown);
        if (hasHtml(document)) {
            throw new IllegalArgumentException("笔记正文包含原始 HTML，仅支持 Markdown 语法");
        }
        replaceImagesWithText(document);
        Safelist safe = Safelist.relaxed().removeTags("img")
            .removeAttributes("a", "target", "rel")
            .removeProtocols("a", "href", "ftp", "mailto")
            .addProtocols("a", "href", "http", "https");
        return Jsoup.clean(RENDERER.render(document), "", safe,
            new org.jsoup.nodes.Document.OutputSettings().prettyPrint(false));
    }

    private static boolean hasHtml(Node node) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof HtmlInline || child instanceof HtmlBlock || hasHtml(child)) {
                return true;
            }
        }
        return false;
    }

    private static void replaceImagesWithText(Node node) {
        for (Node child = node.getFirstChild(); child != null;) {
            Node next = child.getNext();
            if (child instanceof Image image) {
                StringBuilder alt = new StringBuilder();
                appendText(image, alt);
                // 不把远程地址插进 DOM 属性：仅显示 alt，不发任何外部请求。
                image.insertBefore(new Text("[图片：" + alt + "]"));
                image.unlink();
            } else {
                replaceImagesWithText(child);
            }
            child = next;
        }
    }

    private static void appendText(Node node, StringBuilder text) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text value) {
                text.append(value.getLiteral());
            } else {
                appendText(child, text);
            }
        }
    }
}
