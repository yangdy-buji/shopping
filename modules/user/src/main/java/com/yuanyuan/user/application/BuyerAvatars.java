package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.image.ImageSanitizer;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.user.api.BuyerApi.AvatarUpload;
import com.yuanyuan.user.api.UserError;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 买家头像的对象存储操作（cn-#160，做法同评价图片）：
 * <ul>
 *   <li>上传：私有前缀 avatar-upload/{userId}/{32 hex}，预签名 PUT 15 分钟；</li>
 *   <li>保存资料：读回私有对象 → 重新编码为 JPEG（去 EXIF，最长边 640）→ 写公开前缀 assets/avatar/{32 hex}.jpg；公开 key 由上传 key
 *       推出，同一次保存重试得到同一地址；在 assets/ 下，桶策略、网关与四档小图都不用改；</li>
 *   <li>换头像、清空、注销：删除旧对象（失败只记日志，不阻断业务）。</li>
 * </ul>
 */
@Component
class BuyerAvatars {

    static final long MAX_BYTES = 2L * 1024 * 1024;
    static final int MAX_EDGE = 640;
    static final Duration UPLOAD_TTL = Duration.ofMinutes(15);
    static final String PUBLIC_PREFIX = "assets/avatar/";
    private static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Pattern UPLOAD_KEY = Pattern.compile("avatar-upload/(\\d{1,19})/([0-9a-f]{32})");
    private static final Pattern PUBLIC_KEY = Pattern.compile("(?:^|/)(assets/avatar/[0-9a-f]{32}\\.jpg)$");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Logger log = LoggerFactory.getLogger(BuyerAvatars.class);

    private final ObjectProvider<ObjectStorage> storage;

    BuyerAvatars(ObjectProvider<ObjectStorage> storage) {
        this.storage = storage;
    }

    AvatarUpload createUpload(long userId, String contentType, long contentLength) {
        if (contentType == null || !TYPES.contains(contentType)) {
            throw new BizException(UserError.USER_AVATAR_TYPE_UNSUPPORTED);
        }
        if (contentLength <= 0) {
            throw invalid("avatarSize");
        }
        if (contentLength > MAX_BYTES) {
            throw new BizException(UserError.USER_AVATAR_TOO_LARGE);
        }
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        String key = "avatar-upload/" + userId + "/" + HexFormat.of().formatHex(b);
        ObjectStorage.PresignedPut put = required().presignPut(key, contentType, contentLength, UPLOAD_TTL);
        return new AvatarUpload(
                key,
                put.url(),
                put.expiresAt(),
                Map.of("Content-Type", contentType, "Content-Length", String.valueOf(contentLength)));
    }

    /** 上传 key 对应的公开地址；不是本人的上传 key 按不合规拒绝。只算地址，不读写对象。 */
    String urlFor(long userId, String uploadKey) {
        return required().publicUrl(publicKeyFor(userId, uploadKey));
    }

    /** 读回本人上传的图片，重新编码后写到公开前缀；没上传、过大或不是图片按不合规拒绝。私有对象留到资料保存成功后再删。 */
    void publish(long userId, String uploadKey) {
        String publicKey = publicKeyFor(userId, uploadKey);
        ObjectStorage st = required();
        byte[] clean = st.get(uploadKey, MAX_BYTES)
                .flatMap(raw -> ImageSanitizer.sanitize(raw, MAX_EDGE))
                .orElseThrow(() -> invalid("avatarInvalid"));
        st.put(publicKey, "image/jpeg", clean);
    }

    /** 删除上传 key 对应的私有对象。 */
    void deleteUpload(String uploadKey) {
        delete(uploadKey);
    }

    /** 按公开地址删除头像；不是头像地址不处理。 */
    void deletePublished(String url) {
        Matcher m = url == null ? null : PUBLIC_KEY.matcher(url);
        if (m != null && m.find()) {
            delete(m.group(1));
        }
    }

    private void delete(String key) {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            return;
        }
        try {
            st.delete(key);
        } catch (RuntimeException e) {
            log.warn("avatar delete failed: {}", e.getClass().getSimpleName());
        }
    }

    private static String publicKeyFor(long userId, String uploadKey) {
        Matcher m = UPLOAD_KEY.matcher(uploadKey);
        if (!m.matches() || !m.group(1).equals(String.valueOf(userId))) {
            throw invalid("avatarInvalid");
        }
        return PUBLIC_PREFIX + m.group(2) + ".jpg";
    }

    private static BizException invalid(String variant) {
        return new BizException(
                UserError.USER_PROFILE_INVALID, MessageText.variant(UserError.USER_PROFILE_INVALID, variant));
    }

    private ObjectStorage required() {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(UserError.USER_AVATAR_UNAVAILABLE);
        }
        return st;
    }
}
