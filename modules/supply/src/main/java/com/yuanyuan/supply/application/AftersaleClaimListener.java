package com.yuanyuan.supply.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.ClaimRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 售后索赔触发（平台 SPI 计划 S6 步骤 7，供应链页「6. 售后索赔」第 2 步）：订阅 {@code AftersaleRefunded}、{@code AftersaleReshipped}（消费者 supply.claim，
 * 按 eventId 幂等），只看直发单（本模块有该子单的采购单）。责任方为卖家、原因属供应商责任（{@link #SUPPLIER_FAULT}），或包裹退回发件人
 * （{@link #RETURN_TO_SENDER}，货回到供应商手里、不论责任方；S11，platform-spi #925）、且是发货后的退款或补发时，
 * 写 {@code supply_claim}（DRAFT，claim_no = 售后单号，重复忽略）并开工单 CLAIM_PENDING「待提交索赔」。发货前取消（shippedBeforeRefund = false）不建。
 * 原因码取事件上的 reasonCode（平台 SPI S6 给两个事件加的字段）：卡推荐的「调售后查询 api」会让 fulfillment → supply → aftersale → fulfillment 成环。
 * 提交给供应商与跟踪在 S9；索赔金额由 S9 按采购成本核定，草稿不填。
 */
@Component
class AftersaleClaimListener {

    private static final Logger log = LoggerFactory.getLogger(AftersaleClaimListener.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 供应商责任的售后原因（aftersale_reason.code）：破损、错发、少件、未收到、丢件、晚到、质量问题、召回。
     * 不含「与描述不符」（商品页是平台写的）与买家原因（不想要了等）。
     */
    static final Set<String> SUPPLIER_FAULT = Set.of(
            "DAMAGED_IN_SHIPPING",
            "WRONG_ITEM",
            "MISSING_ITEM",
            "NOT_RECEIVED",
            "PACKAGE_LOST",
            "ARRIVED_LATE",
            "DEFECTIVE",
            "PRODUCT_RECALL");

    /** 包裹退回发件人（系统原因，责任方记为买家）：货已退回供应商、平台付过采购款，要向供应商追回货款，供应商是否认由运营提交后跟踪。 */
    static final String RETURN_TO_SENDER = "RETURN_TO_SENDER";

    static final String CLAIM_PENDING = "CLAIM_PENDING";
    static final String REF_CLAIM = "CLAIM";

    private final PurchaseOrderRepository pos;
    private final ClaimRepository claims;
    private final SupplyExceptions exceptions;
    private final ConsumedEventGuard guard;
    private final IdGenerator ids;
    private final Clock clock;
    private final SupplySettings settings;

    AftersaleClaimListener(
            PurchaseOrderRepository pos,
            ClaimRepository claims,
            SupplyExceptions exceptions,
            ConsumedEventGuard guard,
            IdGenerator ids,
            Clock clock,
            SupplySettings settings) {
        this.settings = settings;
        this.pos = pos;
        this.claims = claims;
        this.exceptions = exceptions;
        this.guard = guard;
        this.ids = ids;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (!guard.firstTime(e.eventId(), "supply.claim")) {
            return;
        }
        if (!e.shippedBeforeRefund()) {
            return; // 发货前取消：供应商侧按取消处理，不索赔
        }
        Map<Long, Integer> lines = new LinkedHashMap<>();
        if (e.items() != null) {
            e.items().forEach(i -> lines.merge(i.itemId(), i.quantity().value().intValue(), Integer::sum));
        }
        draft(e.aftersaleNo(), e.orderNo(), "REFUND", e.responsibility(), e.reasonCode(), null, lines);
    }

    @ApplicationModuleListener
    void on(AftersaleReshipped e) {
        if (!guard.firstTime(e.eventId(), "supply.claim")) {
            return;
        }
        Map<Long, Integer> lines = new LinkedHashMap<>();
        if (e.lines() != null) {
            e.lines().forEach(l -> lines.merge(l.itemId(), l.quantity().value().intValue(), Integer::sum));
        }
        // 退回发件人转重发：平台已另下采购单发货，向供应商要的是退回那件的货款，不是补发
        String type = RETURN_TO_SENDER.equals(e.reasonCode()) ? "REFUND" : "RESHIP";
        draft(e.aftersaleNo(), e.orderNo(), type, e.responsibility(), e.reasonCode(), e.reshipDeliveryNo(), lines);
    }

    private void draft(
            String aftersaleNo,
            String orderNo,
            String type,
            String responsibility,
            String reasonCode,
            String reshipDeliveryNo,
            Map<Long, Integer> lines) {
        if (!claimable(responsibility, reasonCode)) {
            return;
        }
        Optional<PoRow> po = fulfilledBy(orderNo, reshipDeliveryNo);
        if (po.isEmpty()) {
            return; // 不是直发单，或供应商侧没有发过货
        }
        PoRow p = po.get();
        List<Map<String, Object>> items = lines.entrySet().stream()
                .map(x -> Map.<String, Object>of("lineNo", String.valueOf(x.getKey()), "quantity", x.getValue()))
                .toList();
        boolean created = claims.insertDraft(
                new ClaimRepository.ClaimDraft(
                        ids.nextId(),
                        aftersaleNo,
                        p.supplierId(),
                        p.id(),
                        aftersaleNo,
                        type,
                        reasonCode,
                        JSON.writeValueAsString(items),
                        null,
                        p.currency()),
                clock.instant());
        if (created) {
            // 提交截止（S9）：草稿建立（售后完成）+ supply.claim.submit-within
            claims.fillDeadlines(settings.claimSubmitWithin().toSeconds());
            exceptions.open(p.supplierId(), CLAIM_PENDING, REF_CLAIM, aftersaleNo, reasonCode, "po " + p.poNo());
            log.info("supplier claim drafted: aftersale={} po={} reason={}", aftersaleNo, p.poNo(), reasonCode);
        }
    }

    static boolean claimable(String responsibility, String reasonCode) {
        if (reasonCode == null) {
            return false;
        }
        return RETURN_TO_SENDER.equals(reasonCode)
                || "SELLER".equals(responsibility) && SUPPLIER_FAULT.contains(reasonCode);
    }

    /**
     * 子单上供应商实际履约的那张采购单：取最新一张没有被拒、没有被取消的（换源后的最终单）。补发事件排除本次补发自己的采购单——出问题的是之前发的那件。
     */
    private Optional<PoRow> fulfilledBy(String orderNo, String reshipDeliveryNo) {
        return pos.listByOrder(orderNo).stream()
                .filter(p -> reshipDeliveryNo == null || !reshipDeliveryNo.equals(p.deliveryNo()))
                .filter(p -> {
                    PurchaseOrderStatus st = PurchaseOrderStatus.valueOf(p.status());
                    return st != PurchaseOrderStatus.REJECTED && st != PurchaseOrderStatus.CANCELLED;
                })
                .max(Comparator.comparingInt(PoRow::routeSeq).thenComparingLong(PoRow::id));
    }
}
