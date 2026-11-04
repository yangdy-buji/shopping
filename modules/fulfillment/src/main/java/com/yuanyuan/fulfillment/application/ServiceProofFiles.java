package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadView;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 工单凭证文件（变更 iteration-5 #283，取代手填文件键）：预签名 PUT 直传私有前缀 {@value #PREFIX}；登记时只接受本工单签发且已上传的键
 * （防止引用别的工单的照片或任意对象键，同售后凭证 S-03）；展示只发短时签名 GET。
 */
@Component
class ServiceProofFiles {

    static final String PREFIX = "service/";
    static final long MAX_BYTES = 15L * 1024 * 1024;
    static final Duration PUT_TTL = Duration.ofMinutes(10);
    static final Duration GET_TTL = Duration.ofMinutes(10);

    private static final Map<String, String> EXTENSIONS =
            Map.of("image/jpeg", ".jpg", "image/png", ".png", "image/webp", ".webp");
    private static final Pattern ISSUED = Pattern.compile(
            "service/WO\\d+/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png|webp)");

    private final ObjectProvider<ObjectStorage> storage;

    ServiceProofFiles(ObjectProvider<ObjectStorage> storage) {
        this.storage = storage;
    }

    ProofUploadView presign(String workOrderNo, ProofUploadCommand cmd) {
        String ext = cmd == null || cmd.contentType() == null ? null : EXTENSIONS.get(cmd.contentType());
        if (ext == null || cmd.contentLength() <= 0 || cmd.contentLength() > MAX_BYTES) {
            throw new BizException(FulfillmentError.FUL_PROOF_FILE_INVALID);
        }
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(FulfillmentError.FUL_PROOF_FILE_INVALID);
        }
        String key = PREFIX + workOrderNo + "/" + UUID.randomUUID() + ext;
        ObjectStorage.PresignedPut put = st.presignPut(key, cmd.contentType(), cmd.contentLength(), PUT_TTL);
        return new ProofUploadView(key, put.url(), cmd.contentType(), put.expiresAt());
    }

    /** 文件键须由本工单的上传接口签发、对象确实已上传。 */
    void requireIssued(String workOrderNo, String fileKey) {
        boolean ours =
                fileKey != null && ISSUED.matcher(fileKey).matches() && fileKey.startsWith(PREFIX + workOrderNo + "/");
        ObjectStorage st = storage.getIfAvailable();
        if (!ours || st == null || !st.exists(fileKey)) {
            throw new BizException(FulfillmentError.FUL_PROOF_FILE_INVALID);
        }
    }

    /** 短时签名 GET；调用方已做访问控制。上线前手填的键不是本接口签发的，不签名（签任意键等于越权读任意对象）。 */
    String url(String fileKey) {
        ObjectStorage st = storage.getIfAvailable();
        return st == null || !isOurs(fileKey)
                ? null
                : st.presignGet(fileKey, GET_TTL).url();
    }

    /** 删除对象（不存在视为成功）；不是本接口签发的键只删库里的行。对象存储不可用抛异常，由调用方计失败。 */
    void delete(String fileKey) {
        if (!isOurs(fileKey)) {
            return;
        }
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new IllegalStateException("object storage not available");
        }
        st.delete(fileKey);
    }

    static boolean isOurs(String fileKey) {
        return fileKey != null && ISSUED.matcher(fileKey).matches();
    }
}
