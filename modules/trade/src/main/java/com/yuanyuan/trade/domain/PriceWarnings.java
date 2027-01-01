package com.yuanyuan.trade.domain;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.pricing.core.PriceWarning;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 计价警告码与 SUBMIT 阻断表（交易“SUBMIT 阻断规则”）。OUT_OF_STOCK 只做提示，提交时以库存 sourceAndLock 为准（TRADE_STOCK_NOT_ENOUGH）。 */
public final class PriceWarnings {

    public static final String OFFER_UNAVAILABLE = "OFFER_UNAVAILABLE";
    public static final String GIFT_ONLY = "GIFT_ONLY";
    public static final String SALE_MODE_UNSUPPORTED = "SALE_MODE_UNSUPPORTED";
    public static final String LIMIT_EXCEEDED = "LIMIT_EXCEEDED";
    public static final String SHIP_RESTRICTED = "SHIP_RESTRICTED";
    public static final String UNDELIVERABLE = "UNDELIVERABLE";
    public static final String SERVICE_NOT_AVAILABLE = "SERVICE_NOT_AVAILABLE";
    public static final String SLOT_REQUIRED = "SLOT_REQUIRED";
    public static final String OUT_OF_STOCK = "OUT_OF_STOCK";
    public static final String GIFT_UNAVAILABLE = "GIFT_UNAVAILABLE";
    public static final String TAX_ESTIMATED = "TAX_ESTIMATED";
    public static final String ADDRESS_REQUIRED = "ADDRESS_REQUIRED";
    /** 选了到店自提但现在不能自提；文案变体为 TradePricingFacts.Pickup 的原因码（cn-#144）。 */
    public static final String PICKUP_UNAVAILABLE = "PICKUP_UNAVAILABLE";
    /**
     * 有商品只能到店自提（生鲜，cn-#147），但选的是快递，或这一单不能自提；文案变体为不能自提的原因码，
     * 没有可自提的门店为 {@link #V_NO_STORE}，能自提（只是没选）时没有变体。
     */
    public static final String PICKUP_ONLY = "PICKUP_ONLY";

    /** 买家选了同城即时配送但这一单不能送（cn-#170）；变体为 {@code TradePricingFacts.Instant} 与 {@code InstantApi} 的原因码。 */
    public static final String INSTANT_UNAVAILABLE = "INSTANT_UNAVAILABLE";

    public static final String V_NO_STORE = "NO_STORE";
    /** 结算页补充：自提没有取货人姓名或手机号。 */
    public static final String PICKUP_CONTACT_REQUIRED = "PICKUP_CONTACT_REQUIRED";
    /** 结算页补充：行上的买家属性缺必选或已失效（提交时 TRADE_EXT_ATTR_REQUIRED / INVALID，变更 iteration-5 #410）。 */
    public static final String ATTR_REQUIRED = "ATTR_REQUIRED";
    /** 结算页补充：风控 BLOCK / 无人机验证的 CHALLENGE（阻断，但不在下面的计价阻断表里）。 */
    public static final String RISK_BLOCKED = "RISK_BLOCKED";

    public static final String RISK_CHALLENGE = "RISK_CHALLENGE";

    /** 文案变体（资源 key {@code price.warning.CODE.variant}）。 */
    public static final String V_NO_PRICE = "noPrice";

    public static final String V_MILITARY = "military";
    public static final String V_LIMITED = "limited";
    public static final String V_PER_ORDER = "perOrder";
    public static final String V_PER_CUSTOMER = "perCustomer";
    public static final String V_ORDER = "order";

    private static final Set<String> BLOCKING = Set.of(
            OFFER_UNAVAILABLE,
            GIFT_ONLY,
            SALE_MODE_UNSUPPORTED,
            LIMIT_EXCEEDED,
            SHIP_RESTRICTED,
            UNDELIVERABLE,
            ADDRESS_REQUIRED,
            ATTR_REQUIRED,
            PICKUP_UNAVAILABLE,
            PICKUP_ONLY,
            INSTANT_UNAVAILABLE,
            PICKUP_CONTACT_REQUIRED,
            SERVICE_NOT_AVAILABLE,
            SLOT_REQUIRED,
            "SLOT_TAKEN");

    private PriceWarnings() {}

    public static boolean isBlocking(String code) {
        return BLOCKING.contains(code);
    }

    /**
     * 按警告码构造（文案 key {@code price.warning.CODE}，阻断与否查本表）。文案在资源文件 i18n/messages.properties，
     * 接口层按请求 Locale 解析（提示文案 I18N，设计变更 iteration-4 #233）。参数不得含个人信息。
     */
    public static PriceWarning of(String code, String lineKey) {
        return keyed(code, lineKey, null, isBlocking(code));
    }

    /**
     * 同一警告码的另一种文案：key {@code price.warning.CODE.variant}（variant 用本类 {@code V_*} 常量，null 为默认文案），
     * 参数按位置对应 {0}、{1}…。不与 {@link #of} 同名：旧写法 {@code of(code, lineKey, "English")} 会编译失败而不是被当成变体。
     */
    public static PriceWarning variant(String code, String lineKey, String variant, Object... args) {
        return keyed(code, lineKey, variant, isBlocking(code), args);
    }

    /** 不在阻断表里、但需要指定是否阻断的警告（结算页补充的风控警告 RISK_BLOCKED / RISK_CHALLENGE）。 */
    public static PriceWarning keyed(String code, String lineKey, String variant, boolean blocking, Object... args) {
        return PriceWarning.keyed(code, lineKey, blocking, MessageText.of(PriceWarning.key(code, variant), args));
    }

    /** 来自其他模块的自由文案（无 key，原样展示；第二阶段由提供方改为原因码）。 */
    public static PriceWarning literal(String code, String lineKey, String message) {
        return new PriceWarning(code, lineKey, message, isBlocking(code));
    }

    /**
     * TRADE_SUBMIT_BLOCKED 的 details（计价流水线与结算页补充的阻断警告共用）：code、lineKey、reason（英文兜底，旧前端照常展示），
     * 警告带 key 时追加 reasonKey 与 reasonArgs，接口层按 Locale 解析后改写 reason（提示文案 I18N 第二阶段 · 交易，iteration-4 #291）。
     */
    public static Map<String, Object> blockedDetails(PriceWarning w) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", w.code());
        details.put("lineKey", w.lineKey() == null ? "" : w.lineKey());
        details.put("reason", w.message());
        if (w.messageKey() != null) {
            details.put("reasonKey", w.messageKey());
            details.put("reasonArgs", w.args());
        }
        return details;
    }

    public static Optional<PriceWarning> firstBlocking(List<PriceWarning> warnings) {
        return warnings.stream().filter(PriceWarning::blocking).findFirst();
    }
}
