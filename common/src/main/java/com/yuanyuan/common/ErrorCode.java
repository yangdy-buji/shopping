package com.yuanyuan.common;

/**
 * 已登记的错误码。各模块用 enum 实现本接口集中登记错误码（如 {@code TradeError}），码值以模块前缀开头，
 * 前缀须在 {@link ErrorCodePrefix} 中登记（总纲 §11“错误”）。CI 中的 ErrorCodeRegistryTest 校验前缀与唯一性。
 */
public interface ErrorCode {

    /** 错误码，如 TRADE_PRICE_CHANGED。enum 实现时默认取枚举名。 */
    String code();

    ErrorCategory category();

    /** 默认英文提示（可直接展示给用户）。 */
    String defaultMessage();
}
