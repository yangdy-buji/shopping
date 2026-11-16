package com.yuanyuan.user.application;

import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 启动后把权限目录登记到 Passport（变更 5-#785，规格 §6.2、§8 第 2 步）：只在 PASSPORT 模式或 {@code shop.passport.catalog-sync=true}
 * （切换前先把目录送进 Passport）时登记；LOCAL 且未开 catalog-sync 时什么都不做，不访问 Passport（Review Focus 4）。
 *
 * <p>在应用就绪后另起虚拟线程执行，不拖慢就绪；失败只记 WARN，不阻止启动（下次启动或下次发布再登记，同一版本 Passport 不做改动）。
 * 只在 web 角色执行（与 {@code UserStartup} 同步本地 permission 表一致）。
 */
@Component
@Profile("web")
class CatalogRegistration {

    private static final Logger log = LoggerFactory.getLogger(CatalogRegistration.class);

    private final PassportApi passport;
    private final PassportProperties props;
    private final StaffAuthProperties auth;
    private final String buildVersion;
    private final String buildCommit;

    CatalogRegistration(
            PassportApi passport,
            PassportProperties props,
            StaffAuthProperties auth,
            @Value("${shop.build.version:}") String buildVersion,
            @Value("${shop.build.commit:}") String buildCommit) {
        this.passport = passport;
        this.props = props;
        this.auth = auth;
        this.buildVersion = buildVersion;
        this.buildCommit = buildCommit;
    }

    boolean enabled() {
        return auth.staffMode() == StaffMode.PASSPORT || props.catalogSync();
    }

    @EventListener(ApplicationReadyEvent.class)
    void onReady() {
        if (!enabled()) {
            return;
        }
        Thread.ofVirtual().name("passport-catalog-registration").start(this::register);
    }

    void register() {
        String version = PassportCatalog.version(auth.staffMode(), buildVersion, buildCommit);
        try {
            passport.registerCatalog(version);
            log.info("passport permission catalog registered: app={} version={}", props.appKey(), version);
        } catch (PassportCallException e) {
            log.warn(
                    "passport permission catalog registration failed: app={} version={} status={} error={}",
                    props.appKey(),
                    version,
                    e.status(),
                    e.error());
        } catch (RuntimeException e) {
            log.warn(
                    "passport permission catalog registration failed: app={} version={} cause={}",
                    props.appKey(),
                    version,
                    e.getClass().getSimpleName());
        }
    }
}
