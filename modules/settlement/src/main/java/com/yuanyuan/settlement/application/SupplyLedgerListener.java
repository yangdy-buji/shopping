package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import com.yuanyuan.events.supply.SupplierWalletToppedUp;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.api.SettlementOpsApi;
import com.yuanyuan.settlement.domain.DropshipPostingRules;
import com.yuanyuan.settlement.domain.DropshipPostingRules.DropshipCost;
import com.yuanyuan.settlement.domain.DropshipPostingRules.DropshipCostLine;
import com.yuanyuan.settlement.domain.DropshipPostingRules.DropshipPackage;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.infrastructure.DropshipCostMapper;
import com.yuanyuan.settlement.infrastructure.DropshipCostMapper.ClaimRow;
import com.yuanyuan.settlement.infrastructure.DropshipCostMapper.CostRow;
import com.yuanyuan.settlement.infrastructure.DropshipCostMapper.PackageRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 直发成本入账（平台 SPI S7；评审页 B6；用户 2026-11-21 决定：按采购单实际成本个别计价、发货时确认，不等会计；platform-spi #897–#903）。
 *
 * <ul>
 *   <li>{@code SupplierCostIncurred}：采购单实付（po_no 唯一，重放忽略）写 ledger_supplier_cost
 *   <li>{@code PackageShipped}（biz_code 以 {@code dropship.} 开头的自营包裹）：写 ledger_dropship_package
 *   <li>两者按发货单配对，后到的一方触发：每个待配对包裹出凭证 COGS / 包裹号（借 DROPSHIP_COGS，贷 SUPPLIER_PREPAID 或 PURCHASE_PAYABLE），
 *       金额按行累计分摊（{@link PostingRules#dropshipPackageAmount}）
 *   <li>{@code SupplierClaimSettled}：写 ledger_supplier_claim，退回余额 / 应收的冲减 DROPSHIP_COGS（凭证 SUPPLIER_CLAIM / 索赔单号）
 * </ul>
 *
 * 开关 {@value #FLAG} 关闭时只暂存、不出凭证（与 S7 开工前的账本一致）；打开后实时出凭证，此前的暂存由 {@link #postPendingDropshipCosts} 补出。
 * 凭证来源键按包裹 / 索赔固定，实时与补记幂等。配对前先锁发货单行（ledger_dropship_delivery），之后一律加锁读。只记自营（sellerId = 1）。
 */
@Service
class SupplyLedgerListener implements SettlementOpsApi {

    private static final Logger log = LoggerFactory.getLogger(SupplyLedgerListener.class);

    static final String FLAG = "settlement.dropship-cost";
    /** 直发业务身份前缀（dropship.self.vsmall.2c 等）。 */
    static final String DROPSHIP_PREFIX = "dropship.";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int BACKFILL_BATCH = 500;

    private final DropshipCostMapper store;
    private final LedgerService ledger;
    private final FeatureFlags flags;
    private final IdGenerator ids;
    private final Clock clock;

    SupplyLedgerListener(
            DropshipCostMapper store, LedgerService ledger, FeatureFlags flags, IdGenerator ids, Clock clock) {
        this.store = store;
        this.ledger = ledger;
        this.flags = flags;
        this.ids = ids;
        this.clock = clock;
    }

    static boolean isDropship(String bizCode) {
        return bizCode != null && bizCode.startsWith(DROPSHIP_PREFIX);
    }

    @ApplicationModuleListener
    void on(SupplierCostIncurred e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID || e.actualTotal() == null || e.deliveryNo() == null) {
            return;
        }
        store.lockDelivery(e.deliveryNo(), now());
        List<Map<String, Object>> lines = new ArrayList<>();
        if (e.lines() != null) {
            for (SupplierCostIncurred.Line l : e.lines()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("itemId", l.itemId());
                m.put("offerId", l.offerId());
                m.put("quantity", l.quantity());
                m.put("unitCost", l.unitCost() == null ? "0" : l.unitCost().toPlainString());
                lines.add(m);
            }
        }
        int inserted = store.insertCost(
                ids.nextId(),
                e.poNo(),
                e.deliveryNo(),
                e.orderNo() == null ? "" : e.orderNo(),
                e.sellerId(),
                e.supplierId(),
                e.paymentMode() == null ? "" : e.paymentMode(),
                e.bizCode(),
                e.actualTotal().amount(),
                e.actualTotal().currency().getCurrencyCode(),
                JSON.writeValueAsString(lines),
                e.eventId(),
                ldt(e.occurredAt()),
                now());
        if (inserted == 0) {
            return; // 同一采购单重放
        }
        if (flags.isOn(FLAG)) {
            pair(e.deliveryNo());
        }
    }

    @ApplicationModuleListener
    void on(PackageShipped e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID || !isDropship(e.bizCode()) || e.deliveryNo() == null) {
            return;
        }
        store.lockDelivery(e.deliveryNo(), now());
        List<Map<String, Object>> lines = new ArrayList<>();
        if (e.lines() != null) {
            for (PackageLineBrief l : e.lines()) {
                if (l.cost() != null || l.quantity() == null) {
                    continue; // 有库存出库成本的行走自营 COGS（CogsLedgerListener），直发行没有
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("itemId", l.itemId());
                m.put("quantity", l.quantity().value().toPlainString());
                lines.add(m);
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        int inserted = store.insertPackage(
                ids.nextId(),
                e.packageNo(),
                e.deliveryNo(),
                e.orderNo() == null ? "" : e.orderNo(),
                e.parentOrderNo() == null ? "" : e.parentOrderNo(),
                e.bizCode(),
                JSON.writeValueAsString(lines),
                ldt(e.shippedAt() != null ? e.shippedAt() : e.occurredAt()),
                now());
        if (inserted == 0) {
            return;
        }
        if (flags.isOn(FLAG)) {
            pair(e.deliveryNo());
        }
    }

    @ApplicationModuleListener
    void on(SupplierClaimSettled e) {
        if (e.claimNo() == null || e.claimNo().isBlank()) {
            return;
        }
        Money amount = e.settledAmount();
        store.upsertClaim(
                ids.nextId(),
                e.claimNo(),
                e.poNo() == null ? "" : e.poNo(),
                e.orderNo() == null ? "" : e.orderNo(),
                e.aftersaleNo() == null ? "" : e.aftersaleNo(),
                e.supplierId(),
                e.settlementType() == null ? "" : e.settlementType(),
                amount == null ? BigDecimal.ZERO : amount.amount(),
                amount == null ? SiteContext.currencyCode() : amount.currency().getCurrencyCode(),
                e.bizCode(),
                e.eventId(),
                ldt(e.occurredAt()),
                now());
        if (flags.isOn(FLAG)) {
            postClaim(e.claimNo());
        }
    }

    /**
     * 供应商预充值到账（S9，platform-spi #909）：借 SUPPLIER_PREPAID、贷 PLATFORM_BANK，来源键按连接与流水号（重放不重复）。不受开关
     * {@value #FLAG} 控制：充值是真实的资金划转，与直发成本是否确认无关。
     */
    @ApplicationModuleListener
    void on(SupplierWalletToppedUp e) {
        Journal j = DropshipPostingRules.forSupplierTopUp(
                e.bizNo(), e.amount(), e.toppedUpAt() != null ? e.toppedUpAt() : e.occurredAt());
        if (j != null) {
            // 与订单无关，凭证身份留空（同库存价值变动，platform-spi #47）
            String no = ledger.postNo(j);
            log.info(
                    "supplier wallet top-up posted: {} amount={} journal={}",
                    e.bizNo(),
                    e.amount().toPlainString(),
                    no);
        }
    }

    @Override
    @Transactional
    public DropshipBackfillResult postPendingDropshipCosts(Instant asOf) {
        if (!flags.isOn(FLAG)) {
            throw new BizException(
                    SettlementError.SETTLE_DROPSHIP_COST_DISABLED,
                    MessageText.of(SettlementError.SETTLE_DROPSHIP_COST_DISABLED));
        }
        LocalDateTime at = ldt(asOf == null ? clock.instant() : asOf);
        int deliveries = 0;
        int packages = 0;
        int journals = 0;
        for (String d : store.pendingDeliveries(at, BACKFILL_BATCH)) {
            store.lockDelivery(d, now());
            int[] r = pair(d);
            deliveries++;
            packages += r[0];
            journals += r[1];
        }
        int claims = 0;
        for (String c : store.pendingClaims(at, BACKFILL_BATCH)) {
            int r = postClaim(c);
            if (r >= 0) {
                claims++;
                journals += r;
            }
        }
        long pending = store.countPendingPackages();
        log.info(
                "dropship cost backfill: deliveries={} packages={} journals={} claims={} stillPending={}",
                deliveries,
                packages,
                journals,
                claims,
                pending);
        return new DropshipBackfillResult(deliveries, packages, journals, claims, pending);
    }

    /**
     * 发货单配对（调用方已锁发货单行）：取最新一张采购单实付，按 id 顺序给每个待配对包裹出凭证并标记。
     *
     * @return [确认的包裹数, 新写的凭证数]
     */
    int[] pair(String deliveryNo) {
        CostRow c = store.latestCostForUpdate(deliveryNo);
        if (c == null) {
            return new int[] {0, 0};
        }
        DropshipCost cost = cost(c);
        Map<Long, BigDecimal> shipped = new HashMap<>();
        int packages = 0;
        int journals = 0;
        for (PackageRow p : store.packagesForUpdate(deliveryNo)) {
            DropshipPackage pkg = pkg(p);
            if (p.postedAt != null) {
                pkg.quantities().forEach((item, q) -> shipped.merge(item, q, BigDecimal::add));
                continue;
            }
            Money amount = DropshipPostingRules.dropshipPackageAmount(cost, shipped, pkg);
            Journal j = DropshipPostingRules.forDropshipShipment(cost, shipped, pkg);
            String journalNo = null;
            if (j != null) {
                journalNo = ledger.postNo(j.withBizCode(ledger.bizCodeOf(p.bizCode, p.orderNo, p.parentOrderNo)));
                if (journalNo != null) {
                    journals++;
                }
            }
            store.markPackagePosted(p.id, c.poNo, amount.amount(), journalNo, now());
            packages++;
            pkg.quantities().forEach((item, q) -> shipped.merge(item, q, BigDecimal::add));
            log.info(
                    "dropship cost posted: delivery={} po={} package={} amount={} journal={}",
                    deliveryNo,
                    c.poNo,
                    p.packageNo,
                    amount.toPlainString(),
                    journalNo);
        }
        return new int[] {packages, journals};
    }

    /** @return 新写的凭证数（0 / 1）；已处理过或不存在返回 -1 */
    int postClaim(String claimNo) {
        ClaimRow r = store.claimForUpdate(claimNo);
        if (r == null || r.postedAt != null) {
            return -1;
        }
        Money amount = Money.of(r.amount, Currency.getInstance(r.currency));
        Journal j = DropshipPostingRules.forSupplierClaimSettled(
                r.claimNo, r.settlementType, amount, r.settledAt.toInstant(ZoneOffset.UTC));
        String journalNo = null;
        if (j != null) {
            journalNo = ledger.postNo(j.withBizCode(ledger.bizCodeOf(r.bizCode, r.orderNo)));
        }
        store.markClaimPosted(r.id, journalNo, now());
        log.info(
                "supplier claim settled in ledger: claim={} type={} amount={} journal={}",
                r.claimNo,
                r.settlementType,
                amount.toPlainString(),
                journalNo);
        return journalNo == null ? 0 : 1;
    }

    /** 子单的这一行是否已确认过直发成本（有已出凭证的包裹含该行）：直发退货据此决定能不能冲 DROPSHIP_COGS（S11）。 */
    boolean costBooked(String orderNo, long itemId) {
        return store.postedPackagesOfOrder(orderNo).stream()
                .anyMatch(p -> pkg(p).quantities().containsKey(itemId));
    }

    static DropshipCost cost(CostRow c) {
        Currency cur = Currency.getInstance(c.currency);
        List<DropshipCostLine> lines = new ArrayList<>();
        for (JsonNode n : JSON.readTree(c.lineItems)) {
            lines.add(new DropshipCostLine(
                    n.get("itemId").asLong(),
                    n.get("quantity").asInt(),
                    Money.of(new BigDecimal(n.get("unitCost").asString()), cur)));
        }
        return new DropshipCost(c.poNo, c.paymentMode, Money.of(c.amount, cur), lines);
    }

    static DropshipPackage pkg(PackageRow p) {
        Map<Long, BigDecimal> q = new LinkedHashMap<>();
        for (JsonNode n : JSON.readTree(p.lineItems)) {
            q.merge(n.get("itemId").asLong(), new BigDecimal(n.get("quantity").asString()), BigDecimal::add);
        }
        return new DropshipPackage(p.packageNo, p.shippedAt.toInstant(ZoneOffset.UTC), q);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private LocalDateTime ldt(Instant at) {
        return LocalDateTime.ofInstant(at == null ? clock.instant() : at, ZoneOffset.UTC);
    }
}
