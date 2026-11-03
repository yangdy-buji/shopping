package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ListingProtocolApi.ImageUploadTicket;
import com.yuanyuan.product.api.ProductError;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 发品协议的图片上传（设计“公网访问与发布 / 安全”：Agent 用预签名 URL 直传，不经后端转发文件；变更 iteration-4 #384）。
 * uploadId = {@code upl_} + 32 位随机十六进制；对象 key = {@code listing-upload/{sellerId}/{uploadId}}（私有前缀，不可匿名读）。
 * 按卖家分前缀：别的卖家拿到 uploadId 也解析不到自己的 key（校验返回“不存在”）。校验时服务端读回对象按文件头与解码检查，
 * 提交通过后转存到公开的 {@code product/listing/{sha256}.{ext}}。上传对象由存储生命周期规则清理（runbook）。
 */
@Component
public class ListingUploads {

    public static final String PREFIX = "listing-upload/";
    /** 与后台商品图片上传同一口径：JPEG / PNG / WebP，10 MB。 */
    public static final long MAX_BYTES = 10L * 1024 * 1024;

    static final Duration TTL = Duration.ofMinutes(15);
    static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Pattern ID = Pattern.compile("upl_[0-9a-f]{32}");
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    private final ObjectStorage storage;

    ListingUploads(ObjectStorage storage) {
        this.storage = storage;
    }

    ImageUploadTicket create(long sellerId, String contentType, long contentLength) {
        String type = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
        if (!TYPES.contains(type) || contentLength <= 0 || contentLength > MAX_BYTES) {
            throw new BizException(ProductError.PRODUCT_MEDIA_INVALID);
        }
        byte[] random = new byte[16];
        RANDOM.nextBytes(random);
        String uploadId = "upl_" + HexFormat.of().formatHex(random);
        ObjectStorage.PresignedPut put = storage.presignPut(key(sellerId, uploadId), type, contentLength, TTL);
        return new ImageUploadTicket(uploadId, put.url(), type, contentLength, put.expiresAt());
    }

    /** uploadId 格式合法时返回该卖家的对象 key，否则 null。 */
    public static String key(long sellerId, String uploadId) {
        if (uploadId == null || !ID.matcher(uploadId).matches()) {
            return null;
        }
        return PREFIX + sellerId + "/" + uploadId;
    }
}
