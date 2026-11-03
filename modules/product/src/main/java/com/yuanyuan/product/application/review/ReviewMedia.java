package com.yuanyuan.product.application.review;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.CustomerReviewApi.MediaUpload;
import com.yuanyuan.product.api.CustomerReviewError;
import com.yuanyuan.product.domain.review.ReviewRules;
import com.yuanyuan.product.infrastructure.review.ReviewImageProcessor;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 评价图片的对象存储操作（迭代 5 切片 5B，变更 iteration-5 #36）：
 * <ul>
 *   <li>上传：私有前缀 review-upload/{userId}/rvu_{32 hex}，预签名 PUT 15 分钟，JPEG / PNG / WebP ≤ 10 MB；</li>
 *   <li>审核通过：读回私有对象 → 重新编码为 JPEG（去除 EXIF）→ 写到公开前缀 product/review/yyyy/MM/{mediaId}.jpg → 删除私有对象；</li>
 *   <li>不通过、买家删除、隐私删除：删除对象（失败只记日志，不阻断业务）。</li>
 * </ul>
 * 签名 GET 只用于本人与有权限员工查看待审核图片，不落库、不写日志。
 */
@Component
class ReviewMedia {

    private static final Logger log = LoggerFactory.getLogger(ReviewMedia.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    static final Duration UPLOAD_TTL = Duration.ofMinutes(15);
    static final Duration VIEW_TTL = Duration.ofMinutes(10);

    private final ObjectProvider<ObjectStorage> storage;

    ReviewMedia(ObjectProvider<ObjectStorage> storage) {
        this.storage = storage;
    }

    MediaUpload createUpload(long userId, String contentType, long contentLength) {
        if (contentType == null
                || !ReviewRules.MEDIA_TYPES.contains(contentType)
                || contentLength <= 0
                || contentLength > ReviewRules.MAX_MEDIA_BYTES) {
            throw new BizException(
                    CustomerReviewError.REVIEW_INPUT_INVALID,
                    MessageText.variant(CustomerReviewError.REVIEW_INPUT_INVALID, "unsupportedImage"));
        }
        ObjectStorage st = required();
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        String key = ReviewRules.uploadKey(userId, "rvu_" + HexFormat.of().formatHex(b));
        ObjectStorage.PresignedPut put = st.presignPut(key, contentType, contentLength, UPLOAD_TTL);
        return new MediaUpload(
                key,
                put.url(),
                put.expiresAt(),
                Map.of("Content-Type", contentType, "Content-Length", String.valueOf(contentLength)));
    }

    /** 转存公开前缀；对象缺失或不是可解码图片返回空（按不通过处理）。 */
    Optional<String> publish(long mediaId, String privateKey, java.time.Instant now) {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            return Optional.empty();
        }
        Optional<byte[]> raw = st.get(privateKey, ReviewRules.MAX_MEDIA_BYTES);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        Optional<byte[]> clean = ReviewImageProcessor.sanitize(raw.get());
        if (clean.isEmpty()) {
            return Optional.empty();
        }
        LocalDate d = LocalDate.ofInstant(now, ZoneOffset.UTC);
        String key = ReviewRules.PUBLIC_PREFIX + d.getYear() + "/" + String.format("%02d", d.getMonthValue()) + "/"
                + mediaId + ".jpg";
        st.put(key, "image/jpeg", clean.get());
        delete(privateKey);
        return Optional.of(st.publicUrl(key));
    }

    /** 本人或员工查看待审核图片（10 分钟签名地址）；存储不可用返回空。 */
    String viewUrl(String privateKey) {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            return null;
        }
        try {
            return st.presignGet(privateKey, VIEW_TTL).url();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 删除对象：公开地址按公开前缀还原 key。失败只记日志（对象残留由存储生命周期规则兜底）。 */
    void delete(String key) {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null || key == null) {
            return;
        }
        try {
            st.delete(key);
        } catch (RuntimeException e) {
            log.warn("review media delete failed: {}", e.getClass().getSimpleName());
        }
    }

    /** 公开地址 → 对象 key（地址不是本存储的公开地址返回 null）。 */
    String publicKey(String url) {
        if (url == null) {
            return null;
        }
        int i = url.indexOf(ReviewRules.PUBLIC_PREFIX);
        return i < 0 ? null : url.substring(i);
    }

    private ObjectStorage required() {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(CustomerReviewError.REVIEW_MEDIA_UNAVAILABLE);
        }
        return st;
    }
}
