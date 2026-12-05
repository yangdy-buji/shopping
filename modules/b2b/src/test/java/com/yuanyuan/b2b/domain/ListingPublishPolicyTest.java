package com.yuanyuan.b2b.domain;

import static com.yuanyuan.b2b.domain.ListingPublishPolicy.BLOCKED_TERM;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.CATEGORY;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.DESCRIPTION;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.IMAGE;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.IMAGE_ALT;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.NO_PRODUCT;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.PRODUCT_BLOCKED;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.PRODUCT_NOT_ACTIVE;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.SHORT;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.SPECS;
import static com.yuanyuan.b2b.domain.ListingPublishPolicy.TITLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingPublishCheck;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.product.api.ProductStatus;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 发布判定：完整内容可发布；每缺一项给出对应原因 key（设计 22-B2B 贸易站 §4.1）。 */
class ListingPublishPolicyTest {

    static final Bilingual TITLE_OK = bi("Enamel pin set", "珐琅徽章套装");
    static final Bilingual SHORT_OK = bi("Playful pins.", "俏皮徽章。");
    static final Bilingual DESC_OK = bi("Hard enamel pins.", "硬珐琅胸针。");
    static final List<SpecRow> SPECS_OK = List.of(new SpecRow(bi("Material", "材质"), bi("Iron", "铁")));
    static final List<MediaItem> MEDIA_OK = List.of(new MediaItem("product/2026/11/1.jpg", bi("Pin set", "徽章套装")));
    static final List<ProductStatus> ACTIVE = List.of(ProductStatus.ACTIVE);

    static Bilingual bi(String en, String zh) {
        return new Bilingual(en, zh);
    }

    static ListingContent content(Bilingual title, Bilingual shortText, Bilingual desc, List<SpecRow> specs) {
        return new ListingContent(
                title, shortText, desc, null, null, null, null, specs, null, null, null, null, null, null, null, null);
    }

    static ListingContent full() {
        return content(TITLE_OK, SHORT_OK, DESC_OK, SPECS_OK);
    }

    static ListingPublishCheck check(
            ListingContent c, List<MediaItem> media, boolean enabled, List<ProductStatus> products, List<String> hits) {
        return ListingPublishPolicy.check(new ListingPublishPolicy.Facts(c, media, enabled, products, hits));
    }

    static List<String> reasons(ListingContent c) {
        return check(c, MEDIA_OK, true, ACTIVE, List.of()).reasonKeys();
    }

    static List<String> reasonsOfMedia(List<MediaItem> media) {
        return check(full(), media, true, ACTIVE, List.of()).reasonKeys();
    }

    static List<String> reasonsOfProducts(List<ProductStatus> products) {
        return check(full(), MEDIA_OK, true, products, List.of()).reasonKeys();
    }

    @Test
    void completeContentIsPublishable() {
        ListingPublishCheck c = check(full(), MEDIA_OK, true, ACTIVE, List.of());
        assertThat(c.ok()).isTrue();
        assertThat(c.reasonKeys()).isEmpty();
    }

    @Test
    void textsNeedBothLanguages() {
        assertThat(reasons(content(bi("Only English", " "), SHORT_OK, DESC_OK, SPECS_OK)))
                .containsExactly(TITLE);
        assertThat(reasons(content(TITLE_OK, null, DESC_OK, SPECS_OK))).containsExactly(SHORT);
        assertThat(reasons(content(TITLE_OK, SHORT_OK, bi("", "只有中文"), SPECS_OK)))
                .containsExactly(DESCRIPTION);
    }

    @Test
    void specsNeedAtLeastOneCompleteRow() {
        assertThat(reasons(content(TITLE_OK, SHORT_OK, DESC_OK, List.of()))).containsExactly(SPECS);
        assertThat(reasons(content(
                        TITLE_OK,
                        SHORT_OK,
                        DESC_OK,
                        List.of(SPECS_OK.getFirst(), new SpecRow(bi("Size", ""), bi("5 cm", "5 厘米"))))))
                .containsExactly(SPECS);
        assertThat(reasons(
                        content(TITLE_OK, SHORT_OK, DESC_OK, List.of(new SpecRow(bi("Size", "尺寸"), bi("5 cm", ""))))))
                .containsExactly(SPECS);
        // 全空的行不算一行，也不拦
        assertThat(reasons(content(
                        TITLE_OK, SHORT_OK, DESC_OK, List.of(SPECS_OK.getFirst(), new SpecRow(null, bi(" ", ""))))))
                .isEmpty();
    }

    @Test
    void imagesOneToEightWithAltInBothLanguages() {
        assertThat(reasonsOfMedia(List.of())).containsExactly(IMAGE);
        assertThat(reasonsOfMedia(null)).containsExactly(IMAGE);
        assertThat(reasonsOfMedia(Collections.nCopies(8, MEDIA_OK.getFirst()))).isEmpty();
        assertThat(reasonsOfMedia(Collections.nCopies(9, MEDIA_OK.getFirst()))).containsExactly(IMAGE);
        assertThat(reasonsOfMedia(List.of(MEDIA_OK.getFirst(), new MediaItem("product/2.jpg", bi("x", "")))))
                .containsExactly(IMAGE_ALT);
        assertThat(reasonsOfMedia(List.of(new MediaItem("product/2.gif", bi("x", "甲")))))
                .containsExactly(IMAGE);
    }

    @Test
    void categoryMustBeReady() {
        assertThat(check(full(), MEDIA_OK, false, ACTIVE, List.of()).reasonKeys())
                .containsExactly(CATEGORY);
    }

