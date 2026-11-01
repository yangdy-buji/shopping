package com.yuanyuan.trade.domain;

import com.yuanyuan.pricing.core.PriceWarning;
import java.util.List;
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
    public static final String OUT_OF_STOCK = "OUT_OF_STOCK";
    public static final String GIFT_UNAVAILABLE = "GIFT_UNAVAILABLE";
    public static final String TAX_ESTIMATED = "TAX_ESTIMATED";
    public static final String ADDRESS_REQUIRED = "ADDRESS_REQUIRED";

    private static final Set<String> BLOCKING = Set.of(
            OFFER_UNAVAILABLE,
            GIFT_ONLY,
            SALE_MODE_UNSUPPORTED,
            LIMIT_EXCEEDED,
            SHIP_RESTRICTED,
            UNDELIVERABLE,
            ADDRESS_REQUIRED,
            "SERVICE_NOT_AVAILABLE",
            "SLOT_REQUIRED",
            "SLOT_TAKEN");

    private PriceWarnings() {}

    public static boolean isBlocking(String code) {
        return BLOCKING.contains(code);
    }

    public static PriceWarning of(String code, String lineKey, String message) {
        return new PriceWarning(code, lineKey, message, isBlocking(code));
    }

    public static Optional<PriceWarning> firstBlocking(List<PriceWarning> warnings) {
        return warnings.stream().filter(PriceWarning::blocking).findFirst();
    }
}
