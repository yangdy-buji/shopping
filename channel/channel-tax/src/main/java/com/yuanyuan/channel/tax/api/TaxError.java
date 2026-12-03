package com.yuanyuan.channel.tax.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 税务渠道错误码（前缀 CHANNEL_，渠道模块共用）。设计未列具体码，按需最小集（变更 #20）。 */
public enum TaxError implements ErrorCode {
    /** 引擎不可用且降级被关闭（功能开关）或收货州不在备用税率表中。 */
    CHANNEL_TAX_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "We couldn't calculate tax right now. Please try again."),
    /** 引擎拒绝收货地址（无法定位税区）。 */
    CHANNEL_TAX_ADDRESS_INVALID(ErrorCategory.INVALID_ARGUMENT, "We couldn't calculate tax for this address."),
    /** commit 的计算已过期或不存在（补算任务据此重新 quote）。 */
    CHANNEL_TAX_CALCULATION_EXPIRED(ErrorCategory.CONFLICT, "The tax calculation has expired."),
    /** 冲回请求与已提交的税务交易不符（行不存在、金额超出），重试无效，需人工处理（切片 2 追加）。 */
    CHANNEL_TAX_REVERSE_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "The tax reversal does not match the committed transaction."),
    /** 价内含税（中国站 cn-#37）：商品的税码或运费没有配置税率，不能结算（税率表 tax.cn-inclusive.rates，不设缺省值）。 */
    CHANNEL_TAX_RATE_MISSING(
            ErrorCategory.INVALID_ARGUMENT, "This item can't be checked out yet. Please try again later.");

    private final ErrorCategory category;
    private final String message;

    TaxError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return message;
    }
}
