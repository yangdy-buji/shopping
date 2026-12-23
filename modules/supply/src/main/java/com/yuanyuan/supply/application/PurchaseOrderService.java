package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.supply.PurchaseOrderCancelResolved;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AddressOutcome;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.domain.SourceRouter.DemandLine;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository.CancelRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.LineRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoUpdate;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@link PurchaseOrderApi} 的实现（履约 S6 调用）。供应商调用不在数据库事务里。 */
@Service
class PurchaseOrderService implements PurchaseOrderApi {

    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 同步作废的取消请求在 detail 里的标记（重放时仍返回 VOIDED）。 */
    static final String VOIDED_MARK = "VOIDED";

    private final PurchaseOrderRepository pos;
    private final CancelRequestRepository cancelRequests;
    private final PurchaseOrderWriter writer;
    private final ShipToCodec codec;
    private final SupplierCalls calls;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    PurchaseOrderService(
            PurchaseOrderRepository pos,
            CancelRequestRepository cancelRequests,
            PurchaseOrderWriter writer,
            ShipToCodec codec,
            SupplierCalls calls,
            SupplySettings settings,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock,
            PlatformTransactionManager txm) {
        this.pos = pos;
        this.cancelRequests = cancelRequests;
        this.writer = writer;
        this.codec = codec;
        this.calls = calls;
        this.settings = settings;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    // ---------------------------------------------------------------- 建单

    @Override
    public PurchaseOrderView createForDelivery(CreatePurchaseOrderCommand cmd) {
        validate(cmd);
        Optional<PoRow> existing = pos.currentForDelivery(cmd.deliveryNo());
        if (existing.isPresent()) {
            return view(existing.get());
        }
        if (!settings.enabled()) {
            throw new BizException(SupplyError.SUP_DISABLED);
        }
        List<DemandLine> demand = cmd.lines().stream()
                .map(l -> new DemandLine(l.itemId(), l.offerId(), l.quantity()))
                .toList();
        try {
            PoRow po = tx.execute(s -> writer.createRouted(
                            new PurchaseOrderWriter.RouteTemplate(
                                    cmd.deliveryNo(),
                                    cmd.fulfillmentNo(),
                                    cmd.orderNo(),
                                    cmd.sellerId(),
                                    cmd.warehouseId(),
                                    codec.encrypt(cmd.shipTo()),
                                    trimTo(cmd.shipTo().state(), 8),
                                    ShipToCodec.zip3(cmd.shipTo()),
                                    cmd.addressVersion(),
                                    cmd.promisedShipBy(),
                                    cmd.bizCode(),
                                    null),
                            demand,
                            1,
                            Set.of(),
                            Set.of())
                    .orElseThrow(() -> new BizException(SupplyError.SUP_NO_SOURCE)));
            return view(po);
        } catch (DuplicateKeyException e) {
            // 并发的同一发货单：返回已建的那张
            return view(pos.currentForDelivery(cmd.deliveryNo()).orElseThrow(() -> e));
        }
    }

    private static void validate(CreatePurchaseOrderCommand cmd) {
        boolean ok = cmd.deliveryNo() != null
                && !cmd.deliveryNo().isBlank()
                && cmd.deliveryNo().length() <= 32
                && cmd.orderNo() != null
                && cmd.fulfillmentNo() != null
                && cmd.lines() != null
                && !cmd.lines().isEmpty()
                && cmd.lines().stream().allMatch(l -> l.quantity() > 0)
                && cmd.lines().stream().map(Line::itemId).distinct().count()
                        == cmd.lines().size()
                && cmd.shipTo() != null
                && cmd.shipTo().name() != null
                && cmd.shipTo().line1() != null
                && cmd.shipTo().city() != null
                && cmd.shipTo().postalCode() != null
                && cmd.shipTo().country() != null
                && cmd.bizCode() != null
                && !cmd.bizCode().isBlank();
        if (!ok) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    // ---------------------------------------------------------------- 取消

    @Override
    public CancelResult requestCancel(CancelCommand cmd) {
        if (cmd.requestNo() == null
                || cmd.requestNo().isBlank()
                || cmd.requestNo().length() > 40
                || cmd.deliveryNo() == null) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        Optional<CancelRow> replay = cancelRequests.findCancel(cmd.requestNo());
        if (replay.isPresent()) {
            CancelRow r = replay.get();
            boolean voided = "SUCCEEDED".equals(r.status()) && VOIDED_MARK.equals(r.detail());
            return new CancelResult(voided ? CancelDecision.VOIDED : CancelDecision.PENDING, r.poNo());
        }
        Optional<PoRow> found = pos.currentForDelivery(cmd.deliveryNo());
        if (found.isEmpty()) {
            return new CancelResult(CancelDecision.NOT_FOUND, null);
        }
        CancelDecision decision =
                tx.execute(s -> decideCancel(cmd, pos.findPo(found.get().id()).orElseThrow()));
        return new CancelResult(decision, found.get().poNo());
    }

    private CancelDecision decideCancel(CancelCommand cmd, PoRow po) {
        Instant now = clock.instant();
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        String lines = JSON.writeValueAsString(cmd.lines() == null ? List.of() : cmd.lines());
        boolean nothingAtSupplier = status == PurchaseOrderStatus.REJECTED || status == PurchaseOrderStatus.CANCELLED;
        if (status == PurchaseOrderStatus.PENDING) {
            nothingAtSupplier = writer.move(po, PurchaseOrderStatus.CANCELLED, closed(now, "VOID"));
        }
        if (nothingAtSupplier) {
            cancelRequests.insertCancel(cancelRow(cmd, po, lines, "SUCCEEDED", VOIDED_MARK), now, now);
            log.info("purchase order {} voided for cancel request {}", po.poNo(), cmd.requestNo());
            return CancelDecision.VOIDED;
        }
        if (status == PurchaseOrderStatus.SHIPPED || status == PurchaseOrderStatus.DELIVERED) {
            cancelRequests.insertCancel(cancelRow(cmd, po, lines, "FAILED", "SHIPPED"), now, now);
            events.publishEvent(resolved(cmd.requestNo(), po, cmd.lines(), false, now));
            return CancelDecision.PENDING;
        }
        cancelRequests.insertCancel(cancelRow(cmd, po, lines, "PENDING", null), null, now);
        if (status == PurchaseOrderStatus.AWAITING_PAYMENT || status == PurchaseOrderStatus.AWAITING_FUNDS) {
            // 不再付款，交给取消处理（supply.po-cancel）
            pos.reschedule(po.id(), po.status(), null, now);
        }
        log.info("purchase order {} cancel requested ({}), status {}", po.poNo(), cmd.requestNo(), status);
        return CancelDecision.PENDING;
    }

    private CancelRow cancelRow(CancelCommand cmd, PoRow po, String lines, String status, String detail) {
        return new CancelRow(
                ids.nextId(), po.supplierId(), cmd.requestNo(), po.poNo(), po.deliveryNo(), lines, status, detail, 0);
    }

    static PoUpdate closed(Instant now, String action) {
        return new PoUpdate(
                null, null, false, null, null, null, null, null, action, null, null, null, null, null, null, now, null);
    }

    static PurchaseOrderCancelResolved resolved(
            String requestNo, PoRow po, List<CancelLine> lines, boolean success, Instant now) {
        return new PurchaseOrderCancelResolved(
                DomainEvent.newEventId(),
                requestNo,
                now,
                requestNo,
                po.poNo(),
                po.deliveryNo(),
                (lines == null ? List.<CancelLine>of() : lines)
                        .stream()
                                .map(l -> new PurchaseOrderCancelResolved.Line(l.itemId(), l.quantity(), success))
                                .toList(),
                po.bizCode());
    }

    // ---------------------------------------------------------------- 改址

    @Override
    public AddressResult updateShipTo(UpdateShipToCommand cmd) {
        if (cmd.changeNo() == null
                || cmd.changeNo().isBlank()
                || cmd.changeNo().length() > 64
                || cmd.shipTo() == null) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        Optional<PoRow> found = pos.currentForDelivery(cmd.deliveryNo());
        if (found.isEmpty()) {
            return new AddressResult(AddressDecision.NOT_FOUND, null);
        }
        PoRow po = found.get();
        if (cmd.changeNo().equals(po.addressChangeNo()) && po.addressVersion() == cmd.newAddressVersion()) {
            return new AddressResult(AddressDecision.UPDATED, po.poNo());
        }
        if (cmd.newAddressVersion() <= po.addressVersion()) {
            return new AddressResult(AddressDecision.VERSION_MISMATCH, po.poNo());
        }
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        if (status == PurchaseOrderStatus.PENDING) {
            return new AddressResult(
                    writeShipTo(po, cmd) ? AddressDecision.UPDATED : AddressDecision.VERSION_MISMATCH, po.poNo());
        }
        boolean updatable = po.extOrderId() != null
                && !status.terminal()
                && status != PurchaseOrderStatus.SHIPPED
                && calls.declares(po.providerCode(), po.connectionId(), SupplierCapability.ADDRESS_UPDATE_AFTER_SUBMIT);
        if (!updatable) {
            return new AddressResult(AddressDecision.REJECTED_SUBMITTED, po.poNo());
        }
        AddressOutcome outcome;
        try {
            outcome = calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.orders()
                            .updateAddress(
                                    ctx,
                                    SupplierOrderRef.of(po.extOrderId(), po.poNo()),
                                    ShipToCodec.toContract(cmd.shipTo())));
        } catch (SpiException e) {
            log.warn("purchase order {} address update failed: {}", po.poNo(), e.kind());
            return new AddressResult(AddressDecision.REJECTED_SUBMITTED, po.poNo());
        }
        if (outcome.result() != AddressOutcome.Result.UPDATED) {
            return new AddressResult(AddressDecision.REJECTED_SUBMITTED, po.poNo());
        }
        PoRow fresh = pos.findPo(po.id()).orElseThrow();
        return new AddressResult(
                writeShipTo(fresh, cmd) ? AddressDecision.UPDATED : AddressDecision.VERSION_MISMATCH, po.poNo());
    }

    private boolean writeShipTo(PoRow po, UpdateShipToCommand cmd) {
        ShipToDto s = cmd.shipTo();
        return pos.updateShipTo(
                        po.id(),
                        po.status(),
                        po.version(),
                        codec.encrypt(s),
                        trimTo(s.state(), 8),
                        ShipToCodec.zip3(s),
                        cmd.newAddressVersion(),
                        cmd.changeNo(),
                        clock.instant())
                > 0;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    public PurchaseOrderView get(String poNo) {
        return view(pos.findPo(poNo).orElseThrow(() -> new BizException(SupplyError.SUP_PO_NOT_FOUND)));
    }

    @Override
    public List<PurchaseOrderView> listByOrder(String orderNo) {
        return pos.listByOrder(orderNo).stream().map(this::view).toList();
    }

    PurchaseOrderView view(PoRow po) {
        Currency cur = Currency.getInstance(po.currency());
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        boolean addressUpdatable = status == PurchaseOrderStatus.PENDING
                || (po.extOrderId() != null
                        && !status.terminal()
                        && status != PurchaseOrderStatus.SHIPPED
                        && calls.declares(
                                po.providerCode(), po.connectionId(), SupplierCapability.ADDRESS_UPDATE_AFTER_SUBMIT));
        List<LineRow> lines = pos.lines(po.id());
        return new PurchaseOrderView(
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                po.routeSeq(),
                po.supplierId(),
                po.providerCode(),
                po.connectionId(),
                po.status(),
                Money.of(po.expectedTotal(), cur),
                Money.of(po.maxAcceptableTotal(), cur),
                po.actualTotal() == null ? null : Money.of(po.actualTotal(), cur),
                po.addressVersion(),
                addressUpdatable,
                po.rejectCode(),
                po.promisedShipBy(),
                po.createdAt(),
                lines.stream()
                        .map(l -> new PoLineView(
                                l.itemId(),
                                l.offerId(),
                                l.bindingId(),
                                l.extVariantId(),
                                l.orderQty(),
                                l.qty(),
                                Money.of(l.expectedUnitCost(), cur),
                                l.actualUnitCost() == null ? null : Money.of(l.actualUnitCost(), cur)))
                        .toList(),
                po.bizCode());
    }

    private static String trimTo(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
