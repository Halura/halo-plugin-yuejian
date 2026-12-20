package xyz.tuchuan.yuejian.note;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.regex.Pattern;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;

/**
 * 私人笔记 HTML 正文的**唯一净化入口**（F05-3）。
 *
 * <p>谁能调用：保存（{@code NoteRepository.putHtml}）、迁移（{@code fromMarkdown}）、
 * 旧备份导入（{@code BackupService}）。三条路径**必须**都走这里——绕过它就等于绕过白名单，
 * 代码评审时按这个标准看。
 *
 * <p>白名单口径（CCP-F05-01 / DEC-030）：
 * <ul>
 *   <li>标签：只留富文本与 GFM 表格真正需要的那些；允许安全 {@code img}（Q7 已由用户授权放开；
 *       仅 PNG/JPEG 私图或 http/https 外链，见 {@link #isAllowedImageSrc}）</li>
 *   <li>属性：只留 {@code a[href,title]}、表格单元格的 {@code colspan/rowspan/align}、
 *       {@code ol[start,type]}、{@code code[class]}（语言标记）；因此 {@code style}、
 *       所有 {@code on*} 事件属性、{@code id}/{@code class}（除 code）都会被丢弃</li>
 *   <li>链接协议：只允许 {@code http}/{@code https}；{@code javascript:}、{@code data:} 等一律剥离</li>
 *   <li>外链强制补齐 {@code rel="nofollow noopener"}（防目标页拿到 window.opener）</li>
 * </ul>
 *
 * <p>空/全空白输入返回空串：是否必填由调用方按现有校验决定（不新增错误码）。
 */
public final class HtmlSafety {

    private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create());

    /** 与 {@link MarkdownSafety} 同一套 commonmark 配置，迁移时渲染结果才与预览一致。 */
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();

    /**
     * {@code escapeHtml(true)}：Markdown 里夹带的原始 HTML 一律转成文本再交给白名单，
     * 与现行「Markdown 不接受原始 HTML」的口径一致，迁移时也不会把旧文档里的裸标签变成结构。
     */
    private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
        .extensions(EXTENSIONS).escapeHtml(true).sanitizeUrls(true).build();

    /** 本站私有媒体相对路径：必须与后端上传响应、前端保守格式完全一致。 */
    private static final Pattern PRIVATE_MEDIA_SRC = Pattern.compile(
        "^/apis/uc\\.api\\.yuejian\\.tuchuan\\.xyz/v1alpha1/private-notes/e-[0-9a-f]{64}/images/med_[0-9a-f]{32}$");

    private static final Pattern IMAGE_DIMENSION = Pattern.compile("[1-9][0-9]{0,3}");

    private static final int IMAGE_DIMENSION_MAX = 4096;

    private static final Document.OutputSettings OUTPUT =
        new Document.OutputSettings().prettyPrint(false);

    private static final Safelist SAFELIST = buildSafelist();

    private HtmlSafety() {
    }

    /** 净化一段 HTML；不抛异常，恶意内容只会被剥离。 */
    public static String sanitize(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String cleaned = Jsoup.clean(html, "", SAFELIST, OUTPUT);
        // 没有安全 src 的 img 整体移除（不留下空壳图片标签）
        Document document = Jsoup.parseBodyFragment(cleaned);
        document.outputSettings(OUTPUT);
        document.select("img").removeIf(img -> !isAllowedImageSrc(img.attr("src")));
        return document.body().html();
    }

    /**
     * 迁移入口（F05-4 调用）：Markdown → HTML → 同一套白名单。
     *
     * <p>旧 Markdown 迁移/备用渲染仍不保留图片（旧 Markdown 预览 {@link MarkdownSafety} 同样不显示图）；
     * 任何渲染器意外产出的危险节点也在这一步被剥掉。**绝不把未净化的渲染结果写库。**
     * 新编辑器里的图片只存在于 HTML 正文 {@link #sanitize} 路径。
     */
    public static String fromMarkdown(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return "";
        }
        String rendered = RENDERER.render(PARSER.parse(markdown));
        Document parsed = Jsoup.parseBodyFragment(rendered);
        parsed.select("img").remove();
        return sanitize(parsed.body().html());
    }

    /** 图片 src 白名单：安全 http/https 外链，或本站私有媒体精确相对路径；其余一律丢弃。 */
    static boolean isAllowedImageSrc(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.strip();
        if (value.isEmpty() || !value.equals(raw) && raw.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7f) {
                return false;
            }
        }
        if (PRIVATE_MEDIA_SRC.matcher(value).matches()) {
            return true;
        }
        if (value.startsWith("/") || value.startsWith("\\\\")) {
            return false;
        }
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            return scheme != null
                && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && uri.getHost() != null && !uri.getHost().isBlank()
                && uri.getRawUserInfo() == null
                && !value.contains("\\")
                && !value.contains("\"") && !value.contains("<") && !value.contains(">");
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static boolean isAllowedImageDimension(String raw) {
        return raw != null && IMAGE_DIMENSION.matcher(raw).matches()
            && Integer.parseInt(raw) <= IMAGE_DIMENSION_MAX;
    }

    private static final class NoteSafelist extends Safelist {
        @Override
        public boolean isSafeAttribute(String tagName, Element el, Attribute attr) {
            if ("img".equals(tagName)) {
                String key = attr.getKey();
                return switch (key) {
                    case "src" -> isAllowedImageSrc(attr.getValue());
                    case "alt", "title" -> true;
                    case "width", "height" -> isAllowedImageDimension(attr.getValue());
                    default -> false;
                };
            }
            return super.isSafeAttribute(tagName, el, attr);
        }
    }

    private static Safelist buildSafelist() {
        return new NoteSafelist()
            // 块级与行内：commonmark 默认输出 + GFM 表格
            .addTags("p", "br", "hr", "div",
                "h1", "h2", "h3", "h4", "h5", "h6",
                "ul", "ol", "li", "blockquote", "pre", "code",
                "strong", "em", "b", "i", "s", "del", "u", "sup", "sub", "span",
                "a",
                "table", "caption", "colgroup", "col", "thead", "tbody", "tfoot",
                "tr", "th", "td")
            .addAttributes("a", "href", "title")
            .addAttributes("th", "colspan", "rowspan", "align")
            .addAttributes("td", "colspan", "rowspan", "align")
            .addAttributes("ol", "start", "type")
            // commonmark 给代码块加 language-xxx，保留它才能做语法高亮
            .addAttributes("code", "class")
            // 图片：src 由 NoteSafelist 逐值校验（外链 http/https 或本站私有媒体相对路径）
            .addTags("img")
            .addAttributes("img", "src", "alt", "title", "width", "height")
            .addProtocols("a", "href", "http", "https")
            .addEnforcedAttribute("a", "rel", "nofollow noopener")
            // 显式移除：即使将来 jsoup 的 relaxed 默认值变化也不会把图片/样式带进来
            // 防御性移除：即使将来换用更宽松的基础白名单，这些标签也不会回来
            // （属性不需要额外移除——白名单只允许上面显式列出的属性，style / on* / id / class 天然被丢弃）
            .removeTags("script", "style", "iframe", "object", "embed", "form", "input");
    }
}
