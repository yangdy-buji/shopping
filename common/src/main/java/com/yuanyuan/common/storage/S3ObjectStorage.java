package com.yuanyuan.common.storage;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * S3 实现（AWS SDK v2）。预签名不走网络；签名包含 host，所以预签名用浏览器可达的公网端点（public-endpoint），
 * 服务端自身的操作（初始化 bucket）用内部端点（endpoint，compose 中为 http://minio:9000）。
 * 未配置 access-key 时用默认凭证链（AWS 阶段为 ECS 任务角色）。
 */
public class S3ObjectStorage implements ObjectStorage {

    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorage.class);

    private final StorageProperties props;
    private final S3Presigner presigner;
    private final Clock clock;
    private volatile S3Client client;

    public S3ObjectStorage(StorageProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
        S3Presigner.Builder b = S3Presigner.builder()
                .region(Region.of(props.region()))
                .credentialsProvider(credentials(props))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(props.pathStyle())
                        .build());
        String endpoint =
                props.publicEndpoint() == null || props.publicEndpoint().isBlank()
                        ? props.endpoint()
                        : props.publicEndpoint();
        if (endpoint != null && !endpoint.isBlank()) {
            b.endpointOverride(URI.create(endpoint));
        }
        this.presigner = b.build();
    }

    @Override
    public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
        PresignedPutObjectRequest r = presigner.presignPutObject(p -> p.signatureDuration(ttl)
                .putObjectRequest(o -> o.bucket(props.bucket())
                        .key(key)
                        .contentType(contentType)
                        .contentLength(contentLength)));
        return new PresignedPut(r.url().toString(), clock.instant().plus(ttl));
    }

    @Override
    public PresignedGet presignGet(String key, Duration ttl) {
        Duration d =
                ttl == null || ttl.compareTo(MAX_GET_TTL) > 0 || ttl.isNegative() || ttl.isZero() ? MAX_GET_TTL : ttl;
        PresignedGetObjectRequest r = presigner.presignGetObject(p -> p.signatureDuration(d)
                .getObjectRequest(o -> o.bucket(props.bucket()).key(key)));
        return new PresignedGet(r.url().toString(), clock.instant().plus(d));
    }

    @Override
    public void put(String key, String contentType, byte[] content) {
        client().putObject(
                        o -> o.bucket(props.bucket())
                                .key(key)
                                .contentType(contentType)
                                .contentLength((long) content.length),
                        RequestBody.fromBytes(content));
    }

    @Override
    public boolean exists(String key) {
        try {
            client().headObject(h -> h.bucket(props.bucket()).key(key));
            return true;
        } catch (software.amazon.awssdk.services.s3.model.NoSuchKeyException e) {
            return false;
        }
    }

    @Override
    public void delete(String key) {
        client().deleteObject(d -> d.bucket(props.bucket()).key(key));
    }

    @Override
    public java.util.Optional<byte[]> get(String key, long maxBytes) {
        try {
            long size =
                    client().headObject(h -> h.bucket(props.bucket()).key(key)).contentLength();
            if (size > maxBytes) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(
                    client().getObjectAsBytes(g -> g.bucket(props.bucket()).key(key))
                            .asByteArray());
        } catch (software.amazon.awssdk.services.s3.model.NoSuchKeyException e) {
            return java.util.Optional.empty();
        } catch (software.amazon.awssdk.services.s3.model.S3Exception e) {
            if (e.statusCode() == 404) {
                return java.util.Optional.empty();
            }
            throw e;
        }
    }

    /** 服务端操作用的客户端（内部端点），首次使用时创建并复用。 */
    private S3Client client() {
        S3Client c = client;
        if (c == null) {
            synchronized (this) {
                if (client == null) {
                    client = newClient();
                }
                c = client;
            }
        }
        return c;
    }

    private S3Client newClient() {
        S3ClientBuilder b = S3Client.builder()
                .region(Region.of(props.region()))
                .credentialsProvider(credentials(props))
                .httpClient(UrlConnectionHttpClient.builder()
                        .connectionTimeout(props.connectTimeout())
                        .socketTimeout(props.socketTimeout())
                        .build())
                .overrideConfiguration(o ->
                        o.apiCallAttemptTimeout(props.apiCallAttemptTimeout()).apiCallTimeout(props.apiCallTimeout()))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(props.pathStyle())
                        .build());
        if (props.endpoint() != null && !props.endpoint().isBlank()) {
            b.endpointOverride(URI.create(props.endpoint()));
        }
        return b.build();
    }

    @Override
    public String publicUrl(String key) {
        String base = props.publicBaseUrl();
        if (base == null || base.isBlank()) {
            base = trimSlash(props.publicEndpoint()) + "/" + props.bucket();
        }
        return trimSlash(base) + "/" + key;
    }

    /**
     * 本地与 dev / staging：bucket 不存在时创建；每次启动都幂等地写入桶策略——只允许匿名读公开前缀（商品图片），
     * 售后凭证等私有前缀只能经签名 GET 访问（迭代 4 #121：已存在的桶原先是整桶公开读，部署新版本即收紧，旧对象同时变为私有）。
     * AWS 阶段由 Terraform 建桶与策略，关闭此开关。
     */
    public boolean ensureBucket() {
        try (S3Client s3 = newClient()) {
            boolean exists;
            try {
                s3.headBucket(h -> h.bucket(props.bucket()));
                exists = true;
            } catch (NoSuchBucketException e) {
                exists = false;
            }
            if (!exists) {
                s3.createBucket(c -> c.bucket(props.bucket()));
                log.info("created object storage bucket {}", props.bucket());
            }
            s3.putBucketPolicy(p -> p.bucket(props.bucket()).policy(publicReadPolicy(props.bucket())));
            return true;
        } catch (RuntimeException e) {
            // 本地依赖未启动时不阻断应用启动；上传时再报错
            log.warn("object storage bucket check failed: {}", e.toString());
            return false;
        }
    }

    /** 匿名只读公开前缀（PUBLIC_PREFIXES）；不允许列目录、不覆盖私有前缀。 */
    static String publicReadPolicy(String bucket) {
        String resources = PUBLIC_PREFIXES.stream()
                .map(p -> "\"arn:aws:s3:::" + bucket + "/" + p + "*\"")
                .collect(java.util.stream.Collectors.joining(","));
        return """
                {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},\
                "Action":["s3:GetObject"],"Resource":[%s]}]}""".formatted(resources);
    }

    private static AwsCredentialsProvider credentials(StorageProperties p) {
        if (p.accessKey() == null || p.accessKey().isBlank()) {
            return DefaultCredentialsProvider.builder().build();
        }
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(p.accessKey(), p.secretKey()));
    }

    private static String trimSlash(String s) {
        String v = s == null ? "" : s;
        return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
    }
}
