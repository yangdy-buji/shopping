package com.yuanyuan.product.api;

/**
 * 设价提示（不拦截、不触发确认或审批；变更 iteration-5 #782）。与护栏命中项（{@link GuardrailHit}）分开：价格照常保存，只提醒运营。
 *
 * @param code 如 BELOW_CARD_MINIMUM（买家支付价低于银行卡最低扣款 $0.50：单独购买时只能用 PayPal）
 * @param message 英文文案（开放接口与 Agent 用）
 * @param messageKey 文案资源 key（i18n/messages*.properties），管理后台按请求语言解析
 */
public record PriceHint(String code, String message, String messageKey) {

    /** 文案 key 前缀：{@code PRICE_HINT.<code>}。 */
    public static final String KEY_PREFIX = "PRICE_HINT.";

    public static final String BELOW_CARD_MINIMUM = "BELOW_CARD_MINIMUM";
}
