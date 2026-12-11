package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.supply.api.PurchaseOrderBoardApi;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.ExceptionRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderCallRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseShipmentRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** {@link PurchaseOrderBoardApi} 的实现（只读；平台 SPI 计划 S8，platform-spi #392）。 */
@Service
class PurchaseOrderBoardService implements PurchaseOrderBoardApi {

    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderBoardService.class);

    /** 待提交积压：待提交超过这么久（提交循环每 30 秒一轮）。 */
    static final Duration PENDING_BACKLOG_AFTER = Duration.ofMinutes(30);

    /** 待付款积压：待付款或待充值、提交超过这么久。 */
    static final Duration PAYMENT_BACKLOG_AFTER = Duration.ofHours(2);

    /** 付款后未发货：受理超过这么久仍未发货（供应链页「监控告警」）。 */
    static final Duration NOT_SHIPPED_AFTER = Duration.ofHours(24);

    /** 续传状态里的阶段名：只取 stage / step / phase 的短值，不给原文（可能含供应商侧信息）。 */
    private static final Pattern STAGE = Pattern.compile("\"(?:stage|step|phase)\"\\s*:\\s*\"([A-Za-z0-9_.-]{1,40})\"");

    private final PurchaseOrderRepository pos;
    private final PurchaseOrderQueries poQueries;
    private final PurchaseShipmentRepository poShipments;
    private final PurchaseOrderCallRepository poCalls;
    private final SupplierRepository suppliers;
    private final ExceptionRepository exceptions;
    private final ShipToCodec codec;
    private final Clock clock;

    PurchaseOrderBoardService(
            PurchaseOrderRepository pos,
            PurchaseOrderQueries poQueries,
            PurchaseShipmentRepository poShipments,
            PurchaseOrderCallRepository poCalls,
            SupplierRepository suppliers,
            ExceptionRepository exceptions,
            ShipToCodec codec,
            Clock clock) {
        this.pos = pos;
        this.poQueries = poQueries;
        this.poShipments = poShipments;
        this.poCalls = poCalls;
        this.suppliers = suppliers;
        this.exceptions = exceptions;
        this.codec = codec;
        this.clock = clock;
    }

    @Override
    public BoardView board() {
        Instant now = clock.instant();
        Map<String, Long> open = poQueries.countOpenByStatus();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String s : BOARD_STATUSES) {
            counts.put(s, open.getOrDefault(s, 0L));
        }
        return new BoardView(
                counts,
                poQueries.countOlderThan(List.of("PENDING"), "created_at", now.minus(PENDING_BACKLOG_AFTER)),
                poQueries.countOlderThan(
                        List.of("AWAITING_PAYMENT", "AWAITING_FUNDS"),
                        "submitted_at",
                        now.minus(PAYMENT_BACKLOG_AFTER)),
                poQueries.countAcceptedNotShippedBefore(now.minus(NOT_SHIPPED_AFTER)),
                now);
    }

    @Override
    public List<PoSummary> list(String status, Long supplierId, String keyword, int limit) {
        String st = status == null || status.isBlank() ? null : status.trim();
        if (st != null) {
            try {
                PurchaseOrderStatus.valueOf(st);
            } catch (IllegalArgumentException e) {
                throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
            }
        }
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        Map<Long, String> names = new HashMap<>();
        return poQueries.search(st, supplierId, kw, Math.max(1, Math.min(limit, 200))).stream()
                .map(po -> summary(po, names))
                .toList();
    }

    @Override
    public PoDetail detail(String poNo) {
        PoRow po = pos.findPo(poNo == null ? "" : poNo.trim())
                .orElseThrow(() -> new BizException(SupplyError.SUP_PO_NOT_FOUND));
        Currency cur = Currency.getInstance(po.currency());
        return new PoDetail(
                summary(po, new HashMap<>()),
                po.fulfillmentNo(),
                po.bizCode(),
                po.extOrderId(),
                po.routeSeq(),
                po.attempt(),
                po.nextAttemptAt(),
                po.lastAction(),
                po.submittedAt(),
                po.acceptedAt(),
                po.shippedAt(),
                po.deliveredAt(),
                po.closedAt(),
                pos.lines(po.id()).stream()
                        .map(l -> new PoLine(
                                l.itemId(),
                                l.offerId(),
                                l.extVariantId(),
                                l.orderQty(),
                                l.qty(),
                                Money.of(l.expectedUnitCost(), cur),
                                l.actualUnitCost() == null ? null : Money.of(l.actualUnitCost(), cur)))
                        .toList(),
                poShipments.shipments(po.id()).stream()
                        .map(s -> new PoShipment(
                                s.trackingNo(),
                                s.carrierCode(),
                                s.extCarrierName(),
                                s.status(),
                                s.shippedAt(),
                                s.deliveredAt()))
                        .toList(),
                poCalls.calls(po.id()).stream()
                        .map(c -> new PoCall(c.operation(), c.outcome(), c.detail(), c.createdAt()))
                        .toList(),
                exceptions.byRef("PO", po.poNo()).stream()
                        .map(e -> new PoException(e.id(), e.type(), e.reasonCode(), e.status(), e.slaDueAt()))
                        .toList());
    }

    private PoSummary summary(PoRow po, Map<Long, String> names) {
        Currency cur = Currency.getInstance(po.currency());
        String supplierName = names.computeIfAbsent(
                po.supplierId(),
                id -> suppliers
                        .findSupplier(id)
                        .map(SupplierRepository.SupplierRow::name)
                        .orElse(""));
        return new PoSummary(
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                po.supplierId(),
                supplierName,
                po.providerCode(),
                po.connectionId(),
                po.status(),
                stage(po.adapterState()),
                Money.of(po.expectedTotal(), cur),
                po.actualTotal() == null ? null : Money.of(po.actualTotal(), cur),
                masked(po),
                po.rejectCode(),
                po.lastError(),
                po.promisedShipBy(),
                po.createdAt());
    }

    /** 续传状态的阶段名（原文不出模块）。 */
    static String stage(String adapterState) {
        if (adapterState == null) {
            return null;
        }
        Matcher m = STAGE.matcher(adapterState);
        return m.find() ? m.group(1) : null;
    }

    private String masked(PoRow po) {
        String name = "";
        try {
            ShipToDto to = codec.decrypt(po.shipToEnc());
            name = to == null || to.name() == null ? "" : PiiMasker.maskName(to.name());
        } catch (RuntimeException e) {
            log.warn("ship-to of purchase order {} cannot be decrypted", po.poNo());
        }
        String zip3 = po.shipToZip3() == null ? "" : po.shipToZip3() + "**";
        return (name + " · " + (po.shipToState() == null ? "" : po.shipToState()) + " " + zip3).trim();
    }
}
