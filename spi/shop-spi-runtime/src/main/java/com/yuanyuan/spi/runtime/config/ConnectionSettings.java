package com.yuanyuan.spi.runtime.config;

import com.yuanyuan.spi.ConnectionRef;
import java.util.Map;

/**
 * 一个连接（{@code shop.biz.connections.<连接 id>}）：属于哪个提供方、沙箱还是生产、凭证引用、账号标识与连接级参数。
 * 环境取值以 {@link ConnectionRef.Environment} 为准（规范页示例里的 PRODUCTION 在代码里是 LIVE，平台 SPI 计划波次 5「连接与凭证」）。
 *
 * @param credentialRef 连接的主凭证引用（{@code env:} / {@code secret:}），没有单独配置的凭证名都取它
 * @param credentials 按名称的凭证引用（如 PayPal 的 client-id、client-secret）
 * @param settings 连接级参数；业务身份上的同名参数覆盖它
 */
public record ConnectionSettings(
        String provider,
        ConnectionRef.Environment environment,
        String credentialRef,
        Map<String, String> credentials,
        String accountRef,
        Map<String, String> settings) {

    public ConnectionSettings {
        environment = environment == null ? ConnectionRef.Environment.SANDBOX : environment;
        credentials = credentials == null ? Map.of() : Map.copyOf(credentials);
        settings = settings == null ? Map.of() : Map.copyOf(settings);
        accountRef = accountRef == null ? "" : accountRef;
    }
}
