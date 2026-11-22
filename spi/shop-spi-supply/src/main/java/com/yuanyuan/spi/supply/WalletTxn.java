package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 一条供应商余额流水（平台 SPI S9）。
 *
 * @param extTxnId 供应商流水号，同一流水多次查询必须相同（平台按它去重）
 * @param type 类型
 * @param amount 带符号金额：入账为正、扣款为负
 * @param balanceAfter 发生后余额（供应商不给时为 null）
 * @param eventTime 发生时间
 * @param refOrder 关联的供应商订单 id 或平台采购单号（没有为空串）
 * @param refClaim 关联的供应商索赔单 id 或平台索赔单号（没有为空串）
 */
public record WalletTxn(
        String extTxnId,
        WalletTxnType type,
        Money amount,
        Money balanceAfter,
        Instant eventTime,
        String refOrder,
        String refClaim) {
    public WalletTxn {
        Models.text(extTxnId, "walletTxn.extTxnId");
        Models.required(type, "walletTxn.type");
        Models.required(amount, "walletTxn.amount");
        Models.required(eventTime, "walletTxn.eventTime");
        refOrder = Models.orEmpty(refOrder);
        refClaim = Models.orEmpty(refClaim);
    }
}
