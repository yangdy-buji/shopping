package com.yuanyuan.supply.application;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.CancelOutcome;
import com.yuanyuan.spi.supply.CancelReason;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.supply.api.PurchaseOrderApi.CancelLine;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository.CancelRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 处理待定的取消请求（worker 任务 supply.po-cancel 每 30 秒调用 {@link #runDue()}；卡 S3 步骤 8）。
 *
 * <ul>
 *   <li>采购单已取消 / 被拒：成功；已发货：失败；待提交：作废（成功）；
 *   <li>提交中：等它走到待付款或受理（提交循环看到待处理的取消就不付款）；
 *   <li>待付款 / 待充值 / 需人工：声明 ORDER_CANCEL_BEFORE_PAYMENT 且已有供应商订单号时调 {@code cancel}，否则开人工拦截工单 CANCEL_INTERCEPT；
 *   <li>已受理 / 履约中：声明 ORDER_CANCEL_AFTER_PAYMENT 时调 {@code cancel}，否则开 CANCEL_INTERCEPT 工单（运营联系供应商，在工单里给出结果）；
 *   <li>供应商取消成功 → 采购单 CANCELLED、请求 SUCCEEDED；拒绝 → 请求 FAILED、提交循环恢复；结果确定时发 {@code PurchaseOrderCancelResolved}。
 * </ul>
 */
@Component
public class CancelProcessor {

    private static final Logger log = LoggerFactory.getLogger(CancelProcessor.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PurchaseOrderRepository pos;
    private final CancelRequestRepository cancelRequests;
    private final PurchaseOrderWriter writer;
    private final SupplierCalls calls;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    public CancelProcessor(
            PurchaseOrderRepository pos,
            CancelRequestRepository cancelRequests,
            PurchaseOrderWriter writer,
            SupplierCalls calls,
            SupplyExceptions exceptions,
            SupplySettings settings,
            ApplicationEventPublisher events,
            Clock clock,
            PlatformTransactionManager txm) {
        this.pos = pos;
        this.cancelRequests = cancelRequests;
        this.writer = writer;
        this.calls = calls;
        this.exceptions = exceptions;
        this.settings = settings;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    public int runDue() {
        if (!settings.enabled()) {
            return 0;
        }
        // 按 id 游标扫完全部待处理请求（全局 review，变更 iteration-5 #860）：原先固定取最早 50 条，
        // 等提交、租约中、调用失败而长期待处理的请求占满队头后，新的请求永远轮不到
        int seen = 0;
        long cursor = 0;
        while (true) {
            List<CancelRow> page = cancelRequests.pendingCancels(cursor, CANCEL_PAGE);
            for (CancelRow r : page) {
                try {
                    process(r);
                } catch (RuntimeException e) {
                    log.error("cancel request {} failed", r.requestNo(), e);
                }
            }
            seen += page.size();
            if (page.size() < CANCEL_PAGE) {
                return seen;
            }
            cursor = page.getLast().id();
        }
    }

    static final int CANCEL_PAGE = 50;

    void process(CancelRow r) {
        Optional<PoRow> found = pos.findPo(r.poNo());
        if (found.isEmpty()) {
            return;
        }
        PoRow po = found.get();
        Instant now = clock.instant();
        if (po.leaseUntil() != null && po.leaseUntil().isAfter(now)) {
            return;
        }
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        switch (status) {
            case CANCELLED, REJECTED -> tx.executeWithoutResult(s -> resolve(r, po, true, status.name()));
            case SHIPPED, DELIVERED -> tx.executeWithoutResult(s -> resolve(r, po, false, status.name()));
            case PENDING ->
                tx.executeWithoutResult(s -> {
                    if (writer.move(po, PurchaseOrderStatus.CANCELLED, PurchaseOrderService.closed(now, "VOID"))) {
                        resolve(r, po, true, "VOIDED");
                    }
                });
            case SUBMITTING -> {
                // 等提交循环走到待付款或受理
            }
            default -> cancelAtSupplier(r, po, status);
        }
    }

    /**
     * 到供应商侧取消采购单：受理前要求能力 ORDER_CANCEL_BEFORE_PAYMENT，之后要求 ORDER_CANCEL_AFTER_PAYMENT；
     * 没有供应商单号或没声明的开 CANCEL_INTERCEPT 异常转人工。
     * 以 CUSTOMER_REQUEST 调用 cancel：错误为 UNSUPPORTED / INVALID_REQUEST 的开 CANCEL_INTERCEPT 异常，其余错误只记日志等下一轮。
     * 事务内记调用日志：CANCELLED 把采购单推到 CANCELLED（AWAITING_FUNDS 先经 AWAITING_PAYMENT）并按成功结单；REFUSED 按失败结单，
     * 仍在提交循环且未排期的立即重新排期；PENDING 等下一轮。
     * 结单时发 PurchaseOrderCancelResolved 事件。
     */
    private void cancelAtSupplier(CancelRow r, PoRow po, PurchaseOrderStatus status) {
        SupplierCapability needed = status.beforeAcceptance()
                ? SupplierCapability.ORDER_CANCEL_BEFORE_PAYMENT
                : SupplierCapability.ORDER_CANCEL_AFTER_PAYMENT;
        if (po.extOrderId() == null || !calls.declares(po.providerCode(), po.connectionId(), needed)) {
            tx.executeWithoutResult(s -> exceptions.open(
                    po.supplierId(),
                    SupplyExceptions.CANCEL_INTERCEPT,
                    SupplyExceptions.REF_CANCEL,
                    r.requestNo(),
                    needed.name(),
                    "po " + po.poNo() + " status " + status));
            return;
        }
        CancelOutcome outcome;
        try {
            outcome = calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.orders()
                            .cancel(
                                    ctx,
                                    SupplierOrderRef.of(po.extOrderId(), po.poNo()),
                                    CancelReason.CUSTOMER_REQUEST));
        } catch (SpiException e) {
            log.warn("purchase order {} cancel failed: {}", po.poNo(), e.kind());
            if (e.kind() == SpiException.Kind.UNSUPPORTED || e.kind() == SpiException.Kind.INVALID_REQUEST) {
                tx.executeWithoutResult(s -> exceptions.open(
                        po.supplierId(),
                        SupplyExceptions.CANCEL_INTERCEPT,
                        SupplyExceptions.REF_CANCEL,
                        r.requestNo(),
                        e.kind().name(),
                        "po " + po.poNo()));
            }
            return;
        }
        tx.executeWithoutResult(s -> {
            PoRow cur = pos.findPo(po.id()).orElseThrow();
            writer.recordCall(cur, "CANCEL", outcome.result().name(), outcome.detail());
            switch (outcome.result()) {
                case CANCELLED -> {
                    if (cancelPo(cur)) {
                        resolve(r, cur, true, "CANCELLED");
                    }
                }
                case REFUSED -> {
                    resolve(r, cur, false, "REFUSED " + outcome.detail());
                    PurchaseOrderStatus st = PurchaseOrderStatus.valueOf(cur.status());
                    if (st.inSubmitLoop() && cur.nextAttemptAt() == null) {
                        pos.reschedule(cur.id(), cur.status(), clock.instant(), clock.instant());
                    }
                }
                case PENDING -> {
                    // 供应商异步处理：下一轮再看（订单状态推送或对账会把采购单推到 CANCELLED）
                }
            }
        });
    }

    /** 供应商侧已取消：沿允许的边把采购单推到 CANCELLED。 */
    private boolean cancelPo(PoRow po) {
        Instant now = clock.instant();
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        if (status == PurchaseOrderStatus.AWAITING_FUNDS) {
            return writer.moveAlong(
                    po,
                    List.of(PurchaseOrderStatus.AWAITING_PAYMENT, PurchaseOrderStatus.CANCELLED),
                    PurchaseOrderService.closed(now, "CANCEL"));
        }
        return writer.move(po, PurchaseOrderStatus.CANCELLED, PurchaseOrderService.closed(now, "CANCEL"));
    }

    /** 工单处理（人工拦截结果）与本类共用：请求结单并发结果事件。 */
    public void resolve(CancelRow r, PoRow po, boolean success, String detail) {
        Instant now = clock.instant();
        if (cancelRequests.resolveCancel(r.id(), r.version(), success ? "SUCCEEDED" : "FAILED", detail, now) == 0) {
            return;
        }
        List<CancelLine> lines = lines(r);
        events.publishEvent(PurchaseOrderService.resolved(r.requestNo(), po, lines, success, now));
        log.info("cancel request {} for po {} resolved: {} ({})", r.requestNo(), po.poNo(), success, detail);
    }

    static List<CancelLine> lines(CancelRow r) {
        if (r.linesJson() == null) {
            return List.of();
        }
        List<Map<String, Object>> raw =
                JSON.readValue(r.linesJson(), new TypeReference<List<Map<String, Object>>>() {});
        return raw.stream()
                .map(m ->
                        new CancelLine(((Number) m.get("itemId")).longValue(), ((Number) m.get("quantity")).intValue()))
                .toList();
    }
}
