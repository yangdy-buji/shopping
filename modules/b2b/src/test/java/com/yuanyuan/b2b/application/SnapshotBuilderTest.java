package com.yuanyuan.b2b.application;

import static com.yuanyuan.b2b.application.SnapshotFixtures.bi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.application.SnapshotFixtures.Data;
import com.yuanyuan.b2b.domain.PublishFailure;
import com.yuanyuan.b2b.domain.SnapshotModel;
import com.yuanyuan.product.api.ProductStatus;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class SnapshotBuilderTest {

    private static final Instant NOW = Instant.parse("2026-11-24T15:30:00.987Z");

    @Test
    void sameContentSameHash() {
        Data d = SnapshotFixtures.standard();
        SnapshotBuilder.Built a = build(d);
        Data shuffled = SnapshotFixtures.standard();
        Collections.reverse(shuffled.listings);
        Collections.reverse(shuffled.categories);
        Collections.reverse(shuffled.kb);
        Collections.reverse(shuffled.redirects);
        SnapshotBuilder.Built b =
                SnapshotBuilder.build(shuffled.source(), SnapshotFixtures::mediaKey, NOW.plusSeconds(3600));
        assertThat(b.contentSha256()).isEqualTo(a.contentSha256());
        assertThat(b.model().catalogVersion()).isNotEqualTo(a.model().catalogVersion());
        assertThat(a.model().catalogVersion())
                .isEqualTo("20261124T153000Z-" + a.contentSha256().substring(0, 8));
        assertThat(a.model().generatedAt()).isEqualTo("2026-11-24T15:30:00Z");
        assertThat(a.model().listings())
                .extracting(SnapshotModel.Listing::refNo)
                .containsExactly("R-1", "R-2");
        assertThat(a.model().kb()).extracting(SnapshotModel.Kb::code).containsExactly("faq-1", "terms");

        Data changed = SnapshotFixtures.standard();
        changed.title(1, bi("Pin!", "徽章"));
        assertThat(build(changed).contentSha256()).isNotEqualTo(a.contentSha256());
    }

    @Test
    void onlyPublishedAndEnabledIncluded() {
        Data d = SnapshotFixtures.standard();
        d.listing(10, "R-10", "draft", 1, "DRAFT", List.of(100L));
        d.listing(11, "R-11", "down", 1, "UNPUBLISHED", List.of(100L));
        d.category(2, "disabled", false, true);
        d.listing(12, "R-12", "in-disabled", 2, "PUBLISHED", List.of(100L));
        d.category(3, "incomplete", true, false);
        d.listing(13, "R-13", "in-incomplete", 3, "PUBLISHED", List.of(100L));
        d.status(200, ProductStatus.BLOCKED);
        d.listing(14, "R-14", "has-blocked", 1, "PUBLISHED", List.of(100L, 200L));
        d.listing(15, "R-15", "missing-product", 1, "PUBLISHED", List.of(999L));
        d.listing(16, "R-16", "no-product", 1, "PUBLISHED", List.of());
        d.status(300, ProductStatus.RETIRED);
        d.listing(17, "R-17", "retired", 1, "PUBLISHED", List.of(300L));
        SnapshotModel m = build(d).model();
        assertThat(m.categories()).extracting(SnapshotModel.Category::slug).containsExactly("gifts");
        assertThat(build(d).productIds()).containsExactly(100L, 300L);
        // 停产不下架（设计 §4.1），封禁、查不到产品、没有产品的不上站
        assertThat(m.listings()).extracting(SnapshotModel.Listing::refNo).containsExactly("R-1", "R-17", "R-2");
    }

    @Test
    void emptyCategoriesOrListingsFail() {
        Data none = SnapshotFixtures.standard();
        none.listings.clear();
        assertFailure(none, PublishFailCode.EMPTY_LISTINGS);
        none.categories.clear();
        assertFailure(none, PublishFailCode.EMPTY_CATEGORIES);
    }

    @Test
    void emptyTextsStayEmptyAndNullsNormalized() {
        Data d = SnapshotFixtures.standard();
        SnapshotModel.Listing l = build(d).model().listings().getFirst();
        assertThat(l.terms().moq()).isEqualTo(bi("", ""));
        assertThat(l.terms().moqQty()).isNull();
        String json = SnapshotJson.write(build(d).model());
        assertThat(json).contains("\"moqQty\":null").startsWith("{\"schemaVersion\":1,\"catalogVersion\":\"2026");
    }

    @Test
    void noInternalFieldsInJson() {
        String json = SnapshotJson.write(build(SnapshotFixtures.standard()).model());
        assertThat(json)
                .doesNotContainIgnoringCase("familyId")
                .doesNotContainIgnoringCase("productId")
                .doesNotContainIgnoringCase("operator")
                .doesNotContainIgnoringCase("price")
                .doesNotContainIgnoringCase("status")
                .doesNotContainIgnoringCase("secretExtra")
                // 内部 id、库存键与原始对象 key
                .doesNotContain("7777777")
                .doesNotContain("8888888")
                .doesNotContain("product/2026");
    }

    @Test
    void variantsIngredientsAndDetailImagesGoThroughMediaKeysAndAreOmittedWhenEmpty() {
        Data d = SnapshotFixtures.standard();
        d.cosmetics(0);
        java.util.Set<String> seen = new java.util.HashSet<>();
        SnapshotBuilder.Built b = SnapshotBuilder.build(
                d.source(),
                k -> {
                    seen.add(k);
                    return SnapshotFixtures.mediaKey(k);
                },
                NOW);
        // 款式图与详情长图也经 mediaKey（= 发布时上传到站点桶）
        assertThat(seen).contains("product/2026/12/rose.png", "product/2026/12/detail-1.png");
        String json = SnapshotJson.write(b.model());
        assertThat(SnapshotValidator.problems(json)).isEmpty();
        assertThat(json)
                .contains("\"ingredients\":{\"en\":\"Water, Glycerin\",\"zh\":\"水、甘油\"}")
                .contains("\"code\":\"6974823941190\"")
                .contains(SnapshotFixtures.mediaKey("product/2026/12/detail-1.png"))
                .doesNotContain("productId")
                .doesNotContain("product/2026");
        // 另一条没有：三个字段都不出现（旧站点照常构建）
        String other = SnapshotJson.write(build(SnapshotFixtures.standard()).model());
        assertThat(other)
                .doesNotContain("ingredients")
                .doesNotContain("variants")
                .doesNotContain("detailImages");
    }

    @Test
    void mediaFailurePropagates() {
        assertThatThrownBy(() -> SnapshotBuilder.build(
                        SnapshotFixtures.standard().source(),
                        k -> {
                            throw new PublishFailure(PublishFailCode.MEDIA_UNAVAILABLE, k);
                        },
                        NOW))
                .isInstanceOf(PublishFailure.class);
    }

    private static SnapshotBuilder.Built build(Data d) {
        return SnapshotBuilder.build(d.source(), SnapshotFixtures::mediaKey, NOW);
    }

    private static void assertFailure(Data d, PublishFailCode code) {
        assertThatThrownBy(() -> build(d)).satisfies(e -> {
            assertThat(e).isInstanceOf(PublishFailure.class);
            assertThat(((PublishFailure) e).code()).isEqualTo(code);
        });
    }
}
