package xyz.tuchuan.yuejian.note;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * F05-3：HTML 白名单净化的唯一入口。
 *
 * <p>【用例来源】XSS 载荷取自 OWASP XSS Filter Evasion Cheat Sheet 的常见条目
 * （script / 事件属性 / javascript: 与 data: 协议 / img onerror / svg 与 math 命名空间），
 * 每条在注释里标注它防的是什么。
 *
 * <p>【不能证明什么】本测试证明"这些载荷进来会被剥掉"，不证明"浏览器渲染后绝对安全"——
 * 后者还需要 F05-5 的导出响应头（`nosniff` + CSP）与 F05-8 的运行态验收一起成立。
 */
@DisplayName("F05-3 HTML 白名单净化")
class HtmlSafetyTest {

    @Test
    @DisplayName("合法富文本不被误杀：标题/列表/表格/代码块/链接都保留")
    void keepsLegitRichText() {
        String html = """
            <h1>标题</h1>
            <h2>二级</h2>
            <p>正文 <strong>粗</strong> <em>斜</em> <code>inline()</code></p>
            <ul><li>一</li><li>二</li></ul>
            <ol start="3"><li>三</li></ol>
            <blockquote><p>引用</p></blockquote>
            <pre><code class="language-java">int a = 1;</code></pre>
            <table><thead><tr><th colspan="2">表头</th></tr></thead>
              <tbody><tr><td>a</td><td>b</td></tr></tbody></table>
            <p><a href="https://example.com/x" title="示例">链接</a></p>
            """;

        String out = HtmlSafety.sanitize(html);

        assertThat(out).contains("<h1>标题</h1>", "<h2>二级</h2>", "<strong>粗</strong>",
            "<em>斜</em>", "<code>inline()</code>", "<li>一</li>", "<li>二</li>",
            "<blockquote>", "<pre><code class=\"language-java\">int a = 1;</code></pre>",
            "<table>", "<th colspan=\"2\">表头</th>", "<td>a</td>",
            "href=\"https://example.com/x\"", "title=\"示例\"");
    }

