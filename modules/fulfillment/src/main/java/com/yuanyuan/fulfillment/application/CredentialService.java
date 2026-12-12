package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.fulfillment.CredentialViewed;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.CredentialBrief;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.CredentialView;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CredentialPoolItemView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CredentialPoolView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ImportCredentialsCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ImportResult;
import com.yuanyuan.fulfillment.infrastructure.CredentialDeliveryRow;
import com.yuanyuan.fulfillment.infrastructure.CredentialImportBatchRow;
import com.yuanyuan.fulfillment.infrastructure.CredentialPoolRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数字凭证：凭证池导入 / 概况 / 作废，买家查看（专题“虚拟商品与租赁”“数字凭证”“安全发放”；迭代 5 切片 5A，变更 iteration-5 #10–#13）。
 * 凭证明文只在导入与查看时出现在内存中：库里是 AES-GCM 密文与 HMAC 指纹，日志与事件只带编号。
 */
@Component
class CredentialService {

    /** 查看凭证的二次验证令牌用途（用户模块签发，同一 HMAC 密钥）。 */
    static final String STEP_UP_PURPOSE = "step-up:VIEW_CREDENTIAL";

    static final int MAX_BATCH = 5000;
    static final int MAX_SECRET = 512;
    static final Set<String> VIEWABLE = Set.of("SENT", "VIEWED");

    private final VirtualStore v;

    CredentialService(VirtualStore v) {
        this.v = v;
    }

    // ================================================================ 凭证池（商家）

    /**
     * 导入一批数字凭证（按卖家与批次号幂等，重放返回原批次的统计）：每批 1–MAX_BATCH 条；空的或过长的计为拒绝，按 offer 维度的 HMAC 指纹去重
     * （批内重复与库里已有的都计为重复），其余加密后入池为可用。记批次统计并返回导入、重复、拒绝数与该 offer 当前可用数。
     */
    @Transactional
    ImportResult importCredentials(ImportCredentialsCommand cmd) {
        if (cmd.batchNo() == null || cmd.batchNo().isBlank() || cmd.batchNo().length() > 64) {
            throw new BizException(
                    FulfillmentError.FUL_CREDENTIAL_IMPORT_INVALID,
                    MessageText.variant(FulfillmentError.FUL_CREDENTIAL_IMPORT_INVALID, "batchNo"));
        }
        CredentialImportBatchRow prior = v.batches.selectOne(new QueryWrapper<CredentialImportBatchRow>()
                .eq("seller_id", cmd.sellerId())
                .eq("batch_no", cmd.batchNo()));
        if (prior != null) {
            return new ImportResult(
                    prior.batchNo, prior.imported, prior.duplicates, prior.rejected, v.pool.available(prior.offerId));
        }
        List<String> secrets = cmd.secrets() == null ? List.of() : cmd.secrets();
        if (secrets.isEmpty() || secrets.size() > MAX_BATCH) {
            throw new BizException(
                    FulfillmentError.FUL_CREDENTIAL_IMPORT_INVALID,
                    MessageText.variant(FulfillmentError.FUL_CREDENTIAL_IMPORT_INVALID, "size", MAX_BATCH));
        }
        LocalDateTime now = v.s.nowLdt();
        int imported = 0;
        int duplicates = 0;
        int rejected = 0;
        Set<String> seen = new HashSet<>();
        for (String raw : secrets) {
            String secret = raw == null ? "" : raw.strip();
            if (secret.isEmpty() || secret.length() > MAX_SECRET) {
                rejected++;
                continue;
            }
            String fp = v.hmac("credential:" + cmd.offerId(), secret);
            if (!seen.add(fp)) {
                duplicates++;
                continue;
            }
            CredentialPoolRow p = new CredentialPoolRow();
            p.id = v.s.ids.nextId();
            p.sellerId = cmd.sellerId();
            p.offerId = cmd.offerId();
            p.batchNo = cmd.batchNo();
            p.secretCipher = v.encrypt(secret);
            p.secretFingerprint = fp;
            p.status = "AVAILABLE";
            p.createdAt = now;
            try {
                v.pool.insert(p);
                imported++;
            } catch (DuplicateKeyException e) {
                duplicates++;
            }
        }
        CredentialImportBatchRow b = new CredentialImportBatchRow();
        b.id = v.s.ids.nextId();
        b.sellerId = cmd.sellerId();
        b.offerId = cmd.offerId();
        b.batchNo = cmd.batchNo();
        b.imported = imported;
        b.duplicates = duplicates;
        b.rejected = rejected;
        b.operatorId = cmd.operatorId();
        b.createdAt = now;
        v.batches.insert(b);
        return new ImportResult(cmd.batchNo(), imported, duplicates, rejected, v.pool.available(cmd.offerId()));
    }

    List<CredentialPoolView> pools(long sellerId) {
        Map<Long, int[]> counts = new LinkedHashMap<>();
        for (Map<String, Object> m : v.pool.countBySeller(sellerId)) {
            long offerId = ((Number) value(m, "offerId")).longValue();
            int n = ((Number) value(m, "cnt")).intValue();
            int[] c = counts.computeIfAbsent(offerId, k -> new int[3]);
            switch (String.valueOf(value(m, "status"))) {
                case "AVAILABLE" -> c[0] += n;
                case "ALLOCATED" -> c[1] += n;
                default -> c[2] += n;
            }
        }
        List<CredentialPoolView> out = new ArrayList<>();
        counts.forEach((offerId, c) -> {
            int threshold = 10;
            out.add(new CredentialPoolView(offerId, c[0], c[1], c[2], threshold, c[0] <= threshold));
        });
        return out;
    }

