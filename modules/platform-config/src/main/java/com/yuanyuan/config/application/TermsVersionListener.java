package com.yuanyuan.config.application;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.events.search.CmsPagePublished;
import java.time.Instant;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Terms of Use 新版生效时更新 site.legal.terms-version（变更 iteration-5 #524）：注册与下单按这个版本记录买家接受的条款，原来要运营记得手改，
 * 政策页进 CMS 后由发布驱动。定时版本等到点通告时才改（生效前下单接受的仍是旧条款）。只前进不后退：重投或旧版本的事件不会把版本改回去。
 */
@Component
class TermsVersionListener {

    private static final Logger log = LoggerFactory.getLogger(TermsVersionListener.class);
    static final String TERMS_SLUG = "terms";
    static final String KEY = "site.legal.terms-version";
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final long SYSTEM_OPERATOR = 0L;

    private final ConfigAdminApi configs;

    TermsVersionListener(ConfigAdminApi configs) {
        this.configs = configs;
    }

    @ApplicationModuleListener
    void on(CmsPagePublished e) {
        if (!TERMS_SLUG.equals(e.slug()) || e.effectiveAt().isAfter(e.occurredAt())) {
            return;
        }
        apply(e.effectiveAt());
    }

    void apply(Instant effectiveAt) {
        String version = effectiveAt.atZone(BUSINESS_ZONE).toLocalDate().toString();
        configs.listConfigs().stream()
                .filter(c -> KEY.equals(c.key()))
                .findFirst()
                .filter(c -> c.value() == null || c.value().compareTo(version) < 0)
                .ifPresent(c -> {
                    configs.updateConfig(
                            new ConfigAdminApi.UpdateConfigCommand(KEY, version, c.version(), SYSTEM_OPERATOR));
                    log.info("terms version updated: version={}", version);
                });
    }
}
