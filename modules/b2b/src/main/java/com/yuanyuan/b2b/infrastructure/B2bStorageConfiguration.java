package com.yuanyuan.b2b.infrastructure;

import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SiteStorageException;
import com.yuanyuan.common.storage.S3ObjectStorage;
import com.yuanyuan.common.storage.StorageProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 站点桶与站点版本探测的装配。没配端点时发布不可用，不影响启动；配了端点而前缀或密钥为空则启动失败。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SiteStorageProperties.class)
class B2bStorageConfiguration {

    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*/");

    @Bean
    SiteStorage b2bSiteStorage(SiteStorageProperties props, Clock clock) {
        return create(props, clock);
    }

    @Bean
    SiteBuildInfoClient siteBuildInfoClient(@Value("${shop.b2b.site-url:}") String siteUrl) {
        return new SiteBuildInfoClient(siteUrl, Duration.ofSeconds(5));
    }

    static SiteStorage create(SiteStorageProperties p, Clock clock) {
        if (p.endpoint().isEmpty()) {
            return new Unconfigured();
        }
        String prefix = p.prefix().endsWith("/") ? p.prefix() : p.prefix() + "/";
        if (!PREFIX.matcher(prefix).matches()) {
            throw new IllegalStateException(
                    "shop.b2b.site-storage.prefix (B2B_SITE_S3_PREFIX) must be set, e.g. staging/ or prod/");
        }
        if (p.accessKey().isEmpty() || p.secretKey().isEmpty()) {
            throw new IllegalStateException(
                    "shop.b2b.site-storage.access-key and secret-key must be set when the endpoint is set");
        }
        StorageProperties s3 = new StorageProperties(
                p.endpoint(),
                null,
                null,
                p.region(),
                p.bucket(),
                p.accessKey(),
                p.secretKey(),
                true,
                false,
                Duration.ofSeconds(2),
                Duration.ofSeconds(20),
                Duration.ofSeconds(30),
                Duration.ofSeconds(60));
        return new R2SiteStorage(new S3ObjectStorage(s3, clock), prefix);
    }

    private static final class Unconfigured implements SiteStorage {

        @Override
        public boolean available() {
            return false;
        }

        @Override
        public String fullKey(String key) {
            throw notConfigured();
        }

        @Override
        public boolean putIfAbsent(String key, String contentType, Supplier<byte[]> bytes) {
            throw notConfigured();
        }

        @Override
        public void put(String key, String contentType, byte[] bytes) {
            throw notConfigured();
        }

        @Override
        public Optional<byte[]> get(String key) {
            throw notConfigured();
        }

        private static SiteStorageException notConfigured() {
            return new SiteStorageException("not configured");
        }
    }
}
