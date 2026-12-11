package com.yuanyuan.supply.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.supply.SupplierShipmentCreated;
import com.yuanyuan.spi.supply.ShippedLine;
import com.yuanyuan.spi.supply.SupplierShipment;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.LineRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseShipmentRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 登记供应商发货（卡 S3 步骤 7；评审页 B9），在调用方事务里：写 supply_shipment（采购单 + 运单号幂等）→ 承运商名称经 supply_carrier_mapping
 * 映射为平台承运商编码（映射不上开 CARRIER_UNMAPPED 工单、编码为空）→ 采购单沿 ACCEPTED → IN_FULFILLMENT → SHIPPED 推进（已发货的追加包裹不再迁移）
 * → 发 SupplierShipmentCreated。运单号被替换时旧运单标 REPLACED，事件带 previousTrackingNo 再发一次。包裹行按供应商给的行号（= 订单行）
 * 与货源件数折回平台件数（÷ pack_qty）；没给明细时为采购单全部行。
 */
@Component
public class ShipmentRecorder {

    private static final Logger log = LoggerFactory.getLogger(ShipmentRecorder.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PurchaseOrderRepository pos;
    private final PurchaseShipmentRepository poShipments;
    private final SupplierRepository suppliers;
    private final PurchaseOrderWriter writer;
    private final SupplyExceptions exceptions;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    public ShipmentRecorder(
            PurchaseOrderRepository pos,
            PurchaseShipmentRepository poShipments,
            SupplierRepository suppliers,
            PurchaseOrderWriter writer,
            SupplyExceptions exceptions,
            org.springframework.context.ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock) {
        this.pos = pos;
        this.poShipments = poShipments;
        this.suppliers = suppliers;
        this.writer = writer;
        this.exceptions = exceptions;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    /** @return 是否新登记（同一运单号重复报告为 false） */
    public boolean record(PoRow po, String extOrderId, SupplierShipment s) {
        return record(po, extOrderId, s, null);
    }

    /**
     * @param knownCarrierCode 已是平台承运商编码时直接用（人工供应商：后台下拉来自承运商字典，S4），不经 supply_carrier_mapping、不开 CARRIER_UNMAPPED；
     *     为空时按名称映射
     * @return 是否新登记（同一运单号重复报告为 false）
     */
    public boolean record(PoRow po, String extOrderId, SupplierShipment s, String knownCarrierCode) {
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        if (status.beforeAcceptance()
                || status == PurchaseOrderStatus.CANCELLED
                || status == PurchaseOrderStatus.REJECTED) {
            log.warn("purchase order {} got a shipment while {}, ignored", po.poNo(), status);
            return false;
        }
        Instant now = clock.instant();
        List<SupplierShipmentCreated.Line> lines = lines(po, s.lines());
        String carrierName = s.carrierName() == null ? "" : s.carrierName().trim();
        Optional<String> carrierCode = knownCarrierCode != null && !knownCarrierCode.isBlank()
                ? Optional.of(knownCarrierCode)
                : suppliers.carrierCodeFor(po.supplierId(), SupplierAdminService.normalizeCarrier(carrierName));
        long shipmentId = ids.nextId();
        boolean inserted = poShipments.insertShipment(
                shipmentId,
                po.supplierId(),
                po.id(),
                null,
                extOrderId,
                carrierName.isEmpty() ? "-" : carrierName,
                carrierCode.orElse(null),
                s.trackingNo(),
                s.previousTrackingNo(),
                JSON.writeValueAsString(lines),
                s.shippedAt() == null ? now : s.shippedAt(),
                now);
        if (!inserted) {
            return false;
        }
        if (s.previousTrackingNo() != null && !s.previousTrackingNo().isBlank()) {
            poShipments.markShipmentReplaced(po.id(), s.previousTrackingNo(), now);
        }
        if (carrierCode.isEmpty()) {
            exceptions.open(
                    po.supplierId(),
                    SupplyExceptions.CARRIER_UNMAPPED,
                    SupplyExceptions.REF_SHIPMENT,
                    po.poNo() + ":" + s.trackingNo(),
                    carrierName,
                    "carrier name has no platform mapping");
        }
        if (status == PurchaseOrderStatus.ACCEPTED) {
            writer.moveAlong(
                    po,
                    List.of(PurchaseOrderStatus.IN_FULFILLMENT, PurchaseOrderStatus.SHIPPED),
                    PurchaseOrderWriter.keepLoop(po).withShipped(now));
        } else if (status == PurchaseOrderStatus.IN_FULFILLMENT) {
            writer.move(
                    po,
                    PurchaseOrderStatus.SHIPPED,
                    PurchaseOrderWriter.keepLoop(po).withShipped(now));
        }
        events.publishEvent(new SupplierShipmentCreated(
                DomainEvent.newEventId(),
                po.poNo() + ":" + s.trackingNo(),
                now,
                po.deliveryNo(),
                po.poNo(),
                po.orderNo(),
                carrierCode.orElse(null),
                carrierName,
                s.trackingNo(),
                blankToNull(s.previousTrackingNo()),
                lines,
                po.bizCode()));
        log.info(
                "purchase order {} shipped: tracking {} carrier {} -> {}",
                po.poNo(),
                s.trackingNo(),
                carrierName,
                carrierCode.orElse("(unmapped)"));
        return true;
    }

    private List<SupplierShipmentCreated.Line> lines(PoRow po, List<ShippedLine> shipped) {
        List<LineRow> poLines = pos.lines(po.id());
        if (shipped == null || shipped.isEmpty()) {
            return poLines.stream()
                    .map(l -> new SupplierShipmentCreated.Line(l.itemId(), l.orderQty()))
                    .toList();
        }
        Map<String, LineRow> byNo = poLines.stream().collect(Collectors.toMap(LineRow::lineNo, Function.identity()));
        List<SupplierShipmentCreated.Line> out = new ArrayList<>();
        for (ShippedLine sl : shipped) {
            LineRow l = byNo.get(sl.lineNo());
            if (l == null) {
                continue;
            }
            int pack = Math.max(1, l.qty() / Math.max(1, l.orderQty()));
            out.add(new SupplierShipmentCreated.Line(l.itemId(), Math.max(1, sl.quantity() / pack)));
        }
        return out;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
