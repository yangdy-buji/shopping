package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.CancelReason;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository.CancelRow;
import com.yuanyuan.supply.infrastructure.ExceptionRepository;
import com.yuanyuan.supply.infrastructure.ExceptionRepository.ExceptionRow;
import com.yuanyuan.supply.infrastructure.InboxRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoUpdate;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link SupplyExceptionApi} 的实现。工单结单与对象的处理在同一事务；换源前尽力在供应商侧取消未付款的订单（事务外，失败不阻止换源）。 */
@Service
class SupplyExceptionService implements SupplyExceptionApi {

    private static final Logger log = LoggerFactory.getLogger(SupplyExceptionService.class);

    private final ExceptionRepository repo;
    private final PurchaseOrderRepository pos;
    private final CancelRequestRepository cancelRequests;
    private final InboxRepository inbox;
    private final SupplierRepository suppliers;
    private final PurchaseOrderWriter writer;
    private final CancelProcessor cancels;
    private final SupplierCalls calls;
    private final SupplyExceptions opener;
    private final SourceHold sourceHold;
    private final Clock clock;
    private final TransactionTemplate tx;

    SupplyExceptionService(
            ExceptionRepository repo,
            PurchaseOrderRepository pos,
            CancelRequestRepository cancelRequests,
            InboxRepository inbox,
            SupplierRepository suppliers,
            PurchaseOrderWriter writer,
            CancelProcessor cancels,
            SupplierCalls calls,
            SupplyExceptions opener,
            SourceHold sourceHold,
            Clock clock,
            PlatformTransactionManager txm) {
        this.repo = repo;
        this.pos = pos;
        this.cancelRequests = cancelRequests;
        this.inbox = inbox;
        this.suppliers = suppliers;
        this.writer = writer;
        this.cancels = cancels;
        this.calls = calls;
        this.opener = opener;
        this.sourceHold = sourceHold;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    @Override
    public List<ExceptionView> list(String status, String type, int limit) {
        return repo.list(status, type, Math.max(1, Math.min(limit, 500))).stream()
                .map(SupplyExceptionService::view)
                .toList();
    }

    @Override
    public ExceptionView get(long exceptionId) {
        return view(find(exceptionId));
    }

    @Override
    public ExceptionView claim(long exceptionId, int expectedVersion, long operatorId) {
        find(exceptionId);
        if (repo.claim(exceptionId, expectedVersion, operatorId, clock.instant()) == 0) {
            throw new BizException(SupplyError.SUP_EXCEPTION_STATUS);
        }
        return get(exceptionId);
    }

    @Override
    public ExceptionView resolve(ResolveCommand cmd) {
        ExceptionRow e = find(cmd.exceptionId());
        if (RESOLVED.equals(e.status()) || e.version() != cmd.expectedVersion() || cmd.action() == null) {
            throw new BizException(SupplyError.SUP_EXCEPTION_STATUS);
        }
        if (cmd.action() == Action.SWITCH_SOURCE) {
            PoRow po = poOf(e).orElseThrow(() -> new BizException(SupplyError.SUP_EXCEPTION_STATUS));
            cancelUnpaidAtSupplier(po);
        }
        tx.executeWithoutResult(s -> {
            switch (cmd.action()) {
                case RETRY -> retry(e);
                case SWITCH_SOURCE -> {
                    PoRow po = poOf(e).orElseThrow();
                    if (!writer.switchSource(po, cmd.note())) {
                        throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
                    }
                }
                case CLOSE -> close(e, cmd);
            }
            if (repo.resolve(e.id(), e.version(), cmd.action().name(), cmd.note(), cmd.operatorId(), clock.instant())
                    == 0) {
                throw new BizException(SupplyError.SUP_EXCEPTION_STATUS);
            }
        });
        log.info(
                "supply exception {} ({} {}:{}) resolved by {}: {}",
                e.id(),
                e.type(),
                e.refType(),
                e.refId(),
                cmd.operatorId(),
                cmd.action());
        return get(e.id());
    }

    private void retry(ExceptionRow e) {
        Instant now = clock.instant();
        switch (e.refType()) {
            case SupplyExceptions.REF_PO -> {
                PoRow po = poOf(e).orElseThrow(() -> new BizException(SupplyError.SUP_PO_NOT_FOUND));
                PurchaseOrderStatus st = PurchaseOrderStatus.valueOf(po.status());
                if (st == PurchaseOrderStatus.NEEDS_ACTION) {
                    PoUpdate u = new PoUpdate(
                            null, null, false, null, null, null, null, now, "RETRY", null, null, null, null, null, null,
                            null, null);
                    if (!writer.move(po, PurchaseOrderStatus.SUBMITTING, u)) {
                        throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
                    }
                } else if (st.inSubmitLoop()) {
                    pos.reschedule(po.id(), po.status(), now, now);
                } else {
                    throw new BizException(SupplyError.SUP_EXCEPTION_STATUS);
                }
            }
            case SupplyExceptions.REF_INBOX -> inbox.reset(Long.parseLong(e.refId()), now);
            case SupplyExceptions.REF_CONNECTION -> suppliers.updateHealth(e.refId(), "UNKNOWN", null, now);
            case REF_VARIANT -> {
                // 成本暂停（S10）：恢复货源并立即按最近货源库存重算虚拟仓；offer 由运营重新上架
                if (!COST_PAUSED.equals(e.type())) {
                    throw new BizException(SupplyError.SUP_EXCEPTION_STATUS);
                }
                sourceHold.release(Long.parseLong(e.refId()), "release:" + e.id() + ":" + e.version());
            }
            case SupplyExceptions.REF_CANCEL -> {
                // 取消处理下一轮重新尝试（例如供应商刚开通了取消能力）
            }
            default -> throw new BizException(SupplyError.SUP_EXCEPTION_STATUS);
        }
    }

    @Override
    public boolean reportCostPause(CostPauseReport r) {
        StringBuilder d = new StringBuilder("cost ")
                .append(plain(r.oldCost()))
                .append(" -> ")
                .append(plain(r.newCost()))
                .append(' ')
                .append(r.newCost() == null ? "" : r.newCost().currency().getCurrencyCode());
        if (r.changeRatio() != null) {
            d.append(" (+")
                    .append(r.changeRatio()
                            .movePointRight(2)
                            .setScale(1, java.math.RoundingMode.HALF_UP)
                            .toPlainString())
                    .append("%)");
        }
        d.append("; source paused");
        for (OfferCostImpact o : r.offers()) {
            d.append("; offer ")
                    .append(o.offerId())
                    .append(": price ")
                    .append(plain(o.currentPrice()))
                    .append(", suggested ")
                    .append(plain(o.suggestedPrice()))
                    .append(o.offShelf() ? ", taken off shelf" : ", still on sale (other source)");
        }
        String detail = d.length() > 500 ? d.substring(0, 497) + "..." : d.toString();
        return opener.open(
                r.supplierId(), COST_PAUSED, REF_VARIANT, String.valueOf(r.sourceVariantId()), "COST_UP", detail);
    }

    private static String plain(com.yuanyuan.common.Money m) {
        return m == null ? "-" : m.amount().toPlainString();
    }

    private void close(ExceptionRow e, ResolveCommand cmd) {
        if (!SupplyExceptions.CANCEL_INTERCEPT.equals(e.type())) {
            return;
        }
        if (cmd.interceptSucceeded() == null) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        CancelRow r = cancelRequests
                .findCancel(e.refId())
                .orElseThrow(() -> new BizException(SupplyError.SUP_EXCEPTION_STATUS));
        PoRow po = pos.findPo(r.poNo()).orElseThrow();
        if (cmd.interceptSucceeded()) {
            PurchaseOrderStatus st = PurchaseOrderStatus.valueOf(po.status());
            Instant now = clock.instant();
            List<PurchaseOrderStatus> path = st == PurchaseOrderStatus.AWAITING_FUNDS
                    ? List.of(PurchaseOrderStatus.AWAITING_PAYMENT, PurchaseOrderStatus.CANCELLED)
                    : List.of(PurchaseOrderStatus.CANCELLED);
            if (st != PurchaseOrderStatus.CANCELLED
                    && !writer.moveAlong(po, path, PurchaseOrderService.closed(now, "INTERCEPTED"))) {
                throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
            }
        }
        cancels.resolve(r, po, cmd.interceptSucceeded(), "manual intercept");
    }

    /** 换源前：未付款（已付的不取消，退款由运营与供应商核对）且供应商支持付款前取消时，尽力取消供应商侧订单（失败只记日志）。 */
    private void cancelUnpaidAtSupplier(PoRow po) {
        if (po.extOrderId() == null
                || PurchaseOrderWriter.paid(po)
                || !PurchaseOrderStatus.valueOf(po.status()).beforeAcceptance()
                || !calls.declares(
                        po.providerCode(), po.connectionId(), SupplierCapability.ORDER_CANCEL_BEFORE_PAYMENT)) {
            return;
        }
        try {
            calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.orders()
                            .cancel(
                                    ctx,
                                    SupplierOrderRef.of(po.extOrderId(), po.poNo()),
                                    CancelReason.SOURCE_SWITCHED));
        } catch (SpiException ex) {
            log.warn("purchase order {} cancel before switching failed: {}", po.poNo(), ex.kind());
        }
    }

    private Optional<PoRow> poOf(ExceptionRow e) {
        return SupplyExceptions.REF_PO.equals(e.refType()) ? pos.findPo(e.refId()) : Optional.empty();
    }

    private ExceptionRow find(long id) {
        return repo.find(id).orElseThrow(() -> new BizException(SupplyError.SUP_EXCEPTION_NOT_FOUND));
    }

    static ExceptionView view(ExceptionRow r) {
        return new ExceptionView(
                r.id(),
                r.supplierId(),
                r.type(),
                r.refType(),
                r.refId(),
                r.reasonCode(),
                r.detail(),
                r.assignee(),
                r.status(),
                r.resolution(),
                r.resolveNote(),
                r.slaDueAt(),
                r.resolvedBy(),
                r.resolvedAt(),
                r.version(),
                r.createdAt());
    }
}
