package com.yuanyuan.app.site;

import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.payment.api.PaymentRouteSiteApi;
import com.yuanyuan.user.api.AuditApi;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * site-init 角色（中国站设计 §5.4 第 3 条，变更 cn-#25）：照 migrate / staff-import 的写法，上下文启动后执行 {@link SiteInitService} 并退出
 * （成功 0，失败 1）。由 {@code scripts/cn/init-site.sh} 在迁移之后、web / worker 之前调用；重复运行无副作用。
 */
@Configuration(proxyBeanMethods = false)
@Profile("site-init")
@EnableConfigurationProperties(SiteInitProperties.class)
class SiteInitRunner {

    private static final Logger log = LoggerFactory.getLogger(SiteInitRunner.class);

    @Bean
    SiteInitService siteInitService(
            BizIdentityApi identities,
            ConfigAdminApi config,
            AuditApi audit,
            TransactionTemplate tx,
            SiteInitProperties props,
            PaymentRouteSiteApi routes,
            com.yuanyuan.inventory.api.SourcingSiteApi sourcing,
            com.yuanyuan.search.api.CmsPageApi cms) {
        return new SiteInitService(identities, config, audit, tx, props, routes, sourcing, cms);
    }

    @Bean
    ApplicationRunner siteInit(
            ConfigurableApplicationContext context, SiteInitService service, SiteInitProperties props) {
        return (ApplicationArguments args) -> {
            int code = 0;
            try {
                List<String> done = service.run();
                log.info(
                        "site-init {}: {}",
                        SiteIdentity.code(),
                        done.isEmpty() ? "already initialized, nothing to do" : String.join("; ", done));
            } catch (RuntimeException e) {
                log.error("site-init {} failed", SiteIdentity.code(), e);
                code = 1;
                if (!props.exit()) {
                    throw e;
                }
            }
            if (props.exit()) {
                int exitCode = code;
                System.exit(SpringApplication.exit(context, () -> exitCode));
            }
        };
    }
}
