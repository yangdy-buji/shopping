package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 与 buyer-web 的 policy-cms.test.tsx 同一组用例（变更 iteration-5 #521）。 */
class PolicyTemplateValidatorTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<script>alert(1)</script>",
                "<iframe src=\"https://x.example\"></iframe>",
                "<p onclick=\"alert(1)\">x</p>",
                "<p style=\"color:red\">x</p>",
                "<a href=\"javascript:alert(1)\">x</a>",
                "<a href=\"JaVaScRiPt:alert(1)\">x</a>",
                "<a href=\"//evil.example\">x</a>",
                "<a href=\"data:text/html,x\">x</a>",
                "<a>no href</a>",
                "<p>{{F.nope}}</p>",
                "<p>{{F.constructor}}</p>",
                "<p>{{legal.secret}}</p>",
                "<p>{{constructor.constructor}}</p>",
                "<p>${jndi:ldap://x}&#123;</p>",
                "<p>x",
                "<p>x</div>",
                "</p>",
                "<a href='/x'>x</a>",
                "<!-- x --><p>x</p>",
                "<p>&#123;</p>",
                "<p>&bad</p>",
                "<contact-email subject=\"a\">x</contact-email>",
                "<p href=\"/x\">x</p>",
                "<p subject=\"x\">x</p>",
                "<div tabindex=\"5\">x</div>",
                "<p id=\"a\" id=\"b\">x</p>"
            })
    void rejects(String body) {
        assertThat(PolicyTemplateValidator.isValid(body)).as(body).isFalse();
    }

    @Test
    void rejectsNullAndTooDeep() {
        assertThat(PolicyTemplateValidator.isValid(null)).isFalse();
        assertThat(PolicyTemplateValidator.isValid("<div>".repeat(33) + "</div>".repeat(33)))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<p>Plain &amp; simple &#x27;text&#x27;</p>",
                "<p>{{legal.entityName}} {{F.returnWindowDays}} days</p>",
                "<a class=\"x\" href=\"/orders\">orders</a>",
                "<a href=\"https://example.com/a?b=1&amp;c=2\">x</a>",
                "<a href=\"mailto:someone@example.com\">x</a>",
                "<a href=\"#top\">x</a>",
                "<p>Email <contact-email subject=\"Hi &amp; bye\"></contact-email></p>",
                "<mailing-address></mailing-address>",
                "<div role=\"region\" aria-label=\"t\" tabindex=\"0\"><table><caption>c</caption></table></div>"
            })
    void accepts(String body) {
        assertThat(PolicyTemplateValidator.isValid(body)).as(body).isTrue();
    }

    /** 迁移脚本里的 7 页都能再次发布（否则运营一改就发不出去）。 */
    @Test
    void seededPagesAreValid() throws IOException {
        Path dir = Path.of("../../db/migration");
        Path file;
        try (var files = Files.list(dir)) {
            file = files.filter(f -> f.getFileName().toString().endsWith("__search__policy_pages.sql"))
                    .findFirst()
                    .orElseThrow();
        }
        Matcher m = Pattern.compile("\\n   '([^']*+(?:''[^']*+)*+)',\\n   'Migrated")
                .matcher(Files.readString(file));
        List<String> bodies =
                m.results().map(r -> r.group(1).replace("''", "'")).toList();
        assertThat(bodies).hasSize(7);
        assertThat(bodies)
                .allSatisfy(b -> assertThat(PolicyTemplateValidator.isValid(b)).isTrue());
    }
}
