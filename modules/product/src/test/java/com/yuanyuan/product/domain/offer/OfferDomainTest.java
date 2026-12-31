package com.yuanyuan.product.domain.offer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.api.BrandAuthStatus;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ReturnExemptReason;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ShelfBlocker;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OfferDomainTest {

    static final ReturnPolicy RETURNS = new ReturnPolicy(true, 30, false, "v1");

    static OfferShelfPolicy.Facts ready() {
        return new OfferShelfPolicy.Facts(
                OfferStatus.DRAFT,
                ProductStatus.ACTIVE,
                ContentReviewStatus.APPROVED,
                true,
                true,
                FulfillmentType.PHYSICAL,
                SaleMode.IN_STOCK,
                ItemCondition.NEW,
                RETURNS,
                null,
                null,
                null,
                new BigDecimal("12.5"),
                0);
    }

    /** 每条上架原因都带文案 key，英文资源与 message 一字不差（管理后台按 key 出中文，变更 iteration-5 #779）。 */
    @Test
    void everyShelfBlockerHasAKeyWhoseEnglishMatchesTheMessage() {
        List<OfferShelfPolicy.Facts> cases = List.of(
                new OfferShelfPolicy.Facts(
                        OfferStatus.DRAFT,
                        ProductStatus.RETIRED,
                        ContentReviewStatus.REJECTED,
                        false,
                        false,
                        FulfillmentType.PHYSICAL,
                        SaleMode.PRE_ORDER,
                        ItemCondition.USED,
                        new ReturnPolicy(true, 0, false, "v1"),
                        List.of(DeliveryBy.SELLER),
                        null,
                        null,
                        null,
                        0,
                        false,
                        false),
                new OfferShelfPolicy.Facts(
                        OfferStatus.DRAFT,
                        null,
                        ContentReviewStatus.PENDING,
                        true,
                        true,
                        FulfillmentType.PHYSICAL,
                        SaleMode.IN_STOCK,
                        ItemCondition.NEW,
                        null,
                        null,
                        null,
                        null,
                        new BigDecimal("1"),
                        0,
                        true),
                new OfferShelfPolicy.Facts(
                        OfferStatus.BANNED,
                        ProductStatus.ACTIVE,
                        ContentReviewStatus.APPROVED,
                        true,
                        true,
                        FulfillmentType.PHYSICAL,
                        SaleMode.IN_STOCK,
                        ItemCondition.NEW,
                        RETURNS,
                        null,
                        null,
                        null,
                        new BigDecimal("1"),
                        0,
                        true));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (OfferShelfPolicy.Facts f : cases) {
            for (ShelfBlocker b : OfferShelfPolicy.evaluate(f)) {
                assertThat(b.messageKey()).as(b.toString()).isNotNull().startsWith(ShelfBlocker.KEY_PREFIX + b.code());
                assertThat(com.yuanyuan.common.i18n.DefaultMessages.find(b.messageKey(), b.args()))
                        .as(b.messageKey())
                        .contains(b.message());
                seen.add(b.code());
            }
        }
        assertThat(seen)
                .contains(
                        "BANNED",
                        "PRODUCT_PENDING_REVIEW",
                        "PRODUCT_NOT_ACTIVE",
                        "CONTENT_NOT_APPROVED",
                        "NO_EFFECTIVE_PRICE",
                        "OUT_OF_STOCK",
                        "NOT_SUPPORTED_YET",
                        "CONFIG_INCOMPLETE",
                        "TAX_RATE_MISSING");
    }

    /** 生鲜（cn-#145）：退货政策须不可退、有时限、有版本；普通商品不受影响。 */
    @Test
    void perishableNeedsAFreshReturnPolicy() {
        OfferShelfPolicy.Facts r = ready();
        java.util.function.BiFunction<ReturnPolicy, Boolean, List<String>> fields =
                (policy, perishable) -> OfferShelfPolicy.evaluate(new OfferShelfPolicy.Facts(
                                r.status(),
                                r.productStatus(),
                                r.contentReviewStatus(),
                                r.hasEffectivePrice(),
                                r.inStock(),
                                r.fulfillmentType(),
                                r.saleMode(),
                                r.condition(),
                                policy,
                                r.deliveryModes(),
                                r.fulfillmentConfig(),
                                r.handlingDays(),
                                r.productWeightLb(),
                                r.capFlags(),
                                null,
                                null,
                                perishable))
                        .stream()
                        .map(b -> b.field())
                        .toList();
        String field = "returnPolicy.qualityHours";
        assertThat(fields.apply(RETURNS, false)).doesNotContain(field);
        assertThat(fields.apply(RETURNS, true)).contains(field);
        assertThat(fields.apply(new ReturnPolicy(false, 0, false, "v1"), true)).contains(field);
        assertThat(fields.apply(new ReturnPolicy(false, 0, false, null, 48), true))
                .contains(field);
        assertThat(fields.apply(new ReturnPolicy(false, 0, false, "v1", 721), true))
                .contains(field);
        assertThat(fields.apply(new ReturnPolicy(false, 0, false, "v1", 48), true))
                .isEmpty();
        assertThat(new ReturnPolicy(true, 7, false, "v1", 48).qualityHoursValid())
                .isFalse();
    }

    /** 存量 JSON 没有 qualityHours，照常读出，不丢政策。 */
    @Test
    void oldReturnPolicyJsonStillReads() {
        ReturnPolicy old = new tools.jackson.databind.json.JsonMapper()
                .readValue(
                        "{\"returnable\":true,\"returnDays\":30,\"buyerPaysReturnShipping\":false,\"policyVersion\":\"v1\"}",
                        ReturnPolicy.class);
        assertThat(old).isEqualTo(new ReturnPolicy(true, 30, false, "v1"));
        assertThat(old.qualityHours()).isNull();
        assertThat(old.exemptReason()).isNull();
    }

    /** 中国站的无理由退货规则（cn-#167）：不支持要有法定理由，生鲜时限等同鲜活易腐，可退的不带理由。 */
    @Test
    void refusingReturnsNeedsALegalReason() {
        ReturnPolicy bare = new ReturnPolicy(false, 0, false, "v1");
        assertThat(bare.exemptionStated()).isFalse();
        assertThat(new ReturnPolicy(false, 0, false, "v1", null, ReturnExemptReason.CUSTOM_MADE).exemptionStated())
                .isTrue();
        assertThat(new ReturnPolicy(false, 0, false, "v1", 48)
                        .withNormalizedReason()
                        .exemptReason())
                .isEqualTo(ReturnExemptReason.PERISHABLE);
        assertThat(new ReturnPolicy(true, 7, false, "v1", null, ReturnExemptReason.DIGITAL).withNormalizedReason())
                .isEqualTo(new ReturnPolicy(true, 7, false, "v1"));
        assertThat(new ReturnPolicy(true, 6, false, "v1").meetsChinaMinDays()).isFalse();
        assertThat(bare.meetsChinaMinDays()).isTrue();
    }

    /** 价内含税站点（中国站 cn-#37）：税码没配税率阻断上架；配了或不是价内含税站点（null）不阻断。 */
    @Test
    void inclusiveTaxSiteNeedsARateForTheTaxCode() {
        OfferShelfPolicy.Facts r = ready();
        java.util.function.Function<Boolean, OfferShelfPolicy.Facts> with = taxRate -> new OfferShelfPolicy.Facts(
                r.status(),
                r.productStatus(),
                r.contentReviewStatus(),
                r.hasEffectivePrice(),
                r.inStock(),
                r.fulfillmentType(),
                r.saleMode(),
                r.condition(),
                r.returnPolicy(),
                r.deliveryModes(),
                r.fulfillmentConfig(),
                r.handlingDays(),
                r.productWeightLb(),
                r.capFlags(),
                null,
                taxRate);
        assertThat(codes(with.apply(false))).containsExactly("TAX_RATE_MISSING:taxCode");
        assertThat(codes(with.apply(true))).isEmpty();
        assertThat(codes(with.apply(null))).isEmpty();
    }

    static List<String> codes(OfferShelfPolicy.Facts f) {
        return OfferShelfPolicy.evaluate(f).stream()
                .map(b -> b.code() + (b.field() == null ? "" : ":" + b.field()))
                .toList();
    }

    /** 实物须有可用运费模板（iteration-4 #337）：false 阻断，null（非实物或未取到）不阻断。 */
    @Test
    void physicalOfferNeedsAnAvailableFreightTemplate() {
        OfferShelfPolicy.Facts r = ready();
        OfferShelfPolicy.Facts noTemplate = new OfferShelfPolicy.Facts(
                r.status(),
                r.productStatus(),
                r.contentReviewStatus(),
                r.hasEffectivePrice(),
                r.inStock(),
                r.fulfillmentType(),
                r.saleMode(),
                r.condition(),
                r.returnPolicy(),
                r.deliveryModes(),
                r.fulfillmentConfig(),
                r.handlingDays(),
                r.productWeightLb(),
                r.capFlags(),
                false);
        assertThat(codes(noTemplate)).containsExactly("CONFIG_INCOMPLETE:freightTemplateId");
        assertThat(OfferShelfPolicy.evaluate(r)).isEmpty();
    }

    @Test
    void readyPhysicalOfferHasNoBlockers() {
        assertThat(OfferShelfPolicy.evaluate(ready())).isEmpty();
    }

    @Test
    void listsEveryUnmetPrecondition() {
        OfferShelfPolicy.Facts f = new OfferShelfPolicy.Facts(
                OfferStatus.DRAFT,
                ProductStatus.RETIRED,
                ContentReviewStatus.PENDING,
                false,
                false,
                FulfillmentType.PHYSICAL,
                SaleMode.PRE_ORDER,
                ItemCondition.USED,
                new ReturnPolicy(true, 0, false, "v1"),
                Arrays.asList(DeliveryBy.SELLER, null),
                null,
                null,
                null,
                CapFlags.NOT_SELLABLE);
        assertThat(codes(f))
                .containsExactly(
                        "PRODUCT_NOT_ACTIVE:productId",
                        "CONTENT_NOT_APPROVED:contentReviewStatus",
                        "NO_EFFECTIVE_PRICE:price",
                        "OUT_OF_STOCK:stock",
                        "NOT_SUPPORTED_YET:saleMode",
                        "NOT_SUPPORTED_YET:condition",
                        "CONFIG_INCOMPLETE:returnPolicy.returnDays",
                        "CONFIG_INCOMPLETE:deliveryModes",
                        "CONFIG_INCOMPLETE:handlingDays",
                        "CONFIG_INCOMPLETE:product.weightLb",
                        "CAPABILITY_DENIED:capFlags");
    }

    @Test
    void pendingProductBannedAndNonPhysicalCases() {
        OfferShelfPolicy.Facts r = ready();
        OfferShelfPolicy.Facts pending = new OfferShelfPolicy.Facts(
                r.status(),
                null,
                ContentReviewStatus.REJECTED,
                false,
                null,
                FulfillmentType.PHYSICAL,
                r.saleMode(),
                r.condition(),
                null,
                null,
                null,
                null,
                r.productWeightLb(),
                0);
        assertThat(codes(pending))
                .contains("PRODUCT_PENDING_REVIEW:productId", "CONFIG_INCOMPLETE:returnPolicy", "OUT_OF_STOCK:stock");
        assertThat(OfferShelfPolicy.evaluate(pending).get(1).message()).contains("rejected");

        OfferShelfPolicy.Facts banned = new OfferShelfPolicy.Facts(
                OfferStatus.BANNED,
                r.productStatus(),
                r.contentReviewStatus(),
                true,
                true,
                FulfillmentType.PHYSICAL,
                r.saleMode(),
                r.condition(),
                RETURNS,
                null,
                null,
                null,
                r.productWeightLb(),
                0);
        assertThat(OfferShelfPolicy.evaluate(banned))
                .extracting(ShelfBlocker::code)
                .containsExactly("BANNED");

        OfferShelfPolicy.Facts onShelf = new OfferShelfPolicy.Facts(
                OfferStatus.ON_SHELF,
                null,
                ContentReviewStatus.PENDING,
                false,
                false,
                FulfillmentType.PHYSICAL,
                r.saleMode(),
                r.condition(),
                RETURNS,
                null,
                null,
                null,
                null,
                0);
        assertThat(OfferShelfPolicy.evaluate(onShelf)).isEmpty();

        OfferShelfPolicy.Facts voucher = new OfferShelfPolicy.Facts(
                OfferStatus.OFF_SHELF,
                ProductStatus.ACTIVE,
                ContentReviewStatus.APPROVED,
                true,
                null,
                FulfillmentType.VOUCHER,
                r.saleMode(),
                r.condition(),
                RETURNS,
                null,
                Map.of(),
                null,
                null,
                0);
        assertThat(codes(voucher)).containsExactly("CONFIG_INCOMPLETE:fulfillmentConfig");
        OfferShelfPolicy.Facts voucherOk = new OfferShelfPolicy.Facts(
                OfferStatus.OFF_SHELF,
                ProductStatus.ACTIVE,
                ContentReviewStatus.APPROVED,
                true,
                null,
                FulfillmentType.VOUCHER,
                r.saleMode(),
                r.condition(),
                RETURNS,
                null,
                Map.of("totalUses", 12, "validDays", 365, "allStores", true),
                null,
                null,
                0);
        assertThat(OfferShelfPolicy.evaluate(voucherOk)).isEmpty();
        // 配置不合法：按履约同一套校验逐项给出原因（迭代 5 切片 5A）
        OfferShelfPolicy.Facts voucherBad = new OfferShelfPolicy.Facts(
                OfferStatus.OFF_SHELF,
                ProductStatus.ACTIVE,
                ContentReviewStatus.APPROVED,
                true,
                null,
                FulfillmentType.VOUCHER,
                r.saleMode(),
                r.condition(),
                RETURNS,
                null,
                Map.of("validDays", 365),
                null,
                null,
                0);
        assertThat(codes(voucherBad))
                .containsExactly(
                        "CONFIG_INCOMPLETE:fulfillmentConfig.totalUses",
                        "CONFIG_INCOMPLETE:fulfillmentConfig.storeIds");

        OfferShelfPolicy.Facts onSite = new OfferShelfPolicy.Facts(
                OfferStatus.DRAFT,
                ProductStatus.ACTIVE,
                ContentReviewStatus.APPROVED,
                true,
                null,
                null,
                r.saleMode(),
                r.condition(),
                new ReturnPolicy(false, 0, false, "v1"),
                null,
                null,
                null,
                null,
                0);
        assertThat(codes(onSite)).containsExactly("NOT_SUPPORTED_YET:fulfillmentType");
    }

    @Test
    void transitions() {
        OfferRules.requireCanOnShelf(OfferStatus.DRAFT);
        OfferRules.requireCanOnShelf(OfferStatus.OFF_SHELF);
        assertThatThrownBy(() -> OfferRules.requireCanOnShelf(OfferStatus.BANNED))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_OFFER_BANNED");
        assertThatThrownBy(() -> OfferRules.requireCanOnShelf(OfferStatus.ON_SHELF))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_ILLEGAL_STATE");
        OfferRules.requireCanOffShelf(OfferStatus.ON_SHELF);
        assertThatThrownBy(() -> OfferRules.requireCanOffShelf(OfferStatus.DRAFT))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_ILLEGAL_STATE");
        OfferRules.requireCanBan(OfferStatus.ON_SHELF);
        assertThatThrownBy(() -> OfferRules.requireCanBan(OfferStatus.BANNED))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_ILLEGAL_STATE");
        OfferRules.requireCanUnban(OfferStatus.BANNED);
        assertThatThrownBy(() -> OfferRules.requireCanUnban(OfferStatus.OFF_SHELF))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_ILLEGAL_STATE");
    }

    @Test
    void fastTrackRequiresActiveProductAndEffectiveAuthorization() {
        LocalDate today = LocalDate.of(2026, 11, 10);
        assertThat(OfferRules.authorizationEffective(BrandAuthStatus.ACTIVE, null, today))
                .isTrue();
        assertThat(OfferRules.authorizationEffective(BrandAuthStatus.ACTIVE, today, today))
                .isTrue();
        assertThat(OfferRules.authorizationEffective(BrandAuthStatus.ACTIVE, today.minusDays(1), today))
                .isFalse();
        assertThat(OfferRules.authorizationEffective(BrandAuthStatus.PENDING, null, today))
                .isFalse();
        assertThat(OfferRules.displayStatus(BrandAuthStatus.ACTIVE, today.minusDays(1), today))
                .isEqualTo(BrandAuthStatus.EXPIRED);
        assertThat(OfferRules.displayStatus(BrandAuthStatus.REVOKED, null, today))
                .isEqualTo(BrandAuthStatus.REVOKED);
        assertThat(OfferRules.initialReview(ProductStatus.ACTIVE, true)).isEqualTo(ContentReviewStatus.APPROVED);
        assertThat(OfferRules.initialReview(ProductStatus.ACTIVE, false)).isEqualTo(ContentReviewStatus.PENDING);
        assertThat(OfferRules.initialReview(null, true)).isEqualTo(ContentReviewStatus.PENDING);
    }
}
