package com.yuanyuan.common.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对象存储配置（shop.storage.s3.*）。
 *
 * @param endpoint 服务端访问的端点；为空用 AWS 默认（AWS 阶段）
 * @param publicEndpoint 浏览器可达的端点，用于预签名（本地为 http://localhost:9100）；为空同 endpoint
 * @param publicBaseUrl 对象公开访问前缀（AWS 阶段为 CloudFront 域名）；为空为 publicEndpoint/bucket
 * @param autoCreateBucket 启动时创建 bucket 并允许匿名读（仅本地与 dev）
 */
@ConfigurationProperties("shop.storage.s3")
public record StorageProperties(
        String endpoint,
        String publicEndpoint,
        String publicBaseUrl,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        boolean pathStyle,
        boolean autoCreateBucket) {

    public StorageProperties {
        region = region == null || region.isBlank() ? "us-east-1" : region;
    }
}
