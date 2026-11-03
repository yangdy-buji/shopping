package com.yuanyuan.pricing.core;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import java.util.List;

/**
 * 计价警告：限购超限、超配送范围、商品下架、价格变化等。blocking 的警告在 SUBMIT 时拒绝下单（TRADE_SUBMIT_BLOCKED）。
 *
 * <p>code 取值（交易“计价流水线”）：OFFER_UNAVAILABLE、GIFT_ONLY、SALE_MODE_UNSUPPORTED、SHIP_RESTRICTED、LIMIT_EXCEEDED、UNDELIVERABLE、
 * GIFT_UNAVAILABLE、SERVICE_NOT_AVAILABLE、SLOT_REQUIRED、SLOT_TAKEN、TAX_ESTIMATED；是否阻断以警告码表为准（交易实现）。
 *
 * <p>提示文案 I18N（设计变更 iteration-4 #233）：文案由 {@code messageKey}（{@code price.warning.CODE[.variant]}）+ {@code args}
 * 表达，接口层构建视图时按请求 Locale 解析；{@code message} 是构造时从基础资源文件取的英文兜底（结算结果缓存在 Redis，
 * 旧数据只有 message、没有 key，滚动发布期间旧代码也只认 message，所以不置空）。
 *
 * @param lineKey    行级警告的行键；卖家级为 "seller:{sellerId}"，分组级为 "group:{groupKey}"
 * @param message    英文文案（兜底；可能为 null 的只有异常的旧数据）
 * @param messageKey 文案资源 key；null 表示只有固定文案 message（旧数据、或来自其他模块的自由文案）
 * @param args       文案参数（已转字符串，不含个人信息）
 */
public record PriceWarning(
        String code, String lineKey, String message, boolean blocking, String messageKey, List<String> args) {

    public PriceWarning {
        args = args == null ? List.of() : List.copyOf(args);
    }

    /** 固定文案、无 key（旧签名；新代码用 {@link #keyed}）。 */
    public PriceWarning(String code, String lineKey, String message, boolean blocking) {
        this(code, lineKey, message, blocking, null, List.of());
    }

    /**
     * 按资源 key 构造；英文兜底取基础资源文件。缺 key 时（守护测试保证不会发生）依次回退该警告码的默认文案、通用文案，
     * 不把 key 本身展示给买家。
     */
    public static PriceWarning keyed(String code, String lineKey, boolean blocking, MessageText text) {
        String english = DefaultMessages.find(text)
                .or(() -> DefaultMessages.find(key(code, null), List.of()))
                .or(() -> DefaultMessages.find(GENERIC_KEY, List.of()))
                .orElse(GENERIC_TEXT);
        return new PriceWarning(code, lineKey, english, blocking, text.key(), text.args());
    }

    private static final String GENERIC_KEY = "COMMON_INTERNAL";
    private static final String GENERIC_TEXT = "Something went wrong. Please try again later.";

    /** 计价警告的资源 key：{@code price.warning.CODE}，variant 非空时 {@code price.warning.CODE.variant}。 */
    public static String key(String code, String variant) {
        return variant == null ? "price.warning." + code : "price.warning." + code + "." + variant;
    }
}
