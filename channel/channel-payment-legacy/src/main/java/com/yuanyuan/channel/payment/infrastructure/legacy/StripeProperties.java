package com.yuanyuan.channel.payment.infrastructure.legacy;

/**
 * Stripe 配置（shop.channel.stripe.*）。密钥只来自环境变量 / Secrets Manager，只在本模块读取（总纲“渠道密钥只有该模块能读取”）。
 *
 * @param baseUrl dev / 测试为 stripe-mock，生产为 https://api.stripe.com
 * @param webhookSecret endpoint secret（whsec_…）；为空时拒绝全部 webhook
 * @param returnUrl 跳转类支付方式确认后的回跳地址（卡与钱包不需要），可空
 */
record StripeProperties(
        String apiKey,
        String baseUrl,
        String webhookSecret,
        int connectTimeoutMs,
        int readTimeoutMs,
        int maxNetworkRetries,
        long webhookToleranceSeconds,
        String returnUrl) {}
