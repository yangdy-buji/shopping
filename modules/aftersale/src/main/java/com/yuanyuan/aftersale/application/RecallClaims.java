package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleRecallApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RecallClaimRules;
import com.yuanyuan.aftersale.domain.RecallClaimRules.Route;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.Decision;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.infrastructure.RecallLineMapper;
import com.yuanyuan.aftersale.infrastructure.RecallLineMapper.LineRow;
import com.yuanyuan.aftersale.infrastructure.RecallLineMapper.StatsRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.CsCaseInternalApi.OpenSystemCaseCommand;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 召回类售后（AftersaleRecallApi；变更 iteration-5 #69、#70）：
 * <ul>
 *   <li>{@link #register}（OrderRecallRefundRequired 带 recallNo）：逐行登记——未出库的行建系统“仅退款（未发货）”并拦截（与封禁同一路径），
 *       已出库的 GOODS 行开放召回售后（ELIGIBLE）；已退完、已在其他售后单中、已出库的赠品行记 SKIPPED</li>
 *   <li>{@link #claim}：按召回补救方式建单（不经 ReturnPolicyEngine：无窗口 / 滥用名单 / 不可退限制，免退货，赠品不退不扣）</li>
 * </ul>
 */
@Service
class RecallClaims implements AftersaleRecallApi {

    private static final Logger log = LoggerFactory.getLogger(RecallClaims.class);
    static final String REASON = "PRODUCT_RECALL";
    static final String CASE_SOURCE = "RECALL_REPAIR";
    static final String BLOCK_CASE_SOURCE = "PRODUCT_BLOCKED";

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final RecallLineMapper lines;
    private final CsCaseInternalApi cs;

    RecallClaims(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            OrderFactsService facts,
            ReasonCatalog reasons,
            RecallLineMapper lines,
            CsCaseInternalApi cs) {
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.facts = facts;
        this.reasons = reasons;
        this.lines = lines;
        this.cs = cs;
    }

    /** 登记召回行并对未出库的行建系统退款单；须在事务内调用。返回系统退款的售后单号（没有为空）。 */
    String register(OrderRecallRefundRequired e) {
        OrderContext ctx = facts.load(e.bizNo(), "", false);
        LocalDateTime now = s.nowUtc();
        List<Long> unshipped = new ArrayList<>();
        for (Long itemId : e.itemIds()) {
            ItemForAftersale it = ctx.items().get(itemId);
            if (it == null || it.itemType() == ItemType.SERVICE) {
                continue;
            }
            boolean shipped = it.shippedAt() != null;
            boolean refundable =
                    ctx.line(itemId).remainingQty().isPositive() && (!shipped || it.itemType() == ItemType.GOODS);
            boolean locked = store.lines.itemLockOwner(itemId) != null;
            RecallLineStatus st = RecallClaimRules.initialStatus(shipped, refundable, locked);
            lines.insert(
                    e.recallNo(),
                    itemId,
                    e.bizNo(),
                    ctx.order().userId(),
                    e.remedy(),
                    e.recallTitle() == null ? "" : AftersaleStore.truncate(e.recallTitle(), 200),
                    it.title() == null ? "" : AftersaleStore.truncate(it.title(), 255),
                    st.name(),
                    null,
                    now);
            if (st == RecallLineStatus.AUTO_REFUND) {
                unshipped.add(itemId);
            }
        }
        if (unshipped.isEmpty()) {
            return null;
        }
        String no = apps.systemUnshipped(
                e.bizNo(), unshipped, SystemTrigger.PRODUCT_RECALL, REASON, Initiator.SYSTEM, Actor.SYSTEM);
        if (no != null) {
            lines.attachAftersale(e.recallNo(), unshipped, no, now);
        }
        return no;
    }

    /**
     * 单纯封禁（OrderRecallRefundRequired 无 recallNo，设计 售后“系统售后”）：未出库的行建系统“仅退款（未发货）”并拦截，
     * 已出库的 GOODS 行转客服待办（每行一张，幂等键 子单号:行号）；须在事务内调用（变更 iteration-5 #181）。
     * 行的 shippedAt 取子单全部发货时间：部分发货的子单这里仍算未出库，已离仓的包裹由拦截失败转客服（INTERCEPT_FAILED）。
     */
    String registerBlocked(OrderRecallRefundRequired e) {
        OrderContext ctx = facts.load(e.bizNo(), "", false);
        List<Long> ids = e.itemIds() == null || e.itemIds().isEmpty()
                ? List.copyOf(ctx.lines().keySet())
                : e.itemIds();
        List<Long> unshipped = new ArrayList<>();
        for (Long itemId : ids) {
            ItemForAftersale it = ctx.items().get(itemId);
            if (it == null || it.itemType() == ItemType.SERVICE) {
                continue;
            }
            if (it.shippedAt() == null) {
                unshipped.add(itemId);
            } else if (it.itemType() == ItemType.GOODS
                    && ctx.line(itemId).remainingQty().isPositive()) {
                cs.openSystemCase(new OpenSystemCaseCommand(
                        BLOCK_CASE_SOURCE,
                        e.bizNo() + ":" + itemId,
                        e.bizNo(),
                        null,
                        ctx.order().userId(),
                        ctx.order().sellerId(),
                        "Follow-up on a shipped item that is no longer sold: " + it.title(),
                        Priority.P2));
            }
        }
        return unshipped.isEmpty()
                ? null
                : apps.systemUnshipped(
                        e.bizNo(), unshipped, SystemTrigger.PRODUCT_RECALL, REASON, Initiator.SYSTEM, Actor.SYSTEM);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RecallLineView> listForBuyer(long buyerId, String recallNo) {
        return lines.byUser(buyerId, recallNo == null || recallNo.isBlank() ? null : recallNo).stream()
                .map(RecallClaims::view)
                .toList();
    }

    @Override
    @Transactional
    public RecallLineView claim(ClaimRecallCommand cmd) {
        LineRow l = lines.find(cmd.recallNo(), cmd.itemId());
        if (l == null || l.userId != cmd.buyerId()) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_FOUND);
        }
        apps.idempotent(
                cmd.requestId() == null ? null : "RECALL_CLAIM:" + cmd.buyerId() + ":" + cmd.requestId(),
                () -> doClaim(l, cmd));
        return view(lines.find(cmd.recallNo(), cmd.itemId()));
    }

    private String doClaim(LineRow l, ClaimRecallCommand cmd) {
        Route route = RecallClaimRules.route(RecallLineStatus.valueOf(l.status), l.remedy, cmd.choice());
        OrderContext ctx = facts.load(l.orderNo, "", false);
        LocalDateTime now = s.nowUtc();
        if (route == Route.CS_CASE) {
            String caseNo = cs.openSystemCase(new OpenSystemCaseCommand(
                    CASE_SOURCE,
                    l.recallNo + ":" + l.itemId,
                    l.orderNo,
                    null,
                    l.userId,
                    ctx.order().sellerId(),
                    "Recall repair " + l.recallNo + ": " + l.itemTitle,
                    Priority.P2));
            claimed(l, route, null, caseNo, now);
            return caseNo;
        }
        ReasonDef reason = reasons.require(REASON);
        boolean auto = RecallClaimRules.autoApprove(route);
        AftersaleType type = RecallClaimRules.type(route);
        Actor buyer = Actor.buyer(l.userId);
        Agg a = flow.create(new CreateSpec(
                ctx,
                type,
                Initiator.BUYER,
                SystemTrigger.PRODUCT_RECALL,
                reason,
                "Product recall " + l.recallNo + " (" + l.remedy + ")",
                List.of(),
                List.of(new LineSpec(l.itemId, ctx.line(l.itemId).remainingQty(), null)),
                List.of(),
                false,
                auto,
                buyer,
                null,
                null));
        claimed(l, route, a.no(), null, now);
        apps.route(
                a,
                new Decision(auto, List.of(REASON, auto ? "POLICY_IN" : "POLICY_OUT"), null, false, false, null),
                auto,
                buyer);
        return a.no();
    }

    private void claimed(LineRow l, Route route, String aftersaleNo, String caseNo, LocalDateTime now) {
        if (lines.claim(l.recallNo, l.itemId, l.version, l.remedy, aftersaleNo, caseNo, now) == 0) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "requestInProgress"));
        }
        log.info(
                "recall {} item {} claimed: {} {}",
                l.recallNo,
                l.itemId,
                route,
                aftersaleNo == null ? caseNo : aftersaleNo);
    }

    @Override
    @Transactional(readOnly = true)
    public RecallStatsView stats(String recallNo) {
        StatsRow r = lines.stats(recallNo);
        return new RecallStatsView(
                recallNo,
                n(r == null ? null : r.lineCount),
                n(r == null ? null : r.eligibleLines),
                n(r == null ? null : r.autoRefundLines),
                n(r == null ? null : r.claimedLines),
                n(r == null ? null : r.completedLines),
                n(r == null ? null : r.buyers));
    }

    private static long n(Long v) {
        return v == null ? 0 : v;
    }

    static RecallLineView view(LineRow l) {
        RecallLineStatus st = RecallLineStatus.valueOf(l.status);
        return new RecallLineView(
                l.recallNo,
                l.recallTitle,
                l.orderNo,
                l.itemId,
                l.itemTitle,
                l.remedy,
                st,
                RecallClaimRules.claimable(st),
                l.claimedRemedy,
                l.aftersaleNo,
                l.aftersaleStatus == null ? null : AftersaleStatus.valueOf(l.aftersaleStatus),
                l.caseNo,
                AftersaleSupport.instant(l.createdAt),
                l.claimedAt == null ? null : AftersaleSupport.instant(l.claimedAt));
    }
}
