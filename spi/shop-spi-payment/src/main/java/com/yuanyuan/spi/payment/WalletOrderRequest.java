package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;

/**
 * @param requestId 幂等键（PayPal-Request-Id）
 * @param payerBinding 绑定付款方的不透明标识（平台计算的 HMAC，不含个人信息），写入渠道订单，扣款前核对
 * @param returnUrl 跳转式批准完成后的回跳地址（可空）
 */
public record WalletOrderRequest(
        String requestId, Money amount, String payerBinding, String description, String returnUrl, String cancelUrl) {}
