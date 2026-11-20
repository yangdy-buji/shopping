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

    /**
     * 对象的公开访问地址（本地为 MinIO 公网端点 + bucket，AWS 阶段为 CloudFront 域名）。
     * 只对公开前缀（{@link #PUBLIC_PREFIXES}）有意义；私有对象（售后凭证）用 {@link #presignGet}。
     */
    String publicUrl(String key);

    /**
     * 允许匿名读的前缀：商品图片 product/、公共素材库 assets/（平台 SPI G1b，platform-spi #732：供应商图片转存后给站内、帖子与发布服务用）；
     * 其余前缀（如 aftersale/ 售后凭证）私有，只能经短时签名 GET 访问（迭代 4 #121）。
     */
    java.util.List<String> PUBLIC_PREFIXES = java.util.List.of("product/", "assets/");

    /** 签名 GET 的最长有效期：超过按此截断（迭代 4 #121，售后凭证展示）。 */
    Duration MAX_GET_TTL = Duration.ofMinutes(10);

    /**
     * 签发短时预签名 GET（私有对象的展示），ttl 超过 {@link #MAX_GET_TTL} 按上限截断。
     * 调用方须先做访问控制（只为有权查看的人签发）；签名 URL 本身即凭证，不得写入日志或长期保存。
     */
    default PresignedGet presignGet(String key, Duration ttl) {
        throw new UnsupportedOperationException("presignGet not supported");
    }

    /**
     * 服务端读回对象（发品协议的上传图片在校验与转存时读取，变更 iteration-4 #384）。对象不存在或超过 maxBytes 时返回空。
     * 只用于小文件；调用方须先确认 key 属于当前调用方（如按卖家分前缀）。
     */
    default java.util.Optional<byte[]> get(String key, long maxBytes) {
        throw new UnsupportedOperationException("get not supported");
    }

    /** 删除对象（评价图片驳回、买家删除与隐私删除，迭代 5 切片 5B 变更 iteration-5 #36）。对象不存在视为成功。 */
    default void delete(String key) {
        throw new UnsupportedOperationException("delete not supported");
    }

    /** 对象是否存在（登记直传文件前确认已上传，变更 iteration-5 #283）。 */
    default boolean exists(String key) {
        throw new UnsupportedOperationException("exists not supported");
    }

    record PresignedPut(String url, Instant expiresAt) {}

    record PresignedGet(String url, Instant expiresAt) {}
}
