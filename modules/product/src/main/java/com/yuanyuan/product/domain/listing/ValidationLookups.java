package com.yuanyuan.product.domain.listing;

import java.util.Optional;

/** 校验器需要的外部事实（类目、品牌、产品库映射、sellerSku 归属、图片检查），由应用层组装；单测用内存实现。 */
public interface ValidationLookups {

    Optional<ListingCatalog.Category> category(long categoryId);

    /** 内容规则（规则库已发布版本）；默认内置规则。 */
    default RuleBook contentRules() {
        return ContentRules.BUILTIN;
    }

    /** 当前类目规范的 ETag（由规范生成器按类目内容计算）。 */
    String currentSpecEtag(ListingCatalog.Category category);

    Optional<ListingCatalog.GtinMapping> productByGtin(String gtin14);

    /** 本商家按 sellerSku 已有的 offer。 */
    Optional<ListingCatalog.SkuOwner> offerBySellerSku(String sellerSku);

    /** 本商家此前提交中该 sellerSku 所属的 externalRef（listing_submission_offer）。 */
    Optional<String> externalRefOfSku(String sellerSku);

    boolean warrantyTermsUsable(long warrantyTermsId);

    /** 本商家的服务 offer（履约类型 SERVICE_APPOINTMENT）。 */
    default boolean serviceOfferUsable(long serviceOfferId) {
        return false;
    }

    ImageCheck inspectImage(ListingDocument.Image image);

    /**
     * 图片检查结果。
     *
     * @param fetched 能否抓取并解码；false 时 reason 说明原因
     * @param whiteBorderPermille 四周边缘（各边 3%）像素中接近纯白的比例（千分比 0~1000；api / domain 禁用浮点）
     * @param whiteCorners 四个角（各 3% × 3%）中接近纯白的个数 0~4：≥ 3 视为背景是白的，边缘不白是因为主体贴边
     */
    record ImageCheck(
            boolean fetched, String reason, int width, int height, int whiteBorderPermille, int whiteCorners) {

        public static ImageCheck failed(String reason) {
            return new ImageCheck(false, reason, 0, 0, 0, 0);
        }

        /** 只知道边缘白色比例时：比例达标视为四角都白。 */
        public static ImageCheck ok(int width, int height, double whiteBorderRatio) {
            return ok(width, height, whiteBorderRatio, whiteBorderRatio >= 0.9 ? 4 : 0);
        }

        public static ImageCheck ok(int width, int height, double whiteBorderRatio, int whiteCorners) {
            return new ImageCheck(true, null, width, height, (int) Math.round(whiteBorderRatio * 1000), whiteCorners);
        }

        /** 背景是否为白（四角至少三个是白的）。 */
        public boolean whiteBackground() {
            return whiteCorners >= 3;
        }
    }
}
