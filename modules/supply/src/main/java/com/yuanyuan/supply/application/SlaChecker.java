package com.yuanyuan.supply.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.supply.PurchaseOrderDelayed;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 提交 SLA（worker supply.sla-check 每 15 分钟；供应链页「采购下单」第 8 步）：
 *
 * <ul>
 *   <li>提交超过 2 小时未受理 → 工单 SLA_NOT_ACCEPTED；受理超过 24 小时未发货 → 工单 SLA_NOT_SHIPPED；
 *   <li>对买家承诺的最晚发货时间已过仍未发货 → 发 {@code PurchaseOrderDelayed}（每张采购单一次，用 SLA_PAST_PROMISE 工单去重），新的预计发货时间
 *       = 现在 + 供应商的承诺发货天数（为 0 时为空，履约按默认顺延）。履约（S6）据此走现有延迟通知。
 * </ul>
 */
@Component
public class SlaChecker {

    static final Duration NOT_ACCEPTED_AFTER = Duration.ofHours(2);
    static final Duration NOT_SHIPPED_AFTER = Duration.ofHours(24);
    static final String PAST_PROMISE = "SLA_PAST_PROMISE";

    private final PurchaseOrderQueries poQueries;
    private final SupplierRepository suppliers;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    public SlaChecker(
            PurchaseOrderQueries poQueries,
            SupplierRepository suppliers,
            SupplyExceptions exceptions,
            SupplySettings settings,
            ApplicationEventPublisher events,
            Clock clock,
            PlatformTransactionManager txm) {
        this.poQueries = poQueries;
        this.suppliers = suppliers;
        this.exceptions = exceptions;
        this.settings = settings;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    /** @return 新开的工单与发出的延迟事件数 */
    public int runDue() {
        if (!settings.enabled()) {
            return 0;
        }
        Instant now = clock.instant();
        int n = 0;
        for (PoRow po : poQueries.notAcceptedSince(now.minus(NOT_ACCEPTED_AFTER), 500)) {
            n += open(
                    po, SupplyExceptions.SLA_NOT_ACCEPTED, "submitted " + po.submittedAt() + ", status " + po.status());
        }
        for (PoRow po : poQueries.notShippedSince(now.minus(NOT_SHIPPED_AFTER), 500)) {
            n += open(po, SupplyExceptions.SLA_NOT_SHIPPED, "accepted " + po.acceptedAt());
        }
        for (PoRow po : poQueries.pastPromise(now, 500)) {
            n += Boolean.TRUE.equals(tx.execute(s -> delayed(po, now))) ? 1 : 0;
        }
        return n;
    }

    private int open(PoRow po, String type, String detail) {
        Boolean opened = tx.execute(
                s -> exceptions.open(po.supplierId(), type, SupplyExceptions.REF_PO, po.poNo(), type, detail));
        return Boolean.TRUE.equals(opened) ? 1 : 0;
    }

    private boolean delayed(PoRow po, Instant now) {
        if (PurchaseOrderStatus.valueOf(po.status()).terminal()) {
            return false;
        }
        if (!exceptions.open(
                po.supplierId(),
                PAST_PROMISE,
                SupplyExceptions.REF_PO,
                po.poNo(),
                "PAST_PROMISE",
                "promised ship-by " + po.promisedShipBy() + " passed")) {
            return false;
        }
        int slaDays =
                suppliers.findSupplier(po.supplierId()).map(s -> s.slaDays()).orElse(0);
        Instant newShipBy = slaDays > 0 ? now.plus(Duration.ofDays(slaDays)) : null;
        events.publishEvent(new PurchaseOrderDelayed(
                DomainEvent.newEventId(),
                po.poNo(),
                now,
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                newShipBy,
                "SUPPLIER_DELAY",
                po.bizCode()));
        return true;
    }
}
