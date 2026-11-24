package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.domain.SnapshotModel.Category;
import com.yuanyuan.b2b.domain.SnapshotModel.Image;
import com.yuanyuan.b2b.domain.SnapshotModel.Kb;
import com.yuanyuan.b2b.domain.SnapshotModel.Listing;
import com.yuanyuan.b2b.domain.SnapshotModel.Redirect;
import com.yuanyuan.b2b.domain.SnapshotModel.Terms;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 站点构建会拒绝的语义问题，平台能查的在上传前查掉（voyageseek 仓库 src/lib/snapshot.ts validateSnapshot）。 */
class SnapshotRulesTest {

    @Test
    void validSnapshotHasNoProblems() {
        assertThat(SnapshotRules.problems(model(List.of(
                        new Redirect("/old-pin", "/product-pin"), new Redirect("/ext", "https://example.com/a")))))
                .isEmpty();
    }

    @Test
    void duplicatesAndReferences() {
        SnapshotModel m = new SnapshotModel(
                1,
                "v",
                "t",
                List.of(category("gifts"), category("gifts")),
                List.of(listing("R1", "pin", "gifts"), listing("R1", "pin", "nope"), listing("R2", "catalog", "gifts")),
                List.of(kb("faq"), kb("faq")),
                List.of(new Redirect("/a", "/b"), new Redirect("/a", "/c")));
        assertThat(String.join("; ", SnapshotRules.problems(m)))
                .contains("duplicate category slug gifts")
                .contains("duplicate listing slug pin")
                .contains("duplicate listing refNo R1")
                .contains("duplicate kb code faq")
                .contains("duplicate redirect source /a")
                .contains("unknown category nope")
                .contains("listing slug catalog is reserved");
    }

    /** 站点旧跳转占用的商品页：站点构建会拒绝（且页面永远打不开）。 */
    @Test
    void slugsTakenByLegacyRedirectsAreRejected() {
        SnapshotModel m = new SnapshotModel(
                1,
                "v",
                "t",
                List.of(category("gifts")),
                List.of(listing("R1", "pin", "gifts"), listing("R2", "ceramic-mug", "gifts")),
                List.of(),
                List.of());
        assertThat(SnapshotRules.problems(m))
                .containsExactly("listing slug ceramic-mug is taken by a legacy redirect of the site");
    }

    @Test
    void badRedirects() {
        for (Redirect bad : List.of(
                new Redirect("/*", "/"),
                new Redirect("/zh/:p", "/"),
                new Redirect("/a", "/b/*"),
                new Redirect("/a", "//evil.example/"),
                new Redirect("//a", "/b"),
                new Redirect("/a//b", "/b"),
                new Redirect("/a.html", "/b"),
                new Redirect("/a\n", "/b"),
                new Redirect("a", "/b"),
                new Redirect("/a", "/a"),
                new Redirect("/a", "/a#x"),
                new Redirect("/a", "/a.html"),
                new Redirect("/product-pin", "/product-catalog"),
                new Redirect("/zh/product-pin", "/product-catalog"),
                new Redirect("/product-catalog", "/about"),
                new Redirect("/", "/about"),
                new Redirect("/zh", "/about"),
                new Redirect("/a", "http://example.com/"))) {
            assertThat(SnapshotRules.problems(model(List.of(bad))))
                    .as(bad.toString())
                    .isNotEmpty();
        }
        assertThat(SnapshotRules.problems(
                        model(List.of(new Redirect("/a", "/b?x=1"), new Redirect("/b", "/product-pin")))))
                .as("chain")
                .isNotEmpty();
        List<Redirect> many = new ArrayList<>();
        for (int i = 0; i <= SnapshotRules.MAX_REDIRECTS; i++) {
            many.add(new Redirect("/r" + i, "/product-pin"));
        }
        assertThat(SnapshotRules.problems(model(many))).hasSize(1);
    }

    static SnapshotModel model(List<Redirect> redirects) {
        return new SnapshotModel(
                1,
                "20261124T153000Z-ab12cd34",
                "2026-11-24T15:30:00Z",
                List.of(category("gifts")),
                List.of(listing("R1", "pin", "gifts")),
                List.of(kb("faq")),
                redirects);
    }

    static Bilingual b(String s) {
        return new Bilingual(s, s);
    }

    static Image image() {
        return new Image("media/" + "a".repeat(64) + ".webp", b("alt"));
    }

    static Category category(String slug) {
        return new Category(slug, 1, b("Gifts"), b("Intro"), image());
    }

    static Listing listing(String ref, String slug, String category) {
        return new Listing(
                ref,
                slug,
                category,
                1,
                b("Pin"),
                b("s"),
                b("d"),
                b(""),
                BilingualList.EMPTY,
                BilingualList.EMPTY,
                b(""),
                List.of(),
                b(""),
                BilingualList.EMPTY,
                BilingualList.EMPTY,
                new Terms(b(""), b(""), b(""), b(""), null),
                List.of(image()));
    }

    static Kb kb(String code) {
        return new Kb(code, "FAQ", 1, b("t"), b("b"));
    }
}
