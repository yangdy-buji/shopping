package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.domain.RedirectRules.Problem;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 站点重定向的写入规则（b2b-#42）：后台手工写与快照校验共用同一套路径规则。 */
class RedirectRulesTest {

    @Test
    void productPathsAndCategoryPages() {
        assertThat(RedirectRules.productPaths("pin")).containsExactly("/product-pin", "/zh/product-pin");
        assertThat(RedirectRules.categoryPage("/product-pin", "gifts")).isEqualTo("/product-catalog#gifts");
        assertThat(RedirectRules.categoryPage("/zh/product-pin", "gifts")).isEqualTo("/zh/product-catalog#gifts");
        assertThat(RedirectRules.categoryPage("/zh/product-pin", null)).isEqualTo("/zh/product-catalog");
        assertThat(RedirectRules.listingSlug("/product-pin")).contains("pin");
        assertThat(RedirectRules.listingSlug("/zh/product-pin")).contains("pin");
        assertThat(RedirectRules.listingSlug("/product-catalog")).isEmpty();
        assertThat(RedirectRules.listingSlug("/products-pin")).isEmpty();
        assertThat(RedirectRules.listingSlug("/zh/product-")).isEmpty();
    }

    @Test
    void targetIgnoresQueryFragmentAndHtml() {
        assertThat(RedirectRules.target("/product-pin.html?x=1#top")).isEqualTo("/product-pin");
        assertThat(RedirectRules.target("/product-catalog#gifts")).isEqualTo("/product-catalog");
    }

    @Test
    void manualPathsMustBeSitePaths() {
        assertThat(check("/old-pin", "/product-pin")).isEmpty();
        assertThat(check("/old", "/zh/product-catalog#gifts")).isEmpty();
        for (String[] bad : List.of(
                new String[] {"old", "/a"},
                new String[] {"/old", "a"},
                new String[] {"//old", "/a"},
                new String[] {"/old", "//a"},
                new String[] {"/old", "https://example.com/a"},
                new String[] {"/old.html", "/a"},
                new String[] {"/old?x=1", "/a"},
                new String[] {"/old#x", "/a"},
                new String[] {"/o*", "/a"},
                new String[] {"/o:d", "/a"},
                new String[] {"/o d", "/a"},
                new String[] {"/ö", "/a"},
                new String[] {"/old", "/a b"},
                new String[] {"/" + "a".repeat(255), "/a"},
                new String[] {null, "/a"},
                new String[] {"/old", null})) {
            assertThat(check(bad[0], bad[1])).as(bad[0] + " -> " + bad[1]).contains(Problem.INVALID);
        }
    }

    @Test
    void selfChainsAndLoopsAreRejected() {
        assertThat(check("/a", "/a")).contains(Problem.LOOP);
        assertThat(check("/a", "/a.html#x")).contains(Problem.LOOP);
        // 目标本身是一条跳转的来源：链（含 b → a 时的环）
        assertThat(RedirectRules.check("/a", "/b", Set.of("/b"), Set.of(), false))
                .contains(Problem.LOOP);
        // 已有跳转指向这条的来源：也是链
        assertThat(RedirectRules.check("/a", "/c", Set.of("/b"), Set.of("/a"), false))
                .contains(Problem.LOOP);
        assertThat(RedirectRules.check("/a", "/c", Set.of("/b"), Set.of("/d"), false))
                .isEmpty();
    }

    @Test
    void sourcesThatArePagesOfTheSiteAreRejected() {
        for (String page : List.of("/", "/zh", "/zh/", "/product-catalog", "/zh/product-catalog")) {
            assertThat(check(page, "/a")).as(page).contains(Problem.SHADOWS_PAGE);
        }
        assertThat(RedirectRules.check("/product-pin", "/a", Set.of(), Set.of(), true))
                .contains(Problem.SHADOWS_PAGE);
        // 站点旧跳转占用的商品页由站点的静态规则管，快照再写同一来源会被站点拒绝
        assertThat(check("/product-ceramic-mug", "/a")).contains(Problem.SHADOWS_PAGE);
        assertThat(check("/product-pin", "/a")).isEmpty();
    }

    private static Optional<Problem> check(String from, String to) {
        return RedirectRules.check(from, to, Set.of(), Set.of(), false);
    }
}
