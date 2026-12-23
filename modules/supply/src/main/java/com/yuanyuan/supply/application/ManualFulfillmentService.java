package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.ShippedLine;
import com.yuanyuan.spi.supply.SupplierShipment;
import com.yuanyuan.supply.api.ManualFulfillmentApi;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.LineRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoUpdate;
import com.yuanyuan.supply.infrastructure.PurchaseShipmentRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 人工供应商的运营录入（平台 SPI 计划 S4，变更 platform-spi #350–#369）。
 *
 * <p><b>续传状态格式</b>（与接入包 {@code shop-plugin-supply-manual} 的 {@code ManualState} 约定，两边各写一份）：扁平 JSON 对象、值全是字符串——
 * {@code {"stage":"WAITING_OPERATOR"}}（包第一次提交时返回）、{@code {"stage":"ACCEPTED_BY_OPERATOR","extOrderId":"…","actualTotal":"12.34",
 * "currency":"USD"}}、{@code {"stage":"REJECTED_BY_OPERATOR","reasonCode":"OUT_OF_STOCK"}}。写入前校验供应商订单号只含
 * {@code [A-Za-z0-9._-]}（≤ 64）、金额非负且至多两位小数、原因码为 {@link RejectReasonCode} 名称，所以包可以用简单正则解析。
 *
 * <ul>
 *   <li>接单 / 拒单：在一个事务里把状态写进采购单（提交中原地写字段，待提交走「提交」边），{@code next_attempt_at} 置为现在、释放租约（版本条件更新，
 *       与提交循环冲突时重读再试）；提交后在事务外立即续传一次（{@link PurchaseOrderSubmitter#process}，人工包不访问外部），包给出受理或拒单，核心照常
 *       受理（发 PurchaseOrderAccepted、SupplierCostIncurred，金额 = 录入实付）或按原因换源。提交循环开关关闭时只写状态，等循环打开后续传。
 *   <li>录入运单号：只对已受理的单（含已发货的追加包裹，声明了 PARTIAL_SHIPMENT），经 {@link ShipmentRecorder}（与 Webhook 同一路径：运单号幂等、
 *       推进 SHIPPED、发 SupplierShipmentCreated）；承运商编码直接用后台下拉的平台编码，不经承运商映射。
 *   <li>签收：已发货 → 已签收（同供应商报告签收），是承运商追踪之外的兜底。
 * </ul>
 */
@Service
public class ManualFulfillmentService implements ManualFulfillmentApi {

    private static final Logger log = LoggerFactory.getLogger(ManualFulfillmentService.class);

    public static final String FLAG_MANUAL = "supply.manual";

    static final String STAGE_WAITING = "WAITING_OPERATOR";
    static final String STAGE_ACCEPTED = "ACCEPTED_BY_OPERATOR";
    static final String STAGE_REJECTED = "REJECTED_BY_OPERATOR";

    private static final Pattern EXT_ORDER_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern TRACKING_NO = Pattern.compile("[A-Za-z0-9-]{4,64}");
    private static final Pattern CARRIER_CODE = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final int MAX_CONFLICT_RETRIES = 3;
    private static final int MAX_LIST = 200;
    private static final long MAX_STOCK = 1_000_000L;

    private static final Map<ManualTab, List<String>> TAB_STATUSES = Map.of(
            ManualTab.AWAITING_ACCEPT,
            List.of(PurchaseOrderStatus.PENDING.name(), PurchaseOrderStatus.SUBMITTING.name()),
            ManualTab.AWAITING_SHIPMENT,
            List.of(PurchaseOrderStatus.ACCEPTED.name(), PurchaseOrderStatus.IN_FULFILLMENT.name()),
            ManualTab.SHIPPED,
            List.of(PurchaseOrderStatus.SHIPPED.name(), PurchaseOrderStatus.DELIVERED.name()));

    private final PurchaseOrderRepository pos;
    private final PurchaseOrderQueries poQueries;
    private final PurchaseShipmentRepository poShipments;
    private final SupplierRepository suppliers;
    private final PurchaseOrderWriter writer;
    private final PurchaseOrderSubmitter submitter;
    private final ShipmentRecorder shipments;
    private final SupplierEventHandler handler;
    private final SourceStockApplier stock;
    private final ShipToCodec codec;
    private final SupplySettings settings;
    private final FeatureFlags flags;
    private final Clock clock;
    private final TransactionTemplate tx;

    public ManualFulfillmentService(
            PurchaseOrderRepository pos,
            PurchaseOrderQueries poQueries,
            PurchaseShipmentRepository poShipments,
            SupplierRepository suppliers,
            PurchaseOrderWriter writer,
            PurchaseOrderSubmitter submitter,
            ShipmentRecorder shipments,
            SupplierEventHandler handler,
            SourceStockApplier stock,
            ShipToCodec codec,
            SupplySettings settings,
            FeatureFlags flags,
            Clock clock,
            PlatformTransactionManager txm) {
        this.pos = pos;
        this.poQueries = poQueries;
        this.poShipments = poShipments;
        this.suppliers = suppliers;
        this.writer = writer;
        this.submitter = submitter;
        this.shipments = shipments;
        this.handler = handler;
        this.stock = stock;
        this.codec = codec;
        this.settings = settings;
        this.flags = flags;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    // ---------------------------------------------------------------- 查询

    @Override
    public List<ManualPoView> list(ManualTab tab, int limit) {
        if (tab == null) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        int n = Math.max(1, Math.min(limit <= 0 ? 50 : limit, MAX_LIST));
        Map<Long, String> names = new HashMap<>();
        return poQueries.listByProvider(PROVIDER, TAB_STATUSES.get(tab), n).stream()
                .map(po -> view(po, names))
                .toList();
    }

    @Override
    public ManualPoView get(String poNo) {
        return view(manual(poNo), new HashMap<>());
    }

    @Override
    public ShipToDto shipTo(String poNo) {
        return codec.decrypt(manual(poNo).shipToEnc());
    }

    // ---------------------------------------------------------------- 接单与拒单

    @Override
    public ManualPoView accept(AcceptCommand cmd) {
        requireEnabled();
        String ext = cmd.extOrderId() == null || cmd.extOrderId().isBlank()
                ? "MAN-" + cmd.poNo()
                : cmd.extOrderId().trim();
        Money total = cmd.actualTotal();
        if (!EXT_ORDER_ID.matcher(ext).matches() || (total != null && total.isNegative())) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        PoRow po = manual(cmd.poNo());
        if (accepted(po)) {
            // 重复接单：同一个供应商订单号视为重放
            if (ext.equals(po.extOrderId())) {
                return get(cmd.poNo());
            }
            throw new BizException(SupplyError.SUP_MANUAL_STATUS);
        }
        String amount = (total == null ? Money.of(po.expectedTotal(), Currency.getInstance(po.currency())) : total)
                .amount()
                .toPlainString();
        String state = "{\"stage\":\"" + STAGE_ACCEPTED + "\",\"extOrderId\":\"" + ext + "\",\"actualTotal\":\""
                + amount + "\",\"currency\":\"" + po.currency() + "\"}";
        writeOperatorState(cmd.poNo(), state, "OPERATOR_ACCEPT", cmd.operatorId());
        continueNow(cmd.poNo());
        return get(cmd.poNo());
    }

    @Override
    public ManualPoView reject(RejectCommand cmd) {
        requireEnabled();
        RejectReasonCode code;
        try {
            code = RejectReasonCode.valueOf(
                    cmd.reasonCode() == null ? "" : cmd.reasonCode().trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        String state = "{\"stage\":\"" + STAGE_REJECTED + "\",\"reasonCode\":\"" + code.name() + "\"}";
        writeOperatorState(cmd.poNo(), state, "OPERATOR_REJECT", cmd.operatorId());
        continueNow(cmd.poNo());
        return get(cmd.poNo());
    }

    /** 已受理之后的状态（不含被拒、取消）。 */
    private static boolean accepted(PoRow po) {
        PurchaseOrderStatus s = PurchaseOrderStatus.valueOf(po.status());
        return s == PurchaseOrderStatus.ACCEPTED
                || s == PurchaseOrderStatus.IN_FULFILLMENT
                || s == PurchaseOrderStatus.SHIPPED
                || s == PurchaseOrderStatus.DELIVERED;
    }

    /** 待提交 / 提交中的单写入运营录入的续传状态并立即到期；版本冲突（提交循环刚认领）时重读再试。 */
    private void writeOperatorState(String poNo, String state, String action, long operatorId) {
        for (int i = 0; i < MAX_CONFLICT_RETRIES; i++) {
            Boolean done = tx.execute(s -> {
                PoRow po = manual(poNo);
                PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
                if (status != PurchaseOrderStatus.PENDING && status != PurchaseOrderStatus.SUBMITTING) {
                    throw new BizException(SupplyError.SUP_MANUAL_STATUS);
                }
                Instant now = clock.instant();
                PoUpdate u = new PoUpdate(
                        null, state, false, null, null, null, 0, now, action, null, null, now, null, null, null, null,
                        null);
                if (!writer.move(po, PurchaseOrderStatus.SUBMITTING, u)) {
                    return false;
                }
                writer.recordCall(po, "OPERATOR", action, "operator " + operatorId);
                return true;
            });
            if (Boolean.TRUE.equals(done)) {
                log.info("manual purchase order {}: {} by operator {}", poNo, action, operatorId);
                return;
            }
        }
        throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
    }

    /** 事务外立即续传一次（人工包不访问外部）；提交循环关闭或失败时由循环下一轮处理。 */
    private void continueNow(String poNo) {
        if (!settings.submitEnabled()) {
            return;
        }
        try {
            submitter.process(manual(poNo).id());
        } catch (RuntimeException e) {
            log.warn("manual purchase order {} could not be continued now, left to supply.po-submit", poNo, e);
        }
    }

    // ---------------------------------------------------------------- 发货与签收

    @Override
    public ManualPoView ship(ShipCommand cmd) {
        requireEnabled();
        String tracking = cmd.trackingNo() == null ? "" : cmd.trackingNo().trim();
        String carrier = cmd.carrierCode() == null ? "" : cmd.carrierCode().trim();
        if (!TRACKING_NO.matcher(tracking).matches()
                || !CARRIER_CODE.matcher(carrier).matches()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        String carrierName = cmd.carrierName() == null || cmd.carrierName().isBlank()
                ? carrier
                : trimTo(cmd.carrierName().trim(), 64);
        tx.executeWithoutResult(s -> {
            PoRow po = manual(cmd.poNo());
            PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
            if (status != PurchaseOrderStatus.ACCEPTED
                    && status != PurchaseOrderStatus.IN_FULFILLMENT
                    && status != PurchaseOrderStatus.SHIPPED) {
                throw new BizException(SupplyError.SUP_MANUAL_STATUS);
            }
            List<ShippedLine> lines = shippedLines(po, cmd.lines());
            boolean added = shipments.record(
                    po,
                    po.extOrderId(),
                    new SupplierShipment(tracking, carrierName, null, lines, clock.instant(), Map.of()),
                    carrier);
            if (added) {
                writer.recordCall(po, "OPERATOR", "OPERATOR_SHIP", "operator " + cmd.operatorId());
            }
        });
        return get(cmd.poNo());
    }

    /** 订单行与平台件数 → 供应商行号与货源件数（ShipmentRecorder 按 pack 折回平台件数）；空 = 整单。 */
    private List<ShippedLine> shippedLines(PoRow po, List<ShipLine> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        Map<Long, LineRow> byItem = new HashMap<>();
        for (LineRow l : pos.lines(po.id())) {
            byItem.put(l.itemId(), l);
        }
        Set<Long> seen = new HashSet<>();
        List<ShippedLine> out = new ArrayList<>();
        for (ShipLine r : requested) {
            LineRow l = byItem.get(r.itemId());
            if (l == null || !seen.add(r.itemId()) || r.quantity() <= 0 || r.quantity() > l.orderQty()) {
                throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
            }
            int pack = Math.max(1, l.qty() / Math.max(1, l.orderQty()));
            out.add(new ShippedLine(l.lineNo(), l.extVariantId(), r.quantity() * pack));
        }
        return out;
    }

    @Override
    public ManualPoView markDelivered(DeliveredCommand cmd) {
        requireEnabled();
        tx.executeWithoutResult(s -> {
            PoRow po = manual(cmd.poNo());
            PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
            if (status == PurchaseOrderStatus.DELIVERED) {
                return;
            }
            if (status != PurchaseOrderStatus.SHIPPED) {
                throw new BizException(SupplyError.SUP_MANUAL_STATUS);
            }
            handler.delivered(po, clock.instant());
            writer.recordCall(po, "OPERATOR", "OPERATOR_DELIVERED", "operator " + cmd.operatorId());
        });
        return get(cmd.poNo());
    }

    // ---------------------------------------------------------------- 库存

    @Override
    public StockReport reportStock(StockCommand cmd) {
        requireEnabled();
        if (cmd.available() < 0 || cmd.available() > MAX_STOCK || cmd.extVariantId() == null) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        SupplierRepository.SupplierRow supplier = suppliers
                .findSupplier(cmd.supplierId())
                .filter(r -> PROVIDER.equals(r.providerCode()))
                .orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
        String ext = cmd.extVariantId().trim();
        Integer synced = tx.execute(s ->
                stock.apply(supplier.id(), ext, "", cmd.available(), clock.instant(), "manual:" + UUID.randomUUID()));
        if (synced == null || synced < 0) {
            throw new BizException(SupplyError.SUP_SOURCE_VARIANT_NOT_FOUND);
        }
        log.info(
                "manual supplier {} stock of {} reported as {} by operator {} ({} bindings synced)",
                supplier.id(),
                ext,
                cmd.available(),
                cmd.operatorId(),
                synced);
        return new StockReport(supplier.id(), ext, cmd.available(), synced);
    }

    // ---------------------------------------------------------------- 工具

    private void requireEnabled() {
        if (!settings.enabled() || !flags.isOn(FLAG_MANUAL)) {
            throw new BizException(SupplyError.SUP_MANUAL_DISABLED);
        }
    }

    /** 人工供应商的采购单；别的提供方的单在这里视为不存在。 */
    private PoRow manual(String poNo) {
        if (poNo == null || poNo.isBlank()) {
            throw new BizException(SupplyError.SUP_PO_NOT_FOUND);
        }
        return pos.findPo(poNo.trim())
                .filter(po -> PROVIDER.equals(po.providerCode()))
                .orElseThrow(() -> new BizException(SupplyError.SUP_PO_NOT_FOUND));
    }

    private ManualPoView view(PoRow po, Map<Long, String> supplierNames) {
        Currency cur = Currency.getInstance(po.currency());
        String supplierName = supplierNames.computeIfAbsent(
                po.supplierId(),
                id -> suppliers
                        .findSupplier(id)
                        .map(SupplierRepository.SupplierRow::name)
                        .orElse(""));
        List<ManualPoLine> lines = pos.lines(po.id()).stream()
                .map(l -> new ManualPoLine(
                        l.itemId(),
                        l.offerId(),
                        l.extVariantId(),
                        l.orderQty(),
                        l.qty(),
                        Money.of(l.expectedUnitCost(), cur)))
                .toList();
        List<ManualShipment> shipped = poShipments.shipments(po.id()).stream()
                .map(s -> new ManualShipment(
                        s.trackingNo(), s.carrierCode(), s.extCarrierName(), s.status(), s.shippedAt()))
                .toList();
        return new ManualPoView(
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                po.supplierId(),
                supplierName,
                po.connectionId(),
                po.status(),
                stage(po),
                po.extOrderId(),
                Money.of(po.expectedTotal(), cur),
                po.actualTotal() == null ? null : Money.of(po.actualTotal(), cur),
                masked(po),
                po.shipToState(),
                lines,
                shipped,
                po.promisedShipBy(),
                po.createdAt(),
                po.submittedAt(),
                po.acceptedAt(),
                po.shippedAt(),
                po.deliveredAt(),
                po.rejectCode());
    }

    /** 续传状态里的 stage（提交中才有意义）。 */
    static String stage(PoRow po) {
        String s = po.adapterState();
        if (s == null) {
            return null;
        }
        for (String stage : List.of(STAGE_WAITING, STAGE_ACCEPTED, STAGE_REJECTED)) {
            if (s.contains("\"" + stage + "\"")) {
                return stage;
            }
        }
        return null;
    }

    private String masked(PoRow po) {
        String name = "";
        try {
            ShipToDto to = codec.decrypt(po.shipToEnc());
            name = to == null || to.name() == null ? "" : PiiMasker.maskName(to.name());
        } catch (RuntimeException e) {
            log.warn("ship-to of manual purchase order {} cannot be decrypted", po.poNo());
        }
        String zip3 = po.shipToZip3() == null ? "" : po.shipToZip3() + "**";
        return (name + " · " + (po.shipToState() == null ? "" : po.shipToState()) + " " + zip3).trim();
    }

    private static String trimTo(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
