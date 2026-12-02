package com.yuanyuan.supply.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.ClaimRef;
import com.yuanyuan.spi.supply.ClaimStatus;
import com.yuanyuan.spi.supply.ClaimView;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.supply.domain.ClaimProgress;
import com.yuanyuan.supply.infrastructure.ClaimRepository;
import com.yuanyuan.supply.infrastructure.ClaimRepository.ClaimRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 索赔跟踪与截止提醒（平台 SPI S9 步骤 2–3，供应链页「6. 售后索赔」；platform-spi #905、#906）。
 *
 * <ul>
 *   <li>ClaimUpdated（webhook，只带状态）：状态只前进（{@link ClaimProgress#canMove}）；退款金额要 getClaim 才有，所以同意 / 完成时清空同步时间，
 *       由 {@link #syncDue} 立即取一次详情
 *   <li>{@link #syncDue}（worker supply.claim-sync）：未终结、超过 6 小时没同步的 getClaim，按供应商更新时间丢弃旧视图
 *   <li>结算：同意 / 完成且金额已知（补发不需要金额）、或驳回时发一次 {@code SupplierClaimSettled}（settled_at 只写一次；驳回后申诉再处理时清掉，
 *       最终结果再发一次）；驳回开工单 CLAIM_REJECTED
 *   <li>{@link #deadlineCheck}（worker supply.claim-deadline）：草稿距截止不足 5 天开 CLAIM_DEADLINE，同一索赔只开一次
 * </ul>
 */
@Component
public class ClaimTracker {

    private static final Logger log = LoggerFactory.getLogger(ClaimTracker.class);

    /** 同步间隔。 */
    static final Duration SYNC_EVERY = Duration.ofHours(6);
    /** 截止前多久提醒。 */
    static final Duration DEADLINE_WARN = Duration.ofDays(5);

    private final ClaimRepository claims;
    private final PurchaseOrderRepository pos;
    private final SupplierRepository suppliers;
    private final SupplierCalls calls;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;

    public ClaimTracker(
            ClaimRepository claims,
            PurchaseOrderRepository pos,
            SupplierRepository suppliers,
            SupplierCalls calls,
            SupplyExceptions exceptions,
            SupplySettings settings,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock) {
        this.claims = claims;
        this.pos = pos;
        this.suppliers = suppliers;
        this.calls = calls;
        this.exceptions = exceptions;
        this.settings = settings;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    /** webhook 的 ClaimUpdated（在收件箱消费的事务里）。 */
    String onClaimUpdated(long supplierId, SupplierEvent.ClaimUpdated e) {
        Optional<ClaimRow> found = claims.findByExtId(supplierId, e.ref().claimId())
                .or(() -> claims.find(e.ref().claimNo()));
        if (found.isEmpty()) {
            return "claim unknown";
        }
        ClaimRow c = found.get();
        if (!ClaimProgress.canMove(c.status(), e.status())) {
            return "claim stale";
        }
        boolean needAmount = e.status() == ClaimStatus.APPROVED || e.status() == ClaimStatus.COMPLETED;
        if (claims.move(c.id(), c.version(), e.status().name(), e.rawStatus(), e.occurredAt(), null, clock.instant())
                == 0) {
            return "claim concurrent";
        }
        if (needAmount) {
            claims.touchSync(c.id(), clock.instant(), true);
        }
        claims.find(c.claimNo()).ifPresent(this::settleIfDone);
        return null;
    }

    /** 同步到期的在途索赔；返回同步的张数。 */
    public int syncDue(int limit) {
        if (!settings.claimsEnabled()) {
            return 0;
        }
        int n = 0;
        for (ClaimRow c : claims.dueForSync(clock.instant().minus(SYNC_EVERY), limit)) {
            if (sync(c)) {
                n++;
            }
        }
        return n;
    }

    /** 立即同步一张（事务外调用供应商）。 */
    public boolean sync(ClaimRow c) {
        Optional<PoRow> po = pos.findPo(c.poId());
        if (po.isEmpty() || c.extClaimId() == null) {
            return false;
        }
        ClaimView v;
        try {
            v = calls.call(
                    po.get().providerCode(),
                    po.get().connectionId(),
                    po.get().bizCode(),
                    (p, ctx) -> p.claims()
                            .orElseThrow(() -> SpiException.unsupported("claims"))
                            .getClaim(ctx, new ClaimRef(c.extClaimId(), c.claimNo())));
        } catch (SpiException e) {
            log.warn("supplier claim sync failed: claim={} kind={}", c.claimNo(), e.kind());
            tx.executeWithoutResult(s -> claims.touchSync(c.id(), clock.instant(), false));
            return false;
        }
        tx.executeWithoutResult(s -> apply(c.claimNo(), v));
        return true;
    }

    /** 按供应商视图推进（调用方事务内）。 */
    void apply(String claimNo, ClaimView v) {
        ClaimRow c = claims.find(claimNo).orElse(null);
        if (c == null) {
            return;
        }
        Instant now = clock.instant();
        if (v.updatedAt() != null && c.extUpdatedAt() != null && v.updatedAt().isBefore(c.extUpdatedAt())) {
            claims.touchSync(c.id(), now, false);
            return; // 乱序：比库里旧的视图丢弃
        }
        BigDecimal refund = v.refundAmount() == null ? null : v.refundAmount().amount();
        if (ClaimProgress.canMove(c.status(), v.status())) {
            if (ClaimProgress.REJECTED.equals(c.status())) {
                claims.clearSettled(c.id(), now); // 申诉后重新处理
            }
            claims.move(c.id(), c.version(), v.status().name(), v.rawStatus(), v.updatedAt(), refund, now);
        } else if (c.status().equals(v.status().name()) && refund != null && c.settledAmount() == null) {
            claims.move(c.id(), c.version(), c.status(), v.rawStatus(), v.updatedAt(), refund, now);
        } else {
            claims.touchSync(c.id(), now, false);
        }
        claims.find(claimNo).ifPresent(this::settleIfDone);
    }

    /** 到了结算条件就发一次 SupplierClaimSettled（调用方事务内）。 */
    void settleIfDone(ClaimRow c) {
        if (c.settledAt() != null) {
            return;
        }
        String type = ClaimProgress.settlementType(c.status(), c.type(), c.offline(), c.settledAmount() != null);
        if (type == null) {
            return;
        }
        if (claims.markSettled(c.id(), type, clock.instant()) == 0) {
            return;
        }
        PoRow po = pos.findPo(c.poId()).orElse(null);
        Currency cur = Currency.getInstance(c.currency() == null ? SiteContext.currencyCode() : c.currency());
        BigDecimal amount = "REFUND_TO_BALANCE".equals(type) || "RECEIVABLE".equals(type)
                ? (c.settledAmount() == null ? BigDecimal.ZERO : c.settledAmount())
                : BigDecimal.ZERO;
        events.publishEvent(new SupplierClaimSettled(
                DomainEvent.newEventId(),
                c.claimNo(),
                clock.instant(),
                c.claimNo(),
                po == null ? "" : po.poNo(),
                po == null ? "" : po.orderNo(),
                c.aftersaleNo(),
                c.supplierId(),
                Money.of(amount, cur),
                type,
                po == null ? SupplySettings.dropshipIdentity() : po.bizCode()));
        exceptions.closeOpen(AftersaleClaimListener.CLAIM_PENDING, SupplyExceptions.REF_CLAIM, c.claimNo(), type);
        if ("REJECTED".equals(type)) {
            exceptions.open(
                    c.supplierId(),
                    SupplyExceptions.CLAIM_REJECTED,
                    SupplyExceptions.REF_CLAIM,
                    c.claimNo(),
                    c.extStatus(),
                    po == null ? null : "po " + po.poNo());
        }
        log.info("supplier claim settled: claim={} type={} amount={}", c.claimNo(), type, amount.toPlainString());
    }

    /** 截止提醒；返回新开的工单数。 */
    public int deadlineCheck(int limit) {
        if (!settings.claimsEnabled()) {
            return 0;
        }
        claims.fillDeadlines(settings.claimSubmitWithin().toSeconds());
        int n = 0;
        for (ClaimRow c : claims.draftsDueBefore(clock.instant().plus(DEADLINE_WARN), limit)) {
            if (exceptions.everOpened(SupplyExceptions.CLAIM_DEADLINE, SupplyExceptions.REF_CLAIM, c.claimNo())) {
                continue; // 同一索赔只开一次
            }
            if (exceptions.open(
                    c.supplierId(),
                    SupplyExceptions.CLAIM_DEADLINE,
                    SupplyExceptions.REF_CLAIM,
                    c.claimNo(),
                    c.reasonCode(),
                    "deadline " + c.deadlineAt())) {
                n++;
            }
        }
        return n;
    }

    String supplierName(long supplierId) {
        return suppliers
                .findSupplier(supplierId)
                .map(SupplierRepository.SupplierRow::name)
                .orElse("");
    }
}
