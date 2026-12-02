package com.yuanyuan.app.site;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 启动时执行 {@link SiteIdentityCheck}：所有单例（含 Flyway 迁移）就绪后、Web 服务开始接请求前运行，不通过则上下文启动失败。
 * web 与 worker 两种角色都执行。
 */
@Component
class SiteIdentityStartupCheck implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(SiteIdentityStartupCheck.class);

    private final Environment environment;
    private final BizIdentityApi identities;
    private final BizConfigRegistry spiBizConfig;
    private final SpiConnections connections;

    SiteIdentityStartupCheck(
            Environment environment,
            BizIdentityApi identities,
            BizConfigRegistry spiBizConfig,
            SpiConnections connections) {
        this.environment = environment;
        this.identities = identities;
        this.spiBizConfig = spiBizConfig;
        this.connections = connections;
    }

    @Override
    public void afterSingletonsInstantiated() {
        String site = SiteIdentity.code();
        List<SiteIdentityCheck.Identity> registered = identities.list().stream()
                .map(v -> new SiteIdentityCheck.Identity(v.code(), v.active()))
                .toList();
        List<String> violations = SiteIdentityCheck.violations(
                environment.getProperty("shop.biz.site-identity"),
                site,
                registered,
                spiBizConfig.current(),
                connections);
        if (!violations.isEmpty()) {
            throw new IllegalStateException(SiteIdentityCheck.describe(site, violations));
        }
        log.info("site identity {} checked: payment / logistics / tax bound for every active identity", site);
    }
}
