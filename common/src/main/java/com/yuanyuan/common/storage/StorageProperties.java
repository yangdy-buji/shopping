package com.yuanyuan.common.storage;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对象存储配置（shop.storage.s3.*）。
 *
 * @param endpoint 服务端访问的端点；为空用 AWS 默认（AWS 阶段）
 * @param publicEndpoint 浏览器可达的端点，用于预签名（本地为 http://localhost:9100）；为空同 endpoint
 * @param publicBaseUrl 对象公开访问前缀（AWS 阶段为 CloudFront 域名）；为空为 publicEndpoint/bucket
 * @param autoCreateBucket 启动时创建 bucket 并允许匿名读（仅本地与 dev）
 * @param connectTimeout 服务端操作的建连超时；为空 2 秒
 * @param socketTimeout 读写超时；为空 30 秒
 * @param apiCallAttemptTimeout 单次尝试总超时；为空 30 秒
 * @param apiCallTimeout 含 SDK 重试的总超时；为空 60 秒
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
        boolean autoCreateBucket,
        Duration connectTimeout,
        Duration socketTimeout,
        Duration apiCallAttemptTimeout,
        Duration apiCallTimeout) {

    public StorageProperties {
        region = region == null || region.isBlank() ? "us-east-1" : region;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
        socketTimeout = socketTimeout == null ? Duration.ofSeconds(30) : socketTimeout;
        apiCallAttemptTimeout = apiCallAttemptTimeout == null ? Duration.ofSeconds(30) : apiCallAttemptTimeout;
        apiCallTimeout = apiCallTimeout == null ? Duration.ofSeconds(60) : apiCallTimeout;
    }
}
