package com.yuanyuan.web.admin.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.storage.ObjectStorage;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * MSRP 依据文件（管理后台 #21，变更 iteration-5 #542）：预签名上传到私有前缀（不在 ObjectStorage.PUBLIC_PREFIXES 内），查看用短时签名 GET。
 * evidence_ref 仍是一个字符串：文字说明、链接，或本类签发的文件键；文件键只认当前 offer 的格式，防止引用别的对象。
 */
final class MsrpEvidenceFiles {

    static final String PREFIX = "price/msrp/";
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final Duration PUT_TTL = Duration.ofMinutes(10);
    private static final Duration GET_TTL = Duration.ofMinutes(10);
    private static final Map<String, String> TYPES = Map.of(
            "application/pdf", "pdf",
            "image/png", "png",
            "image/jpeg", "jpg",
            "image/webp", "webp");
    private static final Pattern KEY = Pattern.compile("^price/msrp/\\d+/[0-9a-f]{32}\\.(pdf|png|jpg|webp)$");

    private MsrpEvidenceFiles() {}

    static PriceAdminDtos.PriceMsrpEvidenceTicket presignUpload(
            ObjectStorage storage, long offerId, String contentType, Long contentLength) {
        String ext = contentType == null ? null : TYPES.get(contentType);
        if (ext == null || contentLength == null || contentLength <= 0 || contentLength > MAX_BYTES) {
            throw invalid();
        }
        String key = PREFIX + offerId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        ObjectStorage.PresignedPut put = storage.presignPut(key, contentType, contentLength, PUT_TTL);
        return new PriceAdminDtos.PriceMsrpEvidenceTicket(
                key, put.url(), Map.of("Content-Type", contentType, "Content-Length", String.valueOf(contentLength)));
    }

    static boolean isFileKey(String ref) {
        return ref != null && ref.startsWith(PREFIX);
    }

    /** 文字或链接不管；看起来是文件键的必须是这个 offer 的合法键。 */
    static void checkRef(long offerId, String ref) {
        if (isFileKey(ref) && (!KEY.matcher(ref).matches() || !ref.startsWith(PREFIX + offerId + "/"))) {
            throw invalid();
        }
    }

    static String presignGet(ObjectStorage storage, String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw invalid();
        }
        return storage.presignGet(key, GET_TTL).url();
    }

    private static BizException invalid() {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "price.msrpEvidence"));
    }
}
