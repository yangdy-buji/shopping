package com.yuanyuan.product.application.catalog;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductMediaApi;
import com.yuanyuan.product.application.ProductSupport;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 商品图片预签名上传：对象 key 由服务端生成（product/yyyy/MM/{雪花 id}.{ext}），浏览器直传后表单保存 publicUrl。 */
@Service
class ProductMediaService implements ProductMediaApi {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    static final Duration TTL = Duration.ofMinutes(10);
    private static final Map<String, String> EXT =
            Map.of("image/jpeg", "jpg", "image/png", "png", "image/webp", "webp");

    private final ObjectStorage storage;
    private final ProductSupport support;

    ProductMediaService(ObjectStorage storage, ProductSupport support) {
        this.storage = storage;
        this.support = support;
    }

    @Override
    public UploadTicket createImageUpload(String fileName, String contentType, long sizeBytes) {
        String ext = contentType == null ? null : EXT.get(contentType.toLowerCase());
        if (ext == null || sizeBytes <= 0 || sizeBytes > MAX_BYTES) {
            throw new BizException(ProductError.PRODUCT_MEDIA_INVALID);
        }
        LocalDate d = support.today();
        String key = "product/%d/%02d/%d.%s".formatted(d.getYear(), d.getMonthValue(), support.nextId(), ext);
        ObjectStorage.PresignedPut put = storage.presignPut(key, contentType.toLowerCase(), sizeBytes, TTL);
        return new UploadTicket(key, put.url(), storage.publicUrl(key), contentType.toLowerCase(), put.expiresAt());
    }
}
