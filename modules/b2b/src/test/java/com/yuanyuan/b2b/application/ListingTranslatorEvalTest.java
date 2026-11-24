package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateDraft;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.common.BizException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 翻译技能的评测样例（evals/b2b-listing-translate/*.json，至少 8 条）：模型的各种输出，经输出检查后要么出草稿、要么 B2B_AI_UNAVAILABLE。 */
class ListingTranslatorEvalTest {

    private static final Path DIR = Path.of("src/test/resources/evals/b2b-listing-translate");

    @Test
    void everyCaseBehavesAsExpected() throws IOException {
        List<Path> files;
        try (Stream<Path> s = Files.list(DIR)) {
            files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
        assertThat(files).hasSizeGreaterThanOrEqualTo(8);
        for (Path f : files) {
            JsonNode c = B2bJson.JSON.readTree(Files.readString(f));
            ListingTranslatorTest.FakeAi ai = new ListingTranslatorTest.FakeAi();
            JsonNode out = c.get("output");
            ai.text = out.isString() ? out.asString() : B2bJson.JSON.writeValueAsString(out);
            ListingTranslator translator = new ListingTranslator(ai);
            TranslateListingCommand cmd = new TranslateListingCommand(
                    content(c.get("content"), c.get("from").asString()),
                    c.get("from").asString(),
                    c.get("to").asString(),
                    1L);
            String name = c.get("name").asString();
            if ("ok".equals(c.get("expect").asString())) {
                TranslateDraft draft;
                try {
                    draft = translator.translate(cmd);
                } catch (BizException e) {
                    throw new AssertionError(name + " was rejected but should be accepted", e);
                }
                assertThat(draft.content()).as(name).isNotNull();
                assertThat(draft.numberWarnings())
                        .as(name + " numberWarnings")
                        .containsExactlyElementsOf(names(c, "numberWarnings"));
                assertThat(draft.languageWarnings())
                        .as(name + " languageWarnings")
                        .containsExactlyElementsOf(names(c, "languageWarnings"));
            } else {
                assertThatThrownBy(() -> translator.translate(cmd))
                        .as(name)
                        .isInstanceOfSatisfying(
                                BizException.class, e -> assertThat(e.code()).isEqualTo("B2B_AI_UNAVAILABLE"));
            }
            assertThat(ai.calls).as(name).hasSize(1);
        }
    }

    private static List<String> names(JsonNode c, String key) {
        List<String> r = new ArrayList<>();
        if (c.has(key)) {
            c.get(key).forEach(x -> r.add(x.asString()));
        }
        return r;
    }

    private static ListingContent content(JsonNode c, String from) {
        return new ListingContent(
                text(c, "title", from),
                text(c, "shortText", from),
                text(c, "description", from),
                null,
                list(c, "highlights", from),
                list(c, "tags", from),
                null,
                specs(c, from),
                null,
                null,
                null,
                text(c, "moq", from),
                null,
                null,
                null,
                null);
    }

    private static Bilingual text(JsonNode c, String key, String from) {
        String v = c.has(key) ? c.get(key).asString() : "";
        return "zh".equals(from) ? new Bilingual("", v) : new Bilingual(v, "");
    }

    private static BilingualList list(JsonNode c, String key, String from) {
        List<String> v = new ArrayList<>();
        if (c.has(key)) {
            c.get(key).forEach(x -> v.add(x.asString()));
        }
        return "zh".equals(from) ? new BilingualList(List.of(), v) : new BilingualList(v, List.of());
    }

    private static List<SpecRow> specs(JsonNode c, String from) {
        List<SpecRow> rows = new ArrayList<>();
        if (c.has("specs")) {
            c.get("specs").forEach(r -> {
                Bilingual n = "zh".equals(from)
                        ? new Bilingual("", r.get(0).asString())
                        : new Bilingual(r.get(0).asString(), "");
                Bilingual v = "zh".equals(from)
                        ? new Bilingual("", r.get(1).asString())
                        : new Bilingual(r.get(1).asString(), "");
                rows.add(new SpecRow(n, v));
            });
        }
        return rows;
    }
}
