package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.domain.VoucherState;
import com.yuanyuan.fulfillment.infrastructure.CredentialDeliveryMapper;
import com.yuanyuan.fulfillment.infrastructure.CredentialDeliveryRow;
import com.yuanyuan.fulfillment.infrastructure.CredentialImportBatchMapper;
import com.yuanyuan.fulfillment.infrastructure.CredentialPoolMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemMapper;
import com.yuanyuan.fulfillment.infrastructure.VirtualRefundFreezeMapper;
import com.yuanyuan.fulfillment.infrastructure.VoucherMapper;
import com.yuanyuan.fulfillment.infrastructure.VoucherRedemptionMapper;
import com.yuanyuan.fulfillment.infrastructure.VoucherRow;
import com.yuanyuan.merchant.api.MerchantApi;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * 虚拟履约（服务券、数字凭证；迭代 5 切片 5A）共用：表访问、加解密与 HMAC、券状态读写、配置参数。只在本模块内部使用。
 */
@Component
class VirtualStore {

    /** 单次查询 / 扫表批大小。 */
    static final int BATCH = 200;

    final FulfillmentStore s;
    final FulfillmentItemMapper items;
    final VoucherMapper vouchers;
    final VoucherRedemptionMapper redemptions;
    final CredentialPoolMapper pool;
    final CredentialImportBatchMapper batches;
    final CredentialDeliveryMapper credentials;
    final VirtualRefundFreezeMapper freezes;
    final MerchantApi merchants;
    private final SecurityKeys keys;
    private final SecretCipher cipher;

    VirtualStore(
            FulfillmentStore s,
            FulfillmentItemMapper items,
            VoucherMapper vouchers,
            VoucherRedemptionMapper redemptions,
            CredentialPoolMapper pool,
            CredentialImportBatchMapper batches,
            CredentialDeliveryMapper credentials,
            VirtualRefundFreezeMapper freezes,
            MerchantApi merchants,
            @Lazy SecurityKeys keys,
            @Lazy SecretCipher cipher) {
        this.s = s;
        this.items = items;
        this.vouchers = vouchers;
        this.redemptions = redemptions;
        this.pool = pool;
        this.batches = batches;
        this.credentials = credentials;
        this.freezes = freezes;
        this.merchants = merchants;
        this.keys = keys;
        this.cipher = cipher;
    }

    // ---------------- 参数（sys_config，迁移 V202612222605 预置） ----------------

    Duration tokenTtl() {
        return s.config.getDuration("fulfillment.voucher.token-ttl", Duration.ofSeconds(90));
    }

    Duration reverseWindow() {
        return s.config.getDuration("fulfillment.voucher.reverse-window", Duration.ofMinutes(10));
    }

    Duration expiryRemind() {
        return s.config.getDuration("fulfillment.voucher.expiry-remind", Duration.ofDays(7));
    }

    int maxRetries() {
        return s.config.getInt("fulfillment.virtual.max-retries", 12);
    }

    Duration retryBackoff() {
        return s.config.getDuration("fulfillment.virtual.retry-backoff", Duration.ofMinutes(30));
    }

    // ---------------- 密钥 ----------------

    byte[] hmacKey() {
        return keys.hmacKey();
    }

    String hmac(String purpose, String value) {
        return Hashes.hmacSha256Hex(keys.hmacKey(), purpose + ":" + value);
    }

    byte[] encrypt(String plain) {
        return cipher.encrypt(plain.getBytes(StandardCharsets.UTF_8));
    }

    String decrypt(byte[] data) {
        return new String(cipher.decrypt(data), StandardCharsets.UTF_8);
    }

    // ---------------- 服务券 ----------------

    VoucherRow voucher(String voucherNo) {
        return voucherNo == null
                ? null
                : vouchers.selectOne(new QueryWrapper<VoucherRow>().eq("voucher_no", voucherNo));
    }

    VoucherRow requireVoucher(String voucherNo) {
        VoucherRow v = voucher(voucherNo);
        if (v == null) {
            throw new BizException(FulfillmentError.FUL_VOUCHER_NOT_FOUND);
        }
        return v;
    }

    List<VoucherRow> vouchersOf(String orderNo) {
        return vouchers.selectList(new QueryWrapper<VoucherRow>()
                .eq("order_no", orderNo)
                .orderByAsc("item_id")
                .orderByAsc("unit_seq"));
    }

    static VoucherState state(VoucherRow v) {
        return new VoucherState(v.totalUses, v.usedUses, v.frozenUses, v.refundedUses, v.expiredUses, v.status);
    }

    /** 按 version 条件写回次数与状态；0 行即并发冲突（调用方回滚重试）。 */
    void save(VoucherRow v, VoucherState st, LocalDateTime now) {
        int n = vouchers.saveState(
                v.id,
                v.version,
                st.used(),
                st.frozen(),
                st.refunded(),
                st.expired(),
                st.status(),
                v.refundedAmount,
                v.expiredAt,
                now);
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        v.version = v.version + 1;
        v.usedUses = st.used();
        v.frozenUses = st.frozen();
        v.refundedUses = st.refunded();
        v.expiredUses = st.expired();
        v.status = st.status();
    }

    // ---------------- 凭证 ----------------

    CredentialDeliveryRow credential(String deliveryNo) {
        return deliveryNo == null
                ? null
                : credentials.selectOne(new QueryWrapper<CredentialDeliveryRow>().eq("delivery_no", deliveryNo));
    }

    List<CredentialDeliveryRow> credentialsOf(String orderNo) {
        return credentials.selectList(new QueryWrapper<CredentialDeliveryRow>()
                .eq("order_no", orderNo)
                .orderByAsc("item_id")
                .orderByAsc("unit_seq"));
    }

    /** 分页（项目未启用 MyBatis-Plus 分页插件：先计数再 LIMIT）。 */
    static <T> PageResult<T> page(
            com.baomidou.mybatisplus.core.mapper.BaseMapper<T> mapper, QueryWrapper<T> w, PageQuery p) {
        long total = mapper.selectCount(w);
        w.last("LIMIT %d, %d".formatted(p.offset(), p.size()));
        return new PageResult<>(mapper.selectList(w), total, p.page(), p.size());
    }

    static PageQuery orFirst(PageQuery p) {
        return p == null ? new PageQuery(1, 20) : p;
    }

    /** 核销台展示的买家标识：不含姓名与联系方式，只给用户 id 末 4 位。 */
    static String buyerMasked(long buyerId) {
        return "Customer #" + (buyerId % 10000);
    }
}
