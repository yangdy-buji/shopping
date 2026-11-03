package com.yuanyuan.payment.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.PaymentError;

/**
 * 资金操作双人复核（支付“安全与对账”§资金操作复核：线下退款、对账差异手工处置、接受拒付须双人复核，复核人 ≠ 发起人）。
 * 各业务表用自己的发起人 / 复核人列记录，本类只做统一校验（切片 P，变更 iteration-4 #362）。
 */
public final class DualControl {

    private DualControl() {}

    /**
     * @param requestedBy 发起人；为空表示尚未发起
     * @throws BizException PAY_REVIEW_REQUIRED：尚未发起，或复核人就是发起人
     */
    public static void requireReviewer(Long requestedBy, long reviewerId) {
        if (requestedBy == null || requestedBy == reviewerId) {
            throw new BizException(PaymentError.PAY_REVIEW_REQUIRED);
        }
    }
}
