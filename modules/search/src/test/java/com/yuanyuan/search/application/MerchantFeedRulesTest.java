package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.search.application.MerchantFeedRules.Decision;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForFeed;
import com.yuanyuan.search.domain.MerchantFeedValidator;
import com.yuanyuan.search.domain.MerchantFeedXml;
import com.yuanyuan.search.domain.MerchantFeedXml.Availability;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 商品 feed 条目判定（平台 SPI 计划 K4）：可售状态、排除、无标识申报（评审页 A11）、链接 UTM。 */
class MerchantFeedRulesTest {

    static final String BASE = "https://www.example.test";

    static OfferForFeed offer(long id, String gtin, String brand, String mpn) {
        return new OfferForFeed(
                id,
                10,
                9,
                "polarix-polar-breeze",
                "ON_SHELF",
                "ACTIVE",
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                true,
                true,
                false,
                false,
                "Polarix Polar Breeze",
                "Quiet operation",
                "https://static.example.test/plx.jpg",
                gtin,
                brand,
                mpn,
                "NEW",
                false,
                List.of("Home Appliances", "Window AC"));
    }

    static OfferForFeed with(OfferForFeed o, String offerStatus, String productStatus, FulfillmentType type) {
        return new OfferForFeed(
                o.offerId(),
                o.productId(),
                o.familyId(),
                o.familySlug(),
                offerStatus,
                productStatus,
                o.productType(),
                type,
                o.giftOnly(),
                o.searchable(),
                o.sellable(),
                o.priceHidden(),
                o.recurring(),
                o.title(),
                o.description(),
                o.image(),
                o.gtin(),
                o.brandName(),
                o.modelNumber(),
                o.condition(),
                o.ageRestricted(),
                o.categoryPathNames());
    }

    static Decision decide(OfferForFeed o, boolean inStock) {
        return MerchantFeedRules.decide(
                o, Money.usd("179"), Money.usd("199"), inStock, BASE, "vsmall", "gmc_free_listings");
    }

    @Test
    void linkCarriesAgreedUtmAndMatchesProductRoute() {
        Decision d = decide(offer(501, null, "Polarix", "PLX-8000"), true);
        assertThat(d.item().link())
                .isEqualTo(BASE + "/p/polarix-polar-breeze-9?v=501"
                        + "&utm_source=google_shopping&utm_medium=feed&utm_campaign=gmc_free_listings");
    }

    @Test
    void availabilityFollowsShelfProductStatusAndStock() {
        OfferForFeed o = offer(1, "036000291452", "Polarix", null);
        assertThat(decide(o, true).availability()).isEqualTo(Availability.IN_STOCK);
        assertThat(decide(o, true).offline()).isFalse();
        // 缺货：仍在售，不算离线
        assertThat(decide(o, false).availability()).isEqualTo(Availability.OUT_OF_STOCK);
        assertThat(decide(o, false).offline()).isFalse();
        // 下架、停售：标缺货且离线（调用方记起点，30 天后移除）
        Decision off = decide(with(o, "OFF_SHELF", "ACTIVE", FulfillmentType.PHYSICAL), true);
        assertThat(off.availability()).isEqualTo(Availability.OUT_OF_STOCK);
        assertThat(off.offline()).isTrue();
        assertThat(decide(with(o, "ON_SHELF", "RETIRED", FulfillmentType.PHYSICAL), true)
                        .availability())
                .isEqualTo(Availability.OUT_OF_STOCK);
    }

    @Test
    void salePriceOnlyWhenBelowRegular() {
        Decision d = decide(offer(1, null, null, null), true);
        assertThat(d.item().price()).isEqualTo(Money.usd("199"));
        assertThat(d.item().salePrice()).isEqualTo(Money.usd("179"));
        Decision flat = MerchantFeedRules.decide(
                offer(1, null, null, null), Money.usd("59"), Money.usd("59"), true, BASE, "vsmall", "c");
        assertThat(flat.item().price()).isEqualTo(Money.usd("59"));
        assertThat(flat.item().salePrice()).isNull();
    }

