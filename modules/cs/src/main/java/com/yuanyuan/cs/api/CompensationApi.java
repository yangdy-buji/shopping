package com.yuanyuan.cs.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;

/**
 * 内部调用（客服 §4 CompensationApi；调用方：售后）。一期不开放平台介入，售后裁决附带赔付在二期 arbitrate 中使用；接口先定义（迭代 3 新增，实现随切片 5）。
 */
public interface CompensationApi {

    /** 裁决附带赔付；幂等键 AFTERSALE_ARBITRATION + aftersaleNo；返回赔付单号，审批与发放在客服域完成。 */
    String createFromArbitration(ArbitrationCompensationCommand cmd);

    record ArbitrationCompensationCommand(
            String aftersaleNo,
            String orderNo,
            long userId,
            long sellerId,
            CompensationType type,
            Money baseAmount,
            BigDecimal multiple,
            Money amount,
            PayoutMethod payoutMethod,
            long operatorId) {}
}
