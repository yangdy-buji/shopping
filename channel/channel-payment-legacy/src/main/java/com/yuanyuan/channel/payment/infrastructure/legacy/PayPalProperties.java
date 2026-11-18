package com.yuanyuan.channel.payment.infrastructure.legacy;

import java.util.List;

/**
 * PayPal 配置（shop.channel.paypal.*，迭代 5 切片 5E）。密钥只来自环境变量 / Secrets Manager，只在本模块读取。
 *
 * @param baseUrl REST 地址：生产 https://api-m.paypal.com，沙箱 https://api-m.sandbox.paypal.com，dev / staging 为 paypal-mock
 * @param clientId REST 应用 Client ID（公开值，前端 JS SDK 也用）
 * @param clientSecret REST 应用 Secret（密钥）
 * @param webhookId 在 PayPal 开发者后台创建 webhook 时得到的 ID（验签需要）；为空时拒绝全部 webhook
 * @param webhookVerification api（POST /v1/notifications/verify-webhook-signature，PayPal 推荐，默认）| cert（下载 PAYPAL-CERT-URL 证书本地验签）
 * @param certHosts cert 模式允许的证书下载主机（防伪造与 SSRF），只接受 https
 * @param certTrustPem cert 模式额外的信任锚（PEM，测试 / 自建 CA 用）；为空时只用 JDK 默认信任库
 * @param environment 前端用的环境标记：live / sandbox / mock（为空时按 baseUrl 推断）
 * @param brandName 批准页上显示的商家名
 */
record PayPalProperties(
        String baseUrl,
        String clientId,
        String clientSecret,
        String webhookId,
        String webhookVerification,
        List<String> certHosts,
        String certTrustPem,
        String environment,
        String brandName,
        int connectTimeoutMs,
        int readTimeoutMs) {

    static final List<String> DEFAULT_CERT_HOSTS =
            List.of("api.paypal.com", "api-m.paypal.com", "api.sandbox.paypal.com", "api-m.sandbox.paypal.com");

    boolean configured() {
        return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank();
    }

    boolean certMode() {
        return "cert".equalsIgnoreCase(webhookVerification);
    }

    /** live / sandbox / mock：显式配置优先，否则按 baseUrl 推断（不是 PayPal 域名的一律视为 mock）。 */
    String resolvedEnvironment() {
        if (environment != null && !environment.isBlank()) {
            return environment.trim().toLowerCase(java.util.Locale.ROOT);
        }
        String u = baseUrl == null ? "" : baseUrl.toLowerCase(java.util.Locale.ROOT);
        if (u.contains("sandbox.paypal.com")) {
            return "sandbox";
        }
        if (u.contains("paypal.com")) {
            return "live";
        }
        return "mock";
    }
}
