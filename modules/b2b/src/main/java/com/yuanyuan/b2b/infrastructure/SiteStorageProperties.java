package com.yuanyuan.b2b.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 站点桶配置（shop.b2b.site-storage.*，环境变量 B2B_SITE_S3_*）。endpoint 为空 = 没配，发布不可用。
 *
 * @param prefix 环境前缀（staging/、prod/）；配了 endpoint 就必填，防止不同环境写到一起
 */
@ConfigurationProperties("shop.b2b.site-storage")
public record SiteStorageProperties(
        String endpoint, String region, String bucket, String prefix, String accessKey, String secretKey) {

    public SiteStorageProperties {
        region = blank(region) ? "auto" : region.strip();
        bucket = blank(bucket) ? "voyageseek-site" : bucket.strip();
        endpoint = blank(endpoint) ? "" : endpoint.strip();
        prefix = blank(prefix) ? "" : prefix.strip();
        accessKey = blank(accessKey) ? "" : accessKey.strip();
        secretKey = blank(secretKey) ? "" : secretKey.strip();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** 不输出密钥。 */
    @Override
    public String toString() {
        return "SiteStorageProperties[bucket=" + bucket + ", prefix=" + prefix + "]";
    }
}
