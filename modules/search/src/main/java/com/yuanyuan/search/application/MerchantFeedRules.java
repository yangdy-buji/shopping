package com.yuanyuan.search.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForFeed;
import com.yuanyuan.search.domain.Gtins;
import com.yuanyuan.search.domain.MerchantFeedXml.Availability;
import com.yuanyuan.search.domain.MerchantFeedXml.Item;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * 商品 feed 的条目判定（纯函数，平台 SPI 计划 K4）：排除规则、可售状态、标识申报（评审页 A11）与落地链接（引流页「来源归因」）。
 *
 * <p>排除（不进文件，原因记 merchant_feed_item.excluded_reason）：非实物（服务、虚拟券、凭证）、赠品专用、不可搜索、隐藏价格、
 * 订阅计费、年龄限制、封禁产品、没有价格 / 标题 / 主图 / 款式 slug。一期禁售品类（RestrictedType）在发品时已拒绝，不会在售。
 *
 * <p>可售（评审页 A7）：offer 在售、产品 ACTIVE、未被拒绝可售且有货才是 in_stock，其余 out_of_stock；offer 下架或产品停售为「离线」，
 * 由调用方记起点，超过 30 天从文件移除。
 */
final class MerchantFeedRules {

    static final String UTM_SOURCE = "google_shopping";
    static final String UTM_MEDIUM = "feed";
    static final String ON_SHELF = "ON_SHELF";
    static final String ACTIVE = "ACTIVE";
    static final String BLOCKED = "BLOCKED";

    private MerchantFeedRules() {}

    /** @param excludedReason 不为空表示不进 feed；item 为空 */
    record Decision(String excludedReason, Item item, boolean offline) {

        static Decision excluded(String reason, boolean offline) {
            return new Decision(reason, null, offline);
        }

        Availability availability() {
            return item == null ? null : item.availability();
        }
    }

    /**
     * @param unitPrice 当前成交价（含限时价）；没有有效价格为空
     * @param regularPrice 原价；为空时按 unitPrice
     * @param inStock 库存可售
     */
    static Decision decide(
            OfferForFeed o,
            Money unitPrice,
            Money regularPrice,
            boolean inStock,
            String baseUrl,
            String storeBrand,
            String utmCampaign) {
        boolean offline = !ON_SHELF.equals(o.offerStatus()) || !ACTIVE.equals(o.productStatus());
        String reason = exclusion(o, unitPrice);
        if (reason != null) {
            return Decision.excluded(reason, offline);
        }
        boolean available = !offline && o.sellable() && inStock;
        Money price = regularPrice != null && regularPrice.greaterThan(unitPrice) ? regularPrice : unitPrice;
        Money sale = price.greaterThan(unitPrice) ? unitPrice : null;

        String gtin = Gtins.normalize(o.gtin());
        String brand = blankToNull(o.brandName());
        String mpn = blankToNull(o.modelNumber());
        boolean identifierExists = gtin != null || (brand != null && mpn != null);
        Item item = new Item(
                String.valueOf(o.offerId()),
                o.title().strip(),
                o.description() == null ? o.title().strip() : o.description(),
                link(baseUrl, o, utmCampaign),
                o.image().strip(),
                available ? Availability.IN_STOCK : Availability.OUT_OF_STOCK,
                price,
                sale,
                brand == null ? storeBrand : brand,
                identifierExists ? gtin : null,
                identifierExists ? mpn : null,
                identifierExists,
                condition(o.condition()),
                productType(o.categoryPathNames()));
        return new Decision(null, item, offline);
    }

    static String exclusion(OfferForFeed o, Money unitPrice) {
        if (BLOCKED.equals(o.productStatus())) {
            return "blocked";
        }
        if (o.fulfillmentType() != FulfillmentType.PHYSICAL) {
            return "not_physical";
        }
        if (!"GOODS".equals(o.productType())) {
            return "not_goods";
        }
        if (o.giftOnly()) {
            return "gift_only";
        }
        if (!o.searchable()) {
            return "not_searchable";
        }
        if (o.priceHidden()) {
            return "price_hidden";
        }
        if (o.recurring()) {
            return "subscription";
        }
        if (o.ageRestricted()) {
            return "age_restricted";
        }
        if (unitPrice == null || !unitPrice.isPositive()) {
            return "no_price";
        }
        if (isBlank(o.title())) {
            return "no_title";
        }
        if (isBlank(o.image())) {
            return "no_image";
        }
        if (isBlank(o.familySlug())) {
            return "no_link";
        }
        return null;
    }

    /**
     * 与买家站商品路由一致（/p/{familySlug}-{familyId}?v={productId}：v 是规格即产品 id，不属于该款时 301 到款页并丢掉 v），
     * 直接用商品页链接 + UTM，不用短链（引流页「来源归因」；platform-spi #448）。
     */
    static String link(String baseUrl, OfferForFeed o, String utmCampaign) {
        return baseUrl + "/p/" + o.familySlug() + "-" + o.familyId() + "?v=" + o.productId()
                + "&utm_source=" + UTM_SOURCE
                + "&utm_medium=" + UTM_MEDIUM
                + "&utm_campaign=" + URLEncoder.encode(utmCampaign, StandardCharsets.UTF_8);
    }

    static String condition(String c) {
        return c == null ? "new" : c.toLowerCase(Locale.ROOT);
    }

    static String productType(List<String> path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        return String.join(" > ", path);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String blankToNull(String s) {
        return isBlank(s) ? null : s.strip();
    }
}