    @Test
    @DisplayName("外链强制补 rel=\"nofollow noopener\"，且不重复叠加")
    void enforcesRelOnLinks() {
        assertThat(HtmlSafety.sanitize("<a href=\"https://a.example\">x</a>"))
            .contains("rel=\"nofollow noopener\"");
        assertThat(HtmlSafety.sanitize("<a href=\"https://a.example\" rel=\"opener\">x</a>"))
            .contains("rel=\"nofollow noopener\"")
            .doesNotContain("rel=\"opener\"");
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
        // OWASP：最基础的脚本注入
        "<p>ok</p><script>alert(1)</script>",
        // OWASP：事件属性（img onerror 是绕过白名单标签检查的经典手法）
        "<img src=x onerror=alert(1)>",
        // OWASP：onclick 事件属性
        "<p onclick=\"alert(1)\">点我</p>",
        // OWASP：javascript: 协议
        "<a href=\"javascript:alert(1)\">点</a>",
        // OWASP：data: 协议（可承载整页 HTML）
        "<a href=\"data:text/html,<script>alert(1)</script>\">点</a>",
        // OWASP：style 属性（expression() 老 IE / 以及 UI 伪装）
        "<p style=\"background:url(javascript:alert(1))\">样式</p>",
        // OWASP：svg 命名空间内的脚本
        "<svg><script>alert(1)</script></svg>",
        // OWASP：math 命名空间（历史上可绕过部分过滤器）
        "<math><mtext><script>alert(1)</script></mtext></math>",
        // 未知标签一律剥离
        "<marquee>滚动</marquee>",
        // iframe / object / embed 嵌入
        "<iframe src=\"https://evil.example\"></iframe>",
        // form 表单钓鱼
        "<form action=\"https://evil.example\"><input name=\"p\"></form>",
        // 危险图片协议/事件/相对地址仍被拒绝
        "<p>前</p><img src=\"javascript:alert(1)\"><p>后</p>",
        "<img src=\"data:image/png;base64,iVBORw0KGgo=\">",
        "<img src=\"//evil.example/track.png\">",
        "<img src=\"/upload/public.png\">",
        "<img src=\"https://user:pass@evil.example/x.png\">",
    })
    @DisplayName("恶意/不支持的载荷被剥离，输出里不存在可执行内容")
    void stripsDangerousPayloads(String payload) {
        String out = HtmlSafety.sanitize(payload);

        assertThat(out.toLowerCase())
            .describedAs("净化结果不得含脚本/事件/危险协议/危险标签")
            .doesNotContain("<script", "onerror", "onclick", "javascript:", "data:text/html",
                "<iframe", "<object", "<embed", "<form", "<input", "<svg", "<math", "<marquee",
                "<img", "style=");
    }

    @Test
    @DisplayName("安全外链与本站私有图片保留；危险属性被剥，alt/title/尺寸保留")
    void keepsSafeImagesAndStripsUnsafeAttributes() {
        String privateUrl = "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/e-"
            + "a".repeat(64) + "/images/med_" + "b".repeat(32);
        String html = "<p>前</p><img src=\"https://cdn.example/x.png" + "\" alt=\"说明\" title=\"标题\""
            + " width=\"640\" height=\"480\" onerror=\"alert(1)\" style=\"border:1px solid red\" class=\"x\">"
            + "<img src=\"http://cdn.example/y.jpg\"><img src=\"" + privateUrl + "\"><p>后</p>";

        String out = HtmlSafety.sanitize(html);

        assertThat(out).contains("<img src=\"https://cdn.example/x.png\" alt=\"说明\" title=\"标题\" width=\"640\" height=\"480\">",
            "<img src=\"http://cdn.example/y.jpg\">", "<img src=\"" + privateUrl + "\">");
        assertThat(out.toLowerCase()).doesNotContain("onerror", "style=", "class=", "javascript:");
        assertThat(HtmlSafety.sanitize(out)).isEqualTo(out);
    }

    @Test
    @DisplayName("恶意图片（只有危险 src 或伪造宽度）不会留下空壳 img 标签")
    void dropsImagesWithUnsafeSrcOrDimensions() {
        assertThat(HtmlSafety.sanitize("<p>a</p><img src=\"javascript:alert(1)\"><p>b</p>"))
            .isEqualTo("<p>a</p><p>b</p>");
        assertThat(HtmlSafety.sanitize("<img src=\"https://cdn.example/x.png\" width=\"99999\">"))
            .doesNotContain("width");
        String privateUrl = "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/e-"
            + "a".repeat(64) + "/images/med_" + "b".repeat(32);
        assertThat(HtmlSafety.sanitize("<img src=\"" + privateUrl + "?x=1\">")).doesNotContain("<img");
        assertThat(HtmlSafety.sanitize("<img src=\"" + privateUrl.replace("e-", "e-x") + "\">"))
            .doesNotContain("<img");
        assertThat(HtmlSafety.sanitize("<img alt=\"no src\">")).doesNotContain("<img");
    }

    @Test
    @DisplayName("F-3/KL-001：mark 标签及其属性被剥离，文本内容完整保留（不连带丢弃）")
    void stripsMarkTagAndAttributesWhilePreservingContent() {
        // 显式 <mark> 载荷：输入包含 <mark>高亮</mark>，断言 mark 标签被移除、其文本保留
        String simple = "<p>正文含<mark>高亮</mark>重点</p>";
        assertThat(HtmlSafety.sanitize(simple))
            .describedAs("mark 标签应被剥离，文本高亮应保留")
            .isEqualTo("<p>正文含高亮重点</p>");

        // 带属性形态：覆盖 class、style 等属性，断言属性与标签一并被清理，文本内容完整保留
        String withAttrs = "<p>前<mark class=\"x\" style=\"background:yellow\">带属性高亮</mark>后</p>";
        String outWithAttrs = HtmlSafety.sanitize(withAttrs);
        assertThat(outWithAttrs)
            .describedAs("带属性的 mark 标签与属性应被清理，文本保留")
            .isEqualTo("<p>前带属性高亮后</p>")
            .doesNotContain("<mark", "</mark>", "class=", "style=", "background:yellow");

        // 嵌套形态：与合法富文本嵌套时，合法标签保留、mark 剥离
        String nested = "<p><strong><mark>粗体高亮</mark></strong></p>";
        assertThat(HtmlSafety.sanitize(nested))
            .describedAs("嵌套合法标签保留，mark 剥离")
            .isEqualTo("<p><strong>粗体高亮</strong></p>");
    }

    @Test
    @DisplayName("空/全空白输入返回空串（是否必填由调用方决定，不新增错误码）")
    void blankInputBecomesEmpty() {
        assertThat(HtmlSafety.sanitize(null)).isEmpty();
        assertThat(HtmlSafety.sanitize("")).isEmpty();
        assertThat(HtmlSafety.sanitize("   \n\t ")).isEmpty();
    }

    @Test
    @DisplayName("迁移入口：Markdown → HTML → 同一白名单（图片被去掉，表格/代码块保留）")
    void fromMarkdownGoesThroughSameWhitelist() {
        String markdown = """
            # 标题

            - 一
            - 二

            | a | b |
            |---|---|
            | 1 | 2 |

            ```java
            int a = 1;
            ```

            ![图](https://evil.example/track.png)

            [链接](https://example.com) [坏链接](javascript:alert(1))

            原始 HTML 应被转义而不是执行：<script>alert(1)</script>
            """;

        String out = HtmlSafety.fromMarkdown(markdown);

        assertThat(out).contains("<h1>标题</h1>", "<li>一</li>", "<table>", "<th>a</th>",
            "<pre><code class=\"language-java\">", "href=\"https://example.com\"");
        assertThat(out.toLowerCase())
            .describedAs("旧 Markdown 迁移/备用渲染仍不保留图片，脚本也被剥掉")
            .doesNotContain("<img", "<script", "javascript:", "onerror");
        assertThat(out).describedAs("Markdown 里的原始 HTML 被转义成文本")
            .contains("&lt;script&gt;");
    }

    @Test
    @DisplayName("fromMarkdown 与 sanitize 一致：渲染产物再净化是幂等的")
    void sanitizeIsIdempotent() {
        String once = HtmlSafety.fromMarkdown("# 标题\n\n- 项\n\n[链接](https://example.com)");
        assertThat(HtmlSafety.sanitize(once)).isEqualTo(once);
    }
}
