package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 一笔渠道余额交易。
 *
 * @param type CHARGE / REFUND / DISPUTE / PAYOUT / SELLER_TRANSFER（转给商家与撤回，契约 1.4）/ ADJUSTMENT
 * @param gross 带符号：流入为正、流出为负
 * @param fee 手续费（正 = 平台付出，负 = 退回）
 */
public record SettlementLine(
        String channelRef,
        String balanceTxnId,
        String type,
        Money gross,
        Money fee,
        Money net,
        Instant occurredAt,
        String reportingCategory,
        String channelPaymentId) {}
