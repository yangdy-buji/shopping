package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.AttachmentApi;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.domain.AttachmentNames;
import com.yuanyuan.b2b.domain.AttachmentSniffer;
import com.yuanyuan.b2b.domain.AttachmentType;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository.BoundRow;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository.PurgeRow;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.storage.ObjectStorage;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** 询盘附件。对象存储的 IO 都不在数据库事务里：上传先写对象再落库（落库失败尽力删对象），清理先认领再删对象再删行。 */
@Service("b2bAttachmentService")
class AttachmentService implements AttachmentApi {

    static final String PREFIX = "b2b/attachment/";
    /** 没被询盘引用的留存时间；过了就不能再引用。 */
    static final Duration UNBOUND_TTL = Duration.ofHours(24);
    /** 同一来源 24 小时内没被引用的附件个数上限（接口另有限频）。 */
    static final int MAX_UNBOUND_PER_IP = 40;

    static final Duration TOKEN_RETENTION = Duration.ofDays(7);
    private static final int PURGE_BATCH = 200;
    /** 同时从对象存储读的附件个数。 */
    private static final int MAX_READING = 4;

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);

    private final Semaphore reading = new Semaphore(MAX_READING);
    private final AttachmentRepository repo;
    private final ContactRepository contacts;
    private final ObjectProvider<ObjectStorage> storage;
    private final B2bSecrets secrets;
    private final B2bSettings settings;
    private final IdGenerator ids;
    private final Clock clock;

    AttachmentService(
            AttachmentRepository repo,
            ContactRepository contacts,
            ObjectProvider<ObjectStorage> storage,
            B2bSecrets secrets,
            B2bSettings settings,
            IdGenerator ids,
            Clock clock) {
        this.repo = repo;
        this.contacts = contacts;
        this.storage = storage;
        this.secrets = secrets;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public UploadReceipt upload(String fileName, byte[] bytes, String ip) {
        if (bytes != null && bytes.length > settings.uploadMaxBytes()) {
            throw new BizException(B2bError.B2B_UPLOAD_TOO_LARGE);
        }
        AttachmentType type =
                AttachmentSniffer.sniff(bytes).orElseThrow(() -> new BizException(B2bError.B2B_UPLOAD_TYPE));
        String name = AttachmentNames.clean(fileName, type);
        if (name.isEmpty()) {
            throw new BizException(B2bError.B2B_UPLOAD_TYPE);
        }
        LocalDateTime now = now();
        String ipHash = secrets.ipHash(ip);
        if (ipHash != null && repo.countUnbound(ipHash, now.minus(UNBOUND_TTL)) >= MAX_UNBOUND_PER_IP) {
            throw new BizException(CommonError.COMMON_RATE_LIMITED);
        }
        ObjectStorage st = requireStorage();
        long id = ids.nextId();
        String key = "%s%04d/%02d/%d-%s.%s"
                .formatted(PREFIX, now.getYear(), now.getMonthValue(), id, Hashes.randomToken(12), type.extension());
        String token = Hashes.randomToken();
        st.put(key, type.contentType(), bytes);
        try {
            repo.insert(
                    id,
                    secrets.uploadTokenHash(token),
                    key,
                    secrets.encrypt(name),
                    type.contentType(),
                    bytes.length,
                    ipHash,
                    now);
        } catch (RuntimeException e) {
            try {
                st.delete(key);
            } catch (RuntimeException ex) {
                log.warn(
                        "b2b attachment object left behind: id={}, cause={}",
                        id,
                        ex.getClass().getSimpleName());
            }
            throw e;
        }
        return new UploadReceipt(token, name, bytes.length);
    }

    @Override
    public AttachmentContent read(long attachmentId, long operatorId) {
        BoundRow a = repo.findBound(attachmentId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        byte[] bytes;
        // 整个文件进内存（单个最大 10 MB）：限制同时读的个数
        if (!reading.tryAcquire()) {
            throw new BizException(CommonError.COMMON_RATE_LIMITED);
        }
        try {
            bytes = requireStorage()
                    .get(a.objectKey(), a.sizeBytes())
                    .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        } finally {
            reading.release();
        }
        log.info("b2b attachment read: id={}, operator={}", attachmentId, operatorId);
        return new AttachmentContent(
                a.id(), a.opportunityNo(), a.inquiryNo(), secrets.decrypt(a.fileNameCipher()), a.contentType(), bytes);
    }

    /** 清理 24 小时没被引用的附件与过期 7 天的邮件链接令牌。返回删除的附件数。 */
    int purge() {
        LocalDateTime now = now();
        int deleted = 0;
        for (PurgeRow r : repo.purgeable(now.minus(UNBOUND_TTL), now, PURGE_BATCH)) {
            JobRound.item();
            try {
                // 认领到删行之间不能再被引用；上一轮删对象失败的重新认领
                if (repo.claimPurge(r.id(), now) == 0) {
                    continue;
                }
                requireStorage().delete(r.objectKey());
                repo.deletePurged(r.id());
                deleted++;
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn(
                        "b2b attachment purge failed: id={}, cause={}",
                        r.id(),
                        e.getClass().getSimpleName());
            }
        }
        JobRound.add(contacts.deleteTokensExpiredBefore(now.minus(TOKEN_RETENTION), 1000));
        return deleted;
    }

    private ObjectStorage requireStorage() {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            throw new BizException(CommonError.COMMON_UNAVAILABLE);
        }
        return st;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
