package com.yuanyuan.channel.open.infrastructure;

import com.yuanyuan.channel.open.api.SiteDeployApi;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 站点构建触发装配：shop.channel.site-deploy.hooks.voyageseek（环境变量 SITE_DEPLOY_HOOK_VOYAGESEEK），为空即不可用。 */
@Configuration(proxyBeanMethods = false)
class SiteDeployConfiguration {

    @Bean
    SiteDeployApi siteDeployApi(
            @Value("${shop.channel.site-deploy.hooks.voyageseek:}") String hook,
            @Value("${shop.channel.site-deploy.connect-timeout:PT2S}") Duration connectTimeout,
            @Value("${shop.channel.site-deploy.timeout:PT5S}") Duration timeout) {
        return new PagesDeployHookClient(hook, connectTimeout, timeout);
    }
}
