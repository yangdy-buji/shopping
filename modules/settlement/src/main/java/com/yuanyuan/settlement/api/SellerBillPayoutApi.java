package com.yuanyuan.settlement.api;

/** 结算单经渠道转账（资金与结算 §4.1，iteration-5 #1068）。会访问渠道，不能在事务里调用。调用方：web-admin。 */
public interface SellerBillPayoutApi {

    /**
     * 把待付款的结算单转到商家的渠道账户；转账中的单再调用即向渠道核对。
     *
     * @return status 为 PAYING 表示已转出、正在入账或结果待核对；CREATED 且 payoutError 有值表示渠道拒绝，可再试
     */
    SellerSettlementApi.BillView payBill(String billNo, long operatorId);
}
