package com.yuanyuan.common.storage;

import java.time.Duration;
import java.time.Instant;

/**
 * 对象存储（总纲“公共能力”：S3 + CloudFront 存商品图片、售后凭证、导出文件；本地与 dev 为 MinIO）。
 * 浏览器与外部 Agent 用预签名 URL 直传，不经后端转发文件；库里存对象地址。实现在 shop-common（S3ObjectStorage）。
 */
public interface ObjectStorage {

    /**
     * 签发预签名 PUT：上传方须带同样的 Content-Type（与 Content-Length）请求头，否则签名不匹配。
     *
     * @param key 对象 key，如 product/2026/11/1234567890.jpg
     */
    PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl);

    /**
     * 服务端直接写入对象（用于后端抓取后转存的小文件，如发品协议按 URL 抓取的商品图片）；同 key 覆盖。
     * 浏览器与 Agent 上传仍用预签名 PUT，不经后端转发。
     */
    void put(String key, String contentType, byte[] content);

    /** 对象的公开访问地址（本地为 MinIO 公网端点 + bucket，AWS 阶段为 CloudFront 域名）。 */
    String publicUrl(String key);

    record PresignedPut(String url, Instant expiresAt) {}
}
