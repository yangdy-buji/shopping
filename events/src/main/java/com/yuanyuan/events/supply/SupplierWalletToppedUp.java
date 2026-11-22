package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 供应商预充值到账（S9：余额流水同步发现新的 RECHARGE 流水时发布，每条流水一次）。消费方：结算（借 SUPPLIER_PREPAID、贷 PLATFORM_BANK，
 * 用户 2026-11-21 决定 S9-2）。bizNo = connectionId + ":" + extTxnId。
 *
 * @param amount 充值金额（正数）
 * @param bizCode 与订单无关，取供应链身份 dropship.self.vsmall.2c
 */
public record SupplierWalletToppedUp(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long supplierId,
        String connectionId,
        String extTxnId,
        Money amount,
        Instant toppedUpAt,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierWalletToppedUp {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
