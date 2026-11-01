package com.yuanyuan.product.api;

import java.time.Instant;

/**
 * 商品图片上传（设计未单列，按“工程与交付规范”S3 + CloudFront 实现）：后端签发预签名 PUT URL，浏览器直传对象存储，
 * 表单里保存返回的 publicUrl（写入 product.main_image / product_media.url）。本地与 dev 为 MinIO。
 */
public interface ProductMediaApi {

    /** contentType 限 image/jpeg、image/png、image/webp；sizeBytes ≤ 10 MB。 */
    UploadTicket createImageUpload(String fileName, String contentType, long sizeBytes);

    /**
     * @param putUrl 预签名 PUT 地址，上传时须带同样的 Content-Type
     * @param publicUrl 上传完成后的访问地址
     */
    record UploadTicket(String objectKey, String putUrl, String publicUrl, String contentType, Instant expiresAt) {}
}
