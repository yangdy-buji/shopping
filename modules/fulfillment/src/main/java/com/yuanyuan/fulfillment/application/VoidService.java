package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.domain.PackageVoidStatus;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 面单作废（拦截、改地址、人工作废、退货面单关闭）：调用方事务内只把包裹置 VOIDED / void_status = REQUESTED（已挂交接批次的拒绝），
 * 事务提交后再向渠道提交作废；提交失败的由 fulfillment.void-retry 任务重试。渠道结果 SUBMITTED / REJECTED 立即回写，
 * 最终退费结果经 ChannelVoidResultEvent（REFUNDED 发 ShippingLabelCharged VOID_REFUND）。REJECTED（已被承运商扫描）告警核查包裹去向。
 */
@Component
class VoidService {

    private static final Logger log = LoggerFactory.getLogger(VoidService.class);
    static final int MAX_ATTEMPTS = 10;

    private final FulfillmentStore s;
    private final ChannelLogisticsApi channel;
    private final TransactionTemplate tx;

    VoidService(FulfillmentStore s, ChannelLogisticsApi channel, TransactionTemplate tx) {
        this.s = s;
        this.channel = channel;
        // afterCommit 回调中仍绑定着原事务资源，回写必须用新事务
        TransactionTemplate t = new TransactionTemplate(tx.getTransactionManager());
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tx = t;
    }

    /** 在调用方事务内登记作废；返回是否登记成功（已非 LABELED 返回 false）。 */
    boolean request(PackageRow p) {
        if (p.handoverBatchNo != null) {
            throw new BizException(FulfillmentError.FUL_ALREADY_HANDED_OVER);
        }
        int n = s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("status", PackageStatus.VOIDED.name())
                        .set(
                                "void_status",
                                p.providerShipmentId == null
                                        ? PackageVoidStatus.REFUNDED.name()
                                        : PackageVoidStatus.REQUESTED.name())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("package_no", p.packageNo)
                        .eq("status", PackageStatus.LABELED.name()));
        if (n == 1 && p.providerShipmentId != null) {
            afterCommit(p.packageNo);
        }
        return n == 1;
    }

    private void afterCommit(String packageNo) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(packageNo);
                }
            });
        } else {
            submit(packageNo);
        }
    }

    /** 向渠道提交作废（事务外调用渠道，结果用短事务回写）。失败留在 REQUESTED 由任务重试。 */
    void submit(String packageNo) {
        PackageRow p = s.packages.selectOne(new QueryWrapper<PackageRow>().eq("package_no", packageNo));
        if (p == null || !PackageVoidStatus.REQUESTED.name().equals(p.voidStatus)) {
            return;
        }
        String status;
        try {
            ChannelLogisticsApi.VoidResult r = channel.voidShipment(
                    p.provider == null ? FulfillmentStore.PROVIDER : p.provider, p.providerShipmentId);
            status = r.status() == VoidStatus.NONE
                    ? VoidStatus.SUBMITTED.name()
                    : r.status().name();
        } catch (RuntimeException e) {
            log.warn(
                    "void submit failed, will retry: package={} error={}",
                    packageNo,
                    e.getClass().getSimpleName());
            tx.executeWithoutResult(t -> s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .setSql("void_attempts = void_attempts + 1")
                            .set("updated_at", s.nowLdt())
                            .eq("package_no", packageNo)));
            return;
        }
        if (PackageVoidStatus.REJECTED.name().equals(status)) {
            log.warn("ALERT label void rejected by carrier, check package whereabouts: package={}", packageNo);
        }
        String finalStatus = status;
        tx.executeWithoutResult(t -> {
            int n = s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("void_status", finalStatus)
                            .set("updated_at", s.nowLdt())
                            .setSql("void_attempts = void_attempts + 1")
                            .eq("package_no", packageNo)
                            .eq("void_status", PackageVoidStatus.REQUESTED.name()));
            if (n == 1 && PackageVoidStatus.REFUNDED.name().equals(finalStatus)) {
                refunded(p);
            }
        });
    }

    /** 渠道异步回传的作废结果（ChannelVoidResultEvent）；在监听器事务内调用。 */
    void onResult(String providerShipmentId, String voidStatus) {
        PackageRow p = s.packages.selectOne(new QueryWrapper<PackageRow>()
                .eq("provider_shipment_id", providerShipmentId)
                .last("LIMIT 1"));
        if (p == null || PackageVoidStatus.REFUNDED.name().equals(p.voidStatus) || voidStatus.equals(p.voidStatus)) {
            return;
        }
        // 条件更新（WHERE 读到的旧 void_status）：与 submit() 的同步回写或重复 webhook 并发时只有一方生效，
        // 避免 VOID_REFUND 退费事件发两次（下游按事件记物流成本冲减）
        int n = s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("void_status", voidStatus)
                        .set("updated_at", s.nowLdt())
                        .eq("package_no", p.packageNo)
                        .eq("void_status", p.voidStatus));
        if (n == 0) {
            return;
        }
        if (PackageVoidStatus.REFUNDED.name().equals(voidStatus)) {
            refunded(p);
        } else if ("REJECTED".equals(voidStatus)) {
            log.warn("ALERT label void rejected by carrier, check package whereabouts: package={}", p.packageNo);
        }
    }

    private void refunded(PackageRow p) {
        Money fee = p.postageCost == null
                ? Money.zero(SiteContext.currency())
                : Money.of(p.postageCost, SiteContext.currency());
        boolean ret = !FulfillmentStore.outbound(p);
        s.publish(new ShippingLabelCharged(
                DomainEvent.newEventId(),
                p.packageNo,
                s.now(),
                p.packageNo,
                ret ? null : p.orderNo,
                ret ? p.bizNo : null,
                p.sellerId,
                p.provider,
                "VOID_REFUND",
                fee,
                Money.zero(SiteContext.currency()),
                s.bizCodeOfPackage(p)));
    }

    /** 重试仍在 REQUESTED 的作废（超过 5 分钟、未超上限）。 */
    int retryPending() {
        List<PackageRow> pending = s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("void_status", PackageVoidStatus.REQUESTED.name())
                .lt("updated_at", s.ldt(s.now().minus(Duration.ofMinutes(5))))
                .lt("void_attempts", MAX_ATTEMPTS)
                .last("LIMIT 200"));
        pending.forEach(p -> submit(p.packageNo));
        return pending.size();
    }
}
