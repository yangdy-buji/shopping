package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.SpecRow;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** b2b_listing.content 的读写：缺字段、null、多出的字段都能读；写出再读回不变。 */
class ListingContentJsonTest {

    @Test
    void missingFieldsAndNullsBecomeEmpty() {
        assertThat(B2bJson.readContent(null)).isEqualTo(ListingContent.empty());
        assertThat(B2bJson.readContent("{}")).isEqualTo(ListingContent.empty());
        ListingContent c = B2bJson.readContent("""
                {"title":{"en":"A"},"badge":null,"highlights":{"en":["x",null," "]},"specs":[null,{"name":{"en":"Size"}},{}]}
                """);
        assertThat(c.title()).isEqualTo(new Bilingual("A", ""));
        assertThat(c.badge()).isEqualTo(new Bilingual("", ""));
        assertThat(c.highlights()).isEqualTo(new BilingualList(List.of("x"), List.of()));
        assertThat(c.specs()).containsExactly(new SpecRow(new Bilingual("Size", ""), new Bilingual("", "")));
        assertThat(c.moqQty()).isNull();
    }

    @Test
    void unknownFieldsAreIgnored() {
        ListingContent c = B2bJson.readContent(
                "{\"title\":{\"en\":\"A\",\"zh\":\"甲\",\"fr\":\"x\"},\"futureField\":{\"a\":1},\"moqQty\":50}");
        assertThat(c.title()).isEqualTo(new Bilingual("A", "甲"));
        assertThat(c.moqQty()).isEqualTo(50);
    }

    @Test
    void roundTrip() {
        ListingContent c = new ListingContent(
                new Bilingual(" T ", "标题"),
                null,
                null,
                null,
                new BilingualList(Arrays.asList("a", null, ""), List.of("甲")),
                null,
                null,
                List.of(new SpecRow(new Bilingual("n", "名"), new Bilingual("v", "值"))),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                10);
        assertThat(c.title().en()).isEqualTo("T");
        assertThat(B2bJson.readContent(B2bJson.write(c))).isEqualTo(c);
        assertThat(B2bJson.write(c)).doesNotContain("\"blank\"").doesNotContain("\"complete\"");
    }
}
