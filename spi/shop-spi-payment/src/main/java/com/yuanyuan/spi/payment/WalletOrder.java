package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;

/**
 * @param status 渠道订单状态原文
 * @param approved 买家已批准、尚未扣款
 * @param approveUrl 批准页地址；已批准后为空
 * @param payer 付款人身份（批准后才有），不含姓名与邮箱
 */
public record WalletOrder(
        String channelOrderId,
        String status,
        boolean approved,
        Money amount,
        String payerBinding,
        String approveUrl,
        MethodPreview payer) {}
