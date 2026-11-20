package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.fulfillment.VoucherExpired;
import com.yuanyuan.events.fulfillment.VoucherExpiring;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.VirtualFailureView;
import com.yuanyuan.fulfillment.api.VirtualConfig;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.VoucherState;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.VoucherRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 服务券到期与提醒、虚拟履约失败重试（专题“虚拟商品与租赁”“过期处理”、“通用履约单”失败重试；专题“超时与定时任务”扫表 + 读时判定；
 * 迭代 5 切片 5A，变更 iteration-5 #6、#4）。每条记录单独事务，失败只影响该条。
 */
@Component
class VirtualLifecycle {

    private static final Logger log = LoggerFactory.getLogger(VirtualLifecycle.class);

    private final VirtualStore v;
    private final VirtualFulfiller fulfiller;
    private final TransactionTemplate tx;

    VirtualLifecycle(VirtualStore v, VirtualFulfiller fulfiller, TransactionTemplate tx) {
        this.v = v;
        this.fulfiller = fulfiller;
        this.tx = tx;
    }

    /**
     * 到期处理：valid_to 已过、仍待使用 / 部分使用的券 → EXPIRED。退款策略 EXPIRE_AUTO_REFUND 且有剩余：保留剩余次数，
     * 发 VoucherExpired(autoRefund = true) 由售后建系统仅退款；其他策略剩余次数记 expired 作废。返回处理张数。
     */
    int expireDue(int limit) {
        Instant now = v.s.now();
        LocalDateTime at = FulfillmentStore.ldt(now);
        int done = 0;
        long after = 0;
        while (done < limit) {
            List<VoucherRow> due = v.vouchers.dueToExpire(at, after, VirtualStore.BATCH);
            if (due.isEmpty()) {
                break;
            }
            for (VoucherRow row : due) {
                JobRound.item();
                after = row.id;
                try {
                    if (Boolean.TRUE.equals(tx.execute(s -> expireOne(row.voucherNo, now)))) {
                        done++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn("voucher expiry failed, will retry next run: voucher={}", row.voucherNo, e);
                }
            }
            if (due.size() < VirtualStore.BATCH) {
                break;
            }
        }
        return done;
    }

    boolean expireOne(String voucherNo, Instant now) {
        VoucherRow x = v.voucher(voucherNo);
        if (x == null
                || !VoucherService.ACTIVE.contains(x.status)
                || !FulfillmentStore.instant(x.validTo).isBefore(now)) {
            return false;
        }
        VoucherState st = VirtualStore.state(x);
        boolean autoRefund =
                VirtualConfig.RefundPolicy.EXPIRE_AUTO_REFUND.name().equals(x.refundPolicy) && st.remaining() > 0;
        int unused = st.expire(autoRefund);
        x.expiredAt = FulfillmentStore.ldt(now);
        v.save(x, st, FulfillmentStore.ldt(now));
        v.s.publish(new VoucherExpired(
                DomainEvent.newEventId(),
                x.voucherNo,
                now,
                x.voucherNo,
                x.orderNo,
                x.itemId,
                x.buyerId,
                unused,
                x.refundPolicy,
                autoRefund,
                v.s.bizCodeOf(x.orderNo)));
        return true;
    }

    /** 到期前提醒（默认提前 7 天，每张券一次）：发 VoucherExpiring 由通知发邮件。返回提醒张数。 */
    int remindExpiring(int limit) {
        Instant now = v.s.now();
        LocalDateTime at = FulfillmentStore.ldt(now);
        LocalDateTime before = FulfillmentStore.ldt(now.plus(v.expiryRemind()));
        int done = 0;
        long after = 0;
        while (done < limit) {
            List<VoucherRow> due = v.vouchers.dueForReminder(at, before, after, VirtualStore.BATCH);
            if (due.isEmpty()) {
                break;
            }
            for (VoucherRow x : due) {
                JobRound.item();
                after = x.id;
                VoucherState st = VirtualStore.state(x);
                if (st.remaining() == 0) {
                    continue;
                }
                try {
                    Boolean sent = tx.execute(s -> {
                        if (v.vouchers.markReminded(x.id, at) == 0) {
                            return false;
                        }
                        v.s.publish(new VoucherExpiring(
                                DomainEvent.newEventId(),
                                x.voucherNo,
                                now,
                                x.voucherNo,
                                x.orderNo,
                                x.buyerId,
                                st.remaining(),
                                FulfillmentStore.instant(x.validTo),
                                v.s.bizCodeOf(x.orderNo)));
                        return true;
                    });
                    if (Boolean.TRUE.equals(sent)) {
                        done++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn("voucher expiry reminder failed: voucher={}", x.voucherNo, e);
                }
            }
            if (due.size() < VirtualStore.BATCH) {
                break;
            }
        }
        return done;
    }

    /** 自动重试到期的失败虚拟履约（凭证池补货后发放）。返回成功数。 */
    int retryDue(int limit) {
        List<FulfillmentOrderRow> due = v.s.orders.selectList(new QueryWrapper<FulfillmentOrderRow>()
                .eq("status", FulfillmentOrderStatus.FAILED.name())
                .in("fulfillment_type", FulfillmentType.VOUCHER.name(), FulfillmentType.CREDENTIAL.name())
                .isNotNull("next_retry_at")
                .le("next_retry_at", v.s.nowLdt())
                .orderByAsc("next_retry_at")
                .last("LIMIT %d".formatted(limit)));
        int ok = 0;
        for (FulfillmentOrderRow fo : due) {
            JobRound.item();
            try {
                if (Boolean.TRUE.equals(tx.execute(s -> fulfiller.retry(reload(fo.id))))) {
                    ok++;
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn("virtual fulfillment retry failed: order={}", fo.orderNo, e);
            }
        }
        return ok;
    }

    /** 人工重试（管理后台异常队列）：须属于该卖家且为 FAILED。 */
    void retryManually(long sellerId, String orderNo) {
        Boolean ok = tx.execute(s -> {
            FulfillmentOrderRow fo = v.s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>()
                    .eq("order_no", orderNo)
                    .eq("seller_id", sellerId)
                    .in("fulfillment_type", FulfillmentType.VOUCHER.name(), FulfillmentType.CREDENTIAL.name()));
            if (fo == null || !FulfillmentOrderStatus.FAILED.name().equals(fo.status)) {
                throw new BizException(FulfillmentError.FUL_STATE_INVALID);
            }
            return fulfiller.retry(fo);
        });
        if (!Boolean.TRUE.equals(ok)) {
            throw new BizException(FulfillmentError.FUL_CREDENTIAL_POOL_EMPTY);
        }
    }

    List<VirtualFailureView> failures(long sellerId) {
        return v
                .s
                .orders
                .selectList(new QueryWrapper<FulfillmentOrderRow>()
                        .eq("seller_id", sellerId)
                        .eq("status", FulfillmentOrderStatus.FAILED.name())
                        .in("fulfillment_type", FulfillmentType.VOUCHER.name(), FulfillmentType.CREDENTIAL.name())
                        .orderByAsc("created_at")
                        .last("LIMIT 200"))
                .stream()
                .map(fo -> new VirtualFailureView(
                        fo.fulfillmentNo,
                        fo.orderNo,
                        fo.fulfillmentType,
                        fo.lastError,
                        fo.retryCount == null ? 0 : fo.retryCount,
                        FulfillmentStore.instant(fo.nextRetryAt),
                        FulfillmentStore.instant(fo.createdAt)))
                .toList();
    }

    private FulfillmentOrderRow reload(long id) {
        return v.s.orders.selectById(id);
    }
}
