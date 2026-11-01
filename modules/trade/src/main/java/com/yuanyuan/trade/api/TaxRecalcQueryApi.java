package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;

/**
 * 管理后台：降级估算税的补算差异（决定 #2：Stripe Tax 不可用时按州基础税率收单并打标，事后用 Stripe Tax 重算对账；切片 5 追加，变更 #101）。
 * 调用方 web-admin（权限 settlement:read）。只读；补算不改订单已付金额与账本，差额由平台承担。
 */
public interface TaxRecalcQueryApi {

    PageResult<TaxRecalcView> list(TaxRecalcQuery query);

    /** 按同一条件汇总（报表表头）：笔数、待补算笔数、已重算笔数，以及已重算行的估算合计、重算合计与差异合计。 */
    TaxRecalcSummary summary(TaxRecalcQuery query);

    /**
     * @param status PENDING / QUOTED / COMMITTED，空为全部
     * @param state 收货州（两位代码），空为全部
     * @param paidFrom 支付时间下限（含）；paidTo 上限（不含）
     * @param page summary 忽略分页
     */
    record TaxRecalcQuery(
            String status, String orderNo, String state, Instant paidFrom, Instant paidTo, PageQuery page) {}

    /**
     * @param status PENDING（等 Stripe Tax 可用）/ QUOTED（已重算、提交税务交易待重试）/ COMMITTED（已提交）
     * @param estimatedTax 下单时备用税率估算的税额（行税 + 运费税）
     * @param engineTax Stripe Tax 重算的税额；未重算为空
     * @param difference (重算税 + 重算州规定费用) − (估算税 + 估算州规定费用)：正数为少收（平台承担），负数为多收；未重算为空
     */
    record TaxRecalcView(
            String orderNo,
            String parentOrderNo,
            String shipToState,
            String status,
            Money estimatedTax,
            Money estimatedRegulatoryFee,
            Money engineTax,
            Money engineRegulatoryFee,
            Money difference,
            String calculationId,
            int attempts,
            String lastError,
            Instant paidAt,
            Instant quotedAt,
            Instant committedAt) {}

    /** 金额合计只含已重算（QUOTED / COMMITTED）的行。 */
    record TaxRecalcSummary(
            long count,
            long pending,
            long recalculated,
            Money estimatedTotal,
            Money engineTotal,
            Money differenceTotal) {}
}