    @Test
    void productReasons() {
        assertThat(reasonsOfProducts(List.of())).containsExactly(NO_PRODUCT);
        assertThat(reasonsOfProducts(null)).containsExactly(NO_PRODUCT);
        assertThat(reasonsOfProducts(List.of(ProductStatus.ACTIVE, ProductStatus.BLOCKED)))
                .containsExactly(PRODUCT_BLOCKED);
        assertThat(reasonsOfProducts(List.of(ProductStatus.BLOCKED)))
                .containsExactly(PRODUCT_BLOCKED, PRODUCT_NOT_ACTIVE);
        assertThat(reasonsOfProducts(List.of(ProductStatus.RETIRED, ProductStatus.DRAFT)))
                .containsExactly(PRODUCT_NOT_ACTIVE);
        assertThat(reasonsOfProducts(List.of(ProductStatus.RETIRED, ProductStatus.ACTIVE)))
                .isEmpty();
    }

    /** 关联的产品查不到（null）：不能发布。 */
    @Test
    void unknownProductIsNotPublishable() {
        assertThat(reasonsOfProducts(java.util.Arrays.asList(ProductStatus.ACTIVE, null)))
                .containsExactly(NO_PRODUCT);
    }

    @Test
    void contentGuardHitsAddOneReasonAfterBlockedTerms() {
        ListingPublishCheck c = ListingPublishPolicy.check(new ListingPublishPolicy.Facts(
                full(), MEDIA_OK, true, ACTIVE, List.of(), List.of("ORIGIN_CLAIM", "FAKE_URGENCY")));
        assertThat(c.ok()).isFalse();
        assertThat(c.reasonKeys()).containsExactly(ListingPublishPolicy.CONTENT_GUARD);
        // 老的五参构造：没有内容红线命中
        assertThat(check(full(), MEDIA_OK, true, ACTIVE, List.of()).ok()).isTrue();
    }

    @Test
    void blockedTermHits() {
        assertThat(check(full(), MEDIA_OK, true, ACTIVE, List.of("supplier")).reasonKeys())
                .containsExactly(BLOCKED_TERM);
    }

    @Test
    void everythingMissingListsEveryReason() {
        ListingPublishCheck c = check(ListingContent.empty(), List.of(), false, List.of(), List.of("货源"));
        assertThat(c.ok()).isFalse();
        assertThat(c.reasonKeys())
                .containsExactly(TITLE, DESCRIPTION, SHORT, CATEGORY, IMAGE, SPECS, NO_PRODUCT, BLOCKED_TERM);
        assertThat(c.reasonKeys()).allMatch(k -> k.startsWith("B2B_LISTING_NOT_PUBLISHABLE."));
    }

    @Test
    void textsCoverBothLanguagesOfEveryField() {
        ListingContent c = new ListingContent(
                bi("t1", "t2"),
                bi("s1", "s2"),
                bi("d1", "d2"),
                bi("b1", "b2"),
                new BilingualList(List.of("h1"), List.of("h2")),
                new BilingualList(List.of("g1"), List.of("g2")),
                bi("u1", "u2"),
                List.of(new SpecRow(bi("n1", "n2"), bi("v1", "v2"))),
                bi("c1", "c2"),
                new BilingualList(List.of("o1"), List.of("o2")),
                new BilingualList(List.of("p1"), List.of("p2")),
                bi("m1", "m2"),
                bi("a1", "a2"),
                bi("l1", "l2"),
                bi("f1", "f2"),
                100);
        assertThat(ListingPublishPolicy.texts(c, List.of(new MediaItem("product/1.jpg", bi("i1", "i2")))))
                .containsExactlyInAnyOrder(
                        "t1", "t2", "s1", "s2", "d1", "d2", "b1", "b2", "h1", "h2", "g1", "g2", "u1", "u2", "n1", "n2",
                        "v1", "v2", "c1", "c2", "o1", "o2", "p1", "p2", "m1", "m2", "a1", "a2", "l1", "l2", "f1", "f2",
                        "i1", "i2");
    }

    /** b2b-#44：成分、款式名、详情图替代文本也过违禁词。 */
    @Test
    void textsCoverIngredientsVariantsAndDetailImages() {
        ListingContent c =
                full().withVariants(List.of(new com.yuanyuan.b2b.api.VariantItem(1L, bi("x1", "x2"), "", "")));
        ListingContent withExtras = new ListingContent(
                c.title(),
                c.shortText(),
                c.description(),
                c.badge(),
                c.highlights(),
                c.tags(),
                c.useCases(),
                c.specs(),
                c.customization(),
                c.customOptions(),
                c.packaging(),
                c.moq(),
                c.sample(),
                c.leadTime(),
                c.documents(),
                c.moqQty(),
                bi("r1", "r2"),
                c.variants(),
                List.of(new MediaItem("product/2.jpg", bi("e1", "e2"))));
        assertThat(ListingPublishPolicy.texts(withExtras, List.of())).contains("r1", "r2", "x1", "x2", "e1", "e2");
    }

    /** 站点旧跳转占用的链接名：发出去也打不开，还会让整站快照不合格。 */
    @Test
    void slugTakenByALegacyRedirectIsNotPublishable() {
        ListingPublishCheck c = ListingPublishPolicy.check(
                new ListingPublishPolicy.Facts(full(), MEDIA_OK, true, ACTIVE, List.of(), List.of(), "ceramic-mug"));
        assertThat(c.reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.slugReserved");
        assertThat(ListingPublishPolicy.check(new ListingPublishPolicy.Facts(
                                full(), MEDIA_OK, true, ACTIVE, List.of(), List.of(), "enamel-pin-set"))
                        .ok())
                .isTrue();
    }
}