    /** MyBatis 返回的 Map 键大小写随驱动，按忽略大小写取值。 */
    private static Object value(Map<String, Object> m, String key) {
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    PageResult<CredentialPoolItemView> items(long sellerId, long offerId, String status, PageQuery page) {
        QueryWrapper<CredentialPoolRow> w = new QueryWrapper<CredentialPoolRow>()
                .select("id", "offer_id", "batch_no", "secret_fingerprint", "status", "allocated_at", "created_at")
                .eq("seller_id", sellerId)
                .eq("offer_id", offerId);
        if (status != null && !status.isBlank()) {
            w.eq("status", status.trim().toUpperCase(java.util.Locale.ROOT));
        }
        w.orderByDesc("id");
        return VirtualStore.page(v.pool, w, VirtualStore.orFirst(page))
                .map(p -> new CredentialPoolItemView(
                        p.id,
                        p.offerId,
                        p.batchNo,
                        p.secretFingerprint.substring(0, 8),
                        p.status,
                        FulfillmentStore.instant(p.allocatedAt),
                        FulfillmentStore.instant(p.createdAt)));
    }

    @Transactional
    void voidCredential(long sellerId, long poolId, long operatorId) {
        CredentialPoolRow p = v.pool.selectById(poolId);
        if (p == null || p.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_CREDENTIAL_NOT_FOUND);
        }
        if (v.pool.voidFrom(poolId, "AVAILABLE", v.s.nowLdt()) == 0) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "credentialNotAvailable"));
        }
    }

    // ================================================================ 买家

    List<CredentialBrief> orderCredentials(long buyerId, String orderNo) {
        return v.credentialsOf(orderNo).stream()
                .filter(d -> d.buyerId == buyerId)
                .map(CredentialService::brief)
                .toList();
    }

    PageResult<CredentialBrief> myCredentials(long buyerId, PageQuery page) {
        QueryWrapper<CredentialDeliveryRow> w = new QueryWrapper<CredentialDeliveryRow>()
                .eq("buyer_id", buyerId)
                .orderByDesc("created_at")
                .orderByAsc("unit_seq");
        return VirtualStore.page(v.credentials, w, VirtualStore.orFirst(page)).map(CredentialService::brief);
    }

    /** 查看凭证：校验二次验证令牌（用户 id 为主题）→ 解密 → 首次查看记录并发 CredentialViewed。 */
    @Transactional
    CredentialView view(long buyerId, String deliveryNo, String verificationToken) {
        CredentialDeliveryRow d = v.credential(deliveryNo);
        if (d == null || d.buyerId != buyerId) {
            throw new BizException(FulfillmentError.FUL_CREDENTIAL_NOT_FOUND);
        }
        Instant now = v.s.now();
        Optional<String> subject = SignedTokens.verify(v.hmacKey(), STEP_UP_PURPOSE, verificationToken, now);
        if (subject.isEmpty() || !subject.get().equals(String.valueOf(buyerId))) {
            throw new BizException(FulfillmentError.FUL_CREDENTIAL_VERIFY_REQUIRED);
        }
        if (!VIEWABLE.contains(d.status)) {
            throw new BizException(FulfillmentError.FUL_CREDENTIAL_VOIDED);
        }
        CredentialPoolRow p = v.pool.selectById(Long.parseLong(d.credentialRef));
        if (p == null) {
            throw new BizException(FulfillmentError.FUL_CREDENTIAL_NOT_FOUND);
        }
        String secret = v.decrypt(p.secretCipher);
        LocalDateTime at = FulfillmentStore.ldt(now);
        Instant firstViewed;
        int count;
        if (v.credentials.markFirstView(d.id, at) == 1) {
            firstViewed = now;
            count = (d.viewCount == null ? 0 : d.viewCount) + 1;
            boolean allViewed = v.credentialsOf(d.orderNo).stream()
                    .filter(x -> !"VOIDED".equals(x.status))
                    .allMatch(x -> x.id.equals(d.id) || "VIEWED".equals(x.status));
            v.s.publish(new CredentialViewed(
                    DomainEvent.newEventId(),
                    d.deliveryNo,
                    now,
                    d.deliveryNo,
                    d.orderNo,
                    d.itemId,
                    d.buyerId,
                    allViewed,
                    v.s.bizCodeOf(d.orderNo)));
        } else {
            v.credentials.countView(d.id, at);
            firstViewed =
                    FulfillmentStore.instant(d.firstViewedAt) == null ? now : FulfillmentStore.instant(d.firstViewedAt);
            count = (d.viewCount == null ? 0 : d.viewCount) + 1;
        }
        return new CredentialView(d.deliveryNo, d.title, secret, firstViewed, count);
    }

    static CredentialBrief brief(CredentialDeliveryRow d) {
        return new CredentialBrief(
                d.deliveryNo,
                d.orderNo,
                d.itemId,
                d.title,
                d.status,
                VIEWABLE.contains(d.status),
                FulfillmentStore.instant(d.sentAt),
                FulfillmentStore.instant(d.firstViewedAt));
    }
}