    @Test
    void identifiersFollowMerchantCenterRules() {
        // 无品牌、无 GTIN：identifier_exists = no，品牌填店铺品牌
        var none = decide(offer(1, null, null, "M-1"), true).item();
        assertThat(none.identifierExists()).isFalse();
        assertThat(none.brand()).isEqualTo("vsmall");
        assertThat(none.gtin()).isNull();
        assertThat(none.mpn()).isNull();
        // GTIN 校验位不合法按无 GTIN；有品牌无型号仍申报无标识，品牌保留
        var badGtin = decide(offer(2, "036000291453", "Polarix", null), true).item();
        assertThat(badGtin.identifierExists()).isFalse();
        assertThat(badGtin.brand()).isEqualTo("Polarix");
        // 品牌 + 型号
        var mpn = decide(offer(3, null, "Polarix", "PLX-8000"), true).item();
        assertThat(mpn.identifierExists()).isTrue();
        assertThat(mpn.mpn()).isEqualTo("PLX-8000");
        // 合法 GTIN
        var gtin = decide(offer(4, "036000291452", "Polarix", "PLX-8000"), true).item();
        assertThat(gtin.identifierExists()).isTrue();
        assertThat(gtin.gtin()).isEqualTo("036000291452");

        byte[] xml = MerchantFeedXml.render("vsmall", BASE + "/", List.of(none, badGtin, mpn, gtin));
        assertThat(new MerchantFeedValidator().validate(xml)).isEmpty();
        Map<String, String> first = MerchantFeedValidator.items(xml).getFirst();
        assertThat(first).containsEntry("g:identifier_exists", "no").containsEntry("g:brand", "vsmall");
    }

    @Test
    void exclusions() {
        OfferForFeed o = offer(1, null, null, null);
        assertThat(decide(with(o, "ON_SHELF", "ACTIVE", FulfillmentType.VOUCHER), true)
                        .excludedReason())
                .isEqualTo("not_physical");
        assertThat(decide(with(o, "ON_SHELF", "ACTIVE", FulfillmentType.CREDENTIAL), true)
                        .excludedReason())
                .isEqualTo("not_physical");
        assertThat(decide(with(o, "ON_SHELF", "ACTIVE", FulfillmentType.SERVICE_APPOINTMENT), true)
                        .excludedReason())
                .isEqualTo("not_physical");
        assertThat(decide(with(o, "ON_SHELF", "BLOCKED", FulfillmentType.PHYSICAL), true)
                        .excludedReason())
                .isEqualTo("blocked");
        assertThat(MerchantFeedRules.decide(o, null, null, true, BASE, "vsmall", "c")
                        .excludedReason())
                .isEqualTo("no_price");
        OfferForFeed aged = new OfferForFeed(
                1,
                10,
                9,
                "s",
                "ON_SHELF",
                "ACTIVE",
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                true,
                true,
                false,
                false,
                "t",
                null,
                "https://i",
                null,
                null,
                null,
                "NEW",
                true,
                List.of());
        assertThat(decide(aged, true).excludedReason()).isEqualTo("age_restricted");
        OfferForFeed hidden = new OfferForFeed(
                1,
                10,
                9,
                "s",
                "ON_SHELF",
                "ACTIVE",
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                true,
                true,
                true,
                false,
                "t",
                null,
                "https://i",
                null,
                null,
                null,
                "NEW",
                false,
                List.of());
        assertThat(decide(hidden, true).excludedReason()).isEqualTo("price_hidden");
        OfferForFeed gift = new OfferForFeed(
                1,
                10,
                9,
                "s",
                "ON_SHELF",
                "ACTIVE",
                "GOODS",
                FulfillmentType.PHYSICAL,
                true,
                true,
                true,
                false,
                false,
                "t",
                null,
                "https://i",
                null,
                null,
                null,
                "NEW",
                false,
                List.of());
        assertThat(decide(gift, true).excludedReason()).isEqualTo("gift_only");
        OfferForFeed virtual = new OfferForFeed(
                1,
                10,
                9,
                "s",
                "ON_SHELF",
                "ACTIVE",
                "VIRTUAL",
                FulfillmentType.PHYSICAL,
                false,
                true,
                true,
                false,
                false,
                "t",
                null,
                "https://i",
                null,
                null,
                null,
                "NEW",
                false,
                List.of());
        assertThat(decide(virtual, true).excludedReason()).isEqualTo("not_goods");
        // 描述为空时用标题（描述是必填）
        OfferForFeed noDesc = new OfferForFeed(
                1,
                10,
                9,
                "s",
                "ON_SHELF",
                "ACTIVE",
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                true,
                false,
                false,
                false,
                "Title",
                null,
                "https://i",
                null,
                null,
                null,
                null,
                false,
                List.of());
        var item = decide(noDesc, true).item();
        assertThat(item.description()).isEqualTo("Title");
        assertThat(item.condition()).isEqualTo("new");
        // 被拒绝可售（cap 第 2 位）：缺货
        assertThat(item.availability()).isEqualTo(Availability.OUT_OF_STOCK);
    }
}
