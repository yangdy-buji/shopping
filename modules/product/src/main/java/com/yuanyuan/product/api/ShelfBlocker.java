package com.yuanyuan.product.api;

/**
 * 上架前置条件未满足的原因（展示与执行共用 OfferShelfPolicy）。
 *
 * @param code 如 PRODUCT_NOT_ACTIVE、CONTENT_NOT_APPROVED、NO_EFFECTIVE_PRICE、OUT_OF_STOCK、CONFIG_INCOMPLETE、BANNED
 * @param field 配置不完整时的字段路径
 */
public record ShelfBlocker(String code, String field, String message) {}
