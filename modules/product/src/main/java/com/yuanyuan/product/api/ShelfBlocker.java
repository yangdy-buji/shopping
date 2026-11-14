package com.yuanyuan.product.api;

/**
 * 上架前置条件未满足的原因（展示与执行共用 OfferShelfPolicy）。
 *
 * @param code 如 PRODUCT_NOT_ACTIVE、CONTENT_NOT_APPROVED、NO_EFFECTIVE_PRICE、OUT_OF_STOCK、CONFIG_INCOMPLETE、BANNED
 * @param field 配置不完整时的字段路径
 */
public record ShelfBlocker(
        String code,
        String field,
        String message,
        @com.fasterxml.jackson.annotation.JsonIgnore String messageKey,
        @com.fasterxml.jackson.annotation.JsonIgnore java.util.List<String> args) {

    /**
     * @param messageKey 文案资源 key（i18n/messages*.properties）：管理后台按请求语言解析，买家与开放接口用英文 message；为空时只有 message
     *     （变更 iteration-5 #779）
     */
    public ShelfBlocker {
        args = args == null ? java.util.List.of() : java.util.List.copyOf(args);
    }

    /** 文案 key 前缀：{@code SHELF_BLOCKER.<code>[.<细分>]}；只有前缀 + code 的是该类原因的通用文案（批量上下架的失败原因用）。 */
    public static final String KEY_PREFIX = "SHELF_BLOCKER.";

    public ShelfBlocker(String code, String field, String message) {
        this(code, field, message, null, java.util.List.of());
    }

    public ShelfBlocker(String code, String field, String message, String messageKey) {
        this(code, field, message, messageKey, java.util.List.of());
    }
}
