package xyz.tuchuan.yuejian.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MarkdownSafetyTest {
    @Test
    void refusesRawHtmlButAllowsEscapedCodeExample() {
        for (String raw : new String[] {"<script>alert(1)</script>",
            "<img src=x onerror=alert(1)>", "<!-- comment -->", "<b>raw</b>"}) {
            assertThat(MarkdownSafety.containsHtml(raw)).isTrue();
            assertThatThrownBy(() -> MarkdownSafety.requireNoHtml(raw))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(MarkdownSafety.renderPreview("```html\n<script>sample</script>\n```"))
            .contains("&lt;script&gt;sample&lt;/script&gt;").doesNotContain("<script>");
    }

    @Test
    void supportsMarkdownTablesLinksAndUnicodeButNeverImagesOrDangerousProtocols() {
        String rendered = MarkdownSafety.renderPreview("# 星球 🎉\n\n|甲|乙|\n|-|-|\n|1|2|\n\n"
            + "[安全](https://example.com/a) [危险](javascript:alert%281%29) "
            + "![远程像素](https://evil.example/track.png)");
        assertThat(rendered).contains("<h1>星球 🎉</h1>", "<table>",
            "href=\"https://example.com/a\"", "[图片：远程像素]");
        assertThat(rendered).doesNotContain("<img", "evil.example", "href=\"javascript:", "<script");
    }

    @Test
    void entityAndEncodedUrlCannotBecomeExecutableMarkup() {
        String rendered = MarkdownSafety.renderPreview("&#60;img src=x onerror=alert(1)&#62; "
            + "[x](data:text/html;base64,PHNjcmlwdD4=) "
            + "[y](JaVaScRiPt:alert%281%29)");
        assertThat(rendered).doesNotContain("<img", "href=\"data:", "href=\"javascript:",
            "href=\"JaVaScRiPt:");
    }
}
