package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import java.util.List;

/**
 * 拒付败诉在各子单上的拆分（交易拒付台账 trade_order_dispute；变更 iteration-4 #47 修订）。调用方：结算（DISPUTE_LOSS 冲回 SALES_TAX_PAYABLE）。
 * 按子单剩余额（实付 − 已退、税 − 已退税）拆分；交易已结案时读台账，否则用同一函数现算，与交易提交给税务引擎的冲回逐分一致。
 */
public interface DisputeLossQueryApi {

    /**
     * @param amount 拒付金额
     * @return 父单下各已付子单分到的税与州规定费用之和；没有已付子单或子单已全额退款时为 0
     */
    Money lostTax(String disputeNo, String parentOrderNo, Money amount);

    /** 父单下各已付子单分到的拒付金额（与 {@link #lostTax} 同一拆分）；没有可分的为空。 */
    List<LostPart> lostParts(String disputeNo, String parentOrderNo, Money amount);

    /** @param tax amount 中的税与州规定费用 */
    record LostPart(String orderNo, Money amount, Money tax) {}
}
