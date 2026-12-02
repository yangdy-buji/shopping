package com.yuanyuan.channel.payment.application;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import java.util.List;

/**
 * 支付的业务身份与连接（平台 SPI 计划 M5 步骤 5、8）。
 *
 * <ul>
 *   <li>站点身份：门面签名不带身份时用 {@code shop.biz.site-identity}（启动时写入 {@code SiteIdentity}，美国站 {@code vsmall.2c}，实体所属的站点，不是缺省成根身份）
 *   <li>身份允许的提供方：{@code capabilities.payment.providers}（沿身份链取）；{@code provider_route} 只在这个范围内选（M5-2）
 *   <li>新建支付的连接：身份上 {@code capabilities.payment.settings.<code>.connection}，没有时用 {@code shop.biz.default-connections.payment.<code>}
 * </ul>
 */
final class PaymentConnectionResolver {

    static final String CAPABILITY = "payment";

    private final BizConfigRegistry config;
    private final SpiConnections connections;
    private final String siteIdentity;

    PaymentConnectionResolver(BizConfigRegistry config, SpiConnections connections, String siteIdentity) {
        this.config = config;
        this.connections = connections;
        this.siteIdentity = siteIdentity;
    }

    BizContext site() {
        return BizContext.of(siteIdentity);
    }

    /** 命令带的业务身份；空时站点身份。 */
    BizContext biz(String bizCode) {
        return bizCode == null || bizCode.isBlank() ? site() : BizContext.of(bizCode);
    }

    String siteIdentity() {
        return siteIdentity;
    }

    /** 站点身份允许的提供方。 */
    List<String> allowedProviders() {
        return config.config(siteIdentity).getStringList("capabilities", CAPABILITY, "providers");
    }

    boolean allowed(String provider) {
        return allowedProviders().contains(provider);
    }

    /** 站点身份新建支付用的连接 id。 */
    String connectionFor(String provider) {
        Object c = config.config(siteIdentity)
                .getMap("capabilities", CAPABILITY, "settings", provider)
                .get("connection");
        return c instanceof String s && !s.isBlank() ? s : defaultConnection(provider);
    }

    /** 提供方的默认连接（迁移前由旧实现建的单、旧 webhook 路径都按它定向）。 */
    String defaultConnection(String provider) {
        return connections.defaultConnectionId(CAPABILITY, provider);
    }

    /** 某提供方已配置的连接（对账、补拉逐个连接调用）。 */
    List<String> connectionsOf(String provider) {
        List<String> ids = connections.ofProvider(provider);
        return ids.isEmpty() ? List.of(defaultConnection(provider)) : ids;
    }
}
