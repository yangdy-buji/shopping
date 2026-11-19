package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 直发交接（平台 SPI 计划 S6 步骤 2，评审页 B1「在履约单可发货时调用供应链的 api」；任务 {@code fulfillment.supplier-handoff}）：
 * 扫 {@code ship_mode = 'SUPPLIER' AND status = 'PENDING_LABEL' AND auto_label_at <= now AND supplier_po_no IS NULL} 且无售后 / 风控 / 争议暂停的发货单，
 * 逐张在事务内加行锁复核后调 {@code PurchaseOrderApi.createForDelivery}（幂等键 deliveryNo，供应链只落库），写回 supplier_po_no、handoff_at。
 * 失败在独立事务里 handoff_attempts + 1 并按 2^次数 分钟退避；达到 {@link #MAX_ATTEMPTS} 次置 supplier_issue = HANDOFF_FAILED 并告警（进待办）。
 * 冷静期内取消的发货单已被拦截（不再是 PENDING_LABEL）或带售后暂停，不会交接，所以不产生采购单。开关 {@code supply.handoff} 关闭时跳过。
 * worker 外壳在 {@link FulfillmentJobs}；集成测试在 web 角色直接调 {@link #runDue()}。
 */
@Component
public class SupplierHandoffService {

    private static final Logger log = LoggerFactory.getLogger(SupplierHandoffService.class);
    static final String FLAG = "supply.handoff";
    static final int MAX_ATTEMPTS = 5;
    static final String HANDOFF_FAILED = "HANDOFF_FAILED";

    private final FulfillmentStore s;
    private final DropshipSupply supply;
    private final FeatureFlags flags;
    private final TransactionTemplate tx;
    private final TransactionTemplate requiresNew;

    SupplierHandoffService(
            FulfillmentStore s, DropshipSupply supply, FeatureFlags flags, PlatformTransactionManager txm) {
        this.s = s;
        this.supply = supply;
        this.flags = flags;
        this.tx = new TransactionTemplate(txm);
        this.requiresNew = new TransactionTemplate(txm);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 处理到期的直发发货单（每轮最多 100 张），返回交接成功数。 */
    public int runDue() {
        if (!flags.isOn(FLAG)) {
            return 0;
        }
        List<DeliveryOrderRow> due = s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .eq("ship_mode", SupplierShipMode.SUPPLIER)
                .eq("status", DeliveryStatus.PENDING_LABEL.name())
                .le("auto_label_at", s.nowLdt())
                .isNull("supplier_po_no")
                .isNull("aftersale_hold")
                .eq("risk_hold", 0)
                .isNull("dispute_hold")
                .lt("handoff_attempts", MAX_ATTEMPTS)
                .orderByAsc("auto_label_at")
                .last("LIMIT 100"));
        int ok = 0;
        for (DeliveryOrderRow d : due) {
            // 逐张隔离：失败在 handoff 内记次数与退避，不影响后面的单
            if (handoff(d.deliveryNo)) {
                ok++;
            }
        }
        return ok;
    }

    /** 交接一张发货单；返回是否已交接（含并发下别的实例已交接）。 */
    boolean handoff(String deliveryNo) {
        try {
            Boolean done = tx.execute(t -> {
                DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
                if (!due(d)) {
                    return d.supplierPoNo != null;
                }
                List<DeliveryItemRow> open = s.items(d.deliveryNo).stream()
                        .filter(i -> FulfillmentStore.remaining(i).signum() > 0)
                        .toList();
                if (open.isEmpty()) {
                    return false;
                }
                PurchaseOrderView po = supply.create(d, open);
                s.deliveries.update(
                        null,
                        new UpdateWrapper<DeliveryOrderRow>()
                                .set("supplier_po_no", po.poNo())
                                .set("handoff_at", s.nowLdt())
                                .set("supplier_issue", null)
                                .set("updated_at", s.nowLdt())
                                .setSql("version = version + 1")
                                .eq("delivery_no", d.deliveryNo)
                                .isNull("supplier_po_no"));
                supply.count("handoff", "SUCCEEDED", d);
                log.info("dropship delivery handed off: delivery={} po={}", d.deliveryNo, po.poNo());
                return true;
            });
            return Boolean.TRUE.equals(done);
        } catch (RuntimeException e) {
            recordFailure(deliveryNo, e);
            return false;
        }
    }

    /** 行锁内复核：仍待交接、没有暂停（与拦截、改址、售后暂停的并发由行锁串行化）。 */
    private boolean due(DeliveryOrderRow d) {
        return SupplierShipMode.isSupplier(d)
                && d.supplierPoNo == null
                && DeliveryStatus.PENDING_LABEL.name().equals(d.status)
                && d.aftersaleHold == null
                && !Boolean.TRUE.equals(d.riskHold)
                && d.disputeHold == null
                && d.autoLabelAt != null
                && !d.autoLabelAt.isAfter(s.nowLdt());
    }

    /** 失败计数放独立事务（建单事务已回滚）；按 2^次数 分钟退避，达到上限进待办。 */
    private void recordFailure(String deliveryNo, RuntimeException e) {
        String code = e instanceof BizException b ? b.code() : e.getClass().getSimpleName();
        requiresNew.executeWithoutResult(t -> {
            DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
            int attempts = (d.handoffAttempts == null ? 0 : d.handoffAttempts) + 1;
            boolean exhausted = attempts >= MAX_ATTEMPTS;
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("handoff_attempts", attempts)
                            .set(exhausted, "supplier_issue", HANDOFF_FAILED)
                            .set(!exhausted, "auto_label_at", s.ldt(s.now().plus(Duration.ofMinutes(1L << attempts))))
                            .set("updated_at", s.nowLdt())
                            .eq("delivery_no", deliveryNo)
                            .isNull("supplier_po_no"));
            supply.count("handoff", exhausted ? "EXHAUSTED" : "FAILED", d);
            if (exhausted) {
                log.warn(
                        "ALERT dropship handoff failed {} times, manual handling required: delivery={} error={}",
                        attempts,
                        deliveryNo,
                        code);
            } else {
                log.warn("dropship handoff failed: delivery={} attempt={} error={}", deliveryNo, attempts, code);
            }
        });
    }
}
