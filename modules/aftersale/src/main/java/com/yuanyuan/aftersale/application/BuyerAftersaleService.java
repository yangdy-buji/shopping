package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.ReturnLabelView;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.aftersale.application.AftersaleApplications.ApplyInput;
import com.yuanyuan.aftersale.application.AftersaleApplications.Plan;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.pricing.core.ItemType;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 买家端售后（AftersaleBuyerApi）。
 *
 * <p>资格判定在 {@link AftersaleEligibility}，未收到货申请与丢件选择在 {@link NotReceivedClaims}（iteration-5 #893）。
 */
@Service
class BuyerAftersaleService implements AftersaleBuyerApi {

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final AftersaleViews views;
    private final RedeliveryAddresses redelivery;
    private final AftersaleEligibility eligibility;
    private final NotReceivedClaims inr;

    BuyerAftersaleService(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            OrderFactsService facts,
            ReasonCatalog reasons,
            AftersaleViews views,
            RedeliveryAddresses redelivery,
            AftersaleEligibility eligibility,
            NotReceivedClaims inr) {
        this.eligibility = eligibility;
        this.inr = inr;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.facts = facts;
        this.reasons = reasons;
        this.views = views;
        this.redelivery = redelivery;
    }

    @Override
    @Transactional(readOnly = true)
    public EligibilityView checkEligibility(EligibilityQuery q) {
        return eligibility.check(q);
    }

    @Override
    @Transactional
    public AftersaleView apply(ApplyAftersaleCommand cmd) {
        String no = apps.idempotent(
                key("APPLY", cmd.buyerId(), cmd.requestId()),
                () -> apps.apply(new ApplyInput(
                                cmd.buyerId(),
                                cmd.orderNo(),
                                cmd.type(),
                                cmd.items(),
                                cmd.giftChoices(),
                                cmd.reasonCode(),
                                cmd.description(),
                                cmd.evidenceFileKeys(),
                                cmd.returnMethod(),
                                Initiator.BUYER,
                                Actor.buyer(cmd.buyerId()),
                                false,
                                null,
                                cmd.pickupFrom()))
                        .no());
        return views.buyerView(store.get(no));
    }

    @Override
    @Transactional
    public AftersaleView reportNotReceived(ReportNotReceivedCommand cmd) {
        String no = apps.idempotent(key("INR", cmd.buyerId(), cmd.requestId()), () -> inr.notReceived(cmd));
        return views.buyerView(store.get(no));
    }

    @Override
    @Transactional
    public AftersaleView resolveReturnToSender(ResolveReturnToSenderCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        String key = key("RTS_CHOICE", cmd.buyerId(), cmd.requestId());
        if (key != null && store.misc.registerRequest(AftersaleStore.truncate(key, 128), a.no(), s.nowUtc()) == 0) {
            return views.buyerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.CHOOSE_REDELIVERY);
        Actor actor = Actor.buyer(cmd.buyerId());
        if (cmd.reship()) {
            RedeliveryAddress to = cmd.shipTo();
            if (to == null
                    || blank(to.name())
                    || blank(to.street1())
                    || blank(to.city())
                    || blank(to.state())
                    || blank(to.zip())) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(
                                CommonError.COMMON_INVALID_ARGUMENT, "aftersale.redeliveryAddressRequired"));
            }
            // 退回的货已实物到仓：先按到仓回补，补发再按售后单号扣减（否则库存少一份）
            flow.refund.restock(a);
            redelivery.save(a.no(), to);
            inr.resolveLost(a, true, actor);
        } else {
            inr.resolveLost(a, false, actor);
        }
        return views.buyerView(store.get(a.no()));
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    @Override
    @Transactional
    public AftersaleView cancel(CancelAftersaleCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        if (a.status() == AftersaleStatus.CLOSED && "CANCELLED".equals(a.o.closeReason)) {
            return views.buyerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.CANCEL);
        flow.closer.close(a, "CANCELLED", Actor.buyer(cmd.buyerId()), AftersaleAction.CANCEL, null);
        return views.buyerView(a);
    }

    @Override
    @Transactional
    public AftersaleView modify(ModifyAftersaleCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        String key = key("MODIFY", cmd.buyerId(), cmd.requestId());
        if (key != null && store.misc.registerRequest(AftersaleStore.truncate(key, 128), a.no(), s.nowUtc()) == 0) {
            return views.buyerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.MODIFY);
        OrderContext ctx = facts.load(a.o.orderNo, a.no(), false);
        AftersaleType type = AftersaleType.valueOf(a.o.type);
        ReasonDef reason = reasons.require(cmd.reasonCode() == null ? a.o.reasonCode : cmd.reasonCode());
        List<ItemApply> items = cmd.items() == null || cmd.items().isEmpty()
                ? a.items.stream()
                        .filter(i -> ItemType.GOODS.name().equals(i.itemType))
                        .map(i -> new ItemApply(i.itemId, new Quantity(i.quantity), null))
                        .toList()
                : cmd.items();
        // 释放本单旧行锁后再判定（本单自身的锁不算“进行中”）
        List<LineSpec> lines = apps.lines(ctx, items, true);
        Plan plan = apps.plan(
                ctx,
                type,
                reason,
                lines,
                cmd.evidenceFileKeys(),
                apps.risk(a.o.userId),
                true,
                a.o.returnMethod == null ? null : ReturnMethod.valueOf(a.o.returnMethod));
        CreateSpec spec = new CreateSpec(
                ctx,
                type,
                Initiator.valueOf(a.o.initiator),
                null,
                reason,
                cmd.description() == null ? a.o.description : cmd.description(),
                cmd.evidenceFileKeys(),
                lines,
                cmd.giftChoices(),
                true,
                plan.decision().policyIn(),
                Actor.buyer(cmd.buyerId()),
                null,
                null);
        flow.replaceItems(a, spec);
        Actor buyer = Actor.buyer(cmd.buyerId());
        Instant d =
                flow.timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_AUDIT.name(), "POLICY_REVIEW", s.now());
        if (a.status() == AftersaleStatus.REJECTED) {
            a.o.resubmitCount = a.o.resubmitCount + 1;
            store.move(a, AftersaleStatus.WAIT_SELLER_AUDIT, "POLICY_REVIEW", d, buyer, AftersaleAction.MODIFY, null);
        } else {
            a.o.subNode = "POLICY_REVIEW";
            a.o.nodeDeadlineAt = AftersaleSupport.utc(d);
            store.save(a.o);
        }
        if (plan.decision().policyIn()) {
            apps.route(a, plan.decision(), true, buyer);
        }
        return views.buyerView(a);
    }

    @Override
    @Transactional
    public AftersaleView submitReturnShipment(SubmitReturnShipmentCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        if (a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE
                && a.shipment != null
                && cmd.trackingNo() != null
                && cmd.trackingNo().trim().equals(a.shipment.trackingNo)) {
            return views.buyerView(a); // 幂等：aftersaleNo + trackingNo
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.SUBMIT_RETURN);
        flow.returns.submitReturn(a, cmd.carrierCode(), cmd.trackingNo(), Actor.buyer(cmd.buyerId()));
        return views.buyerView(a);
    }

    @Override
    public ReturnLabelView getReturnLabel(long buyerId, String aftersaleNo) {
        Agg a = owned(buyerId, aftersaleNo, false);
        if (a.shipment == null) {
            return null;
        }
        if (a.shipment.labelUrl == null && a.status() == AftersaleStatus.WAIT_BUYER_RETURN) {
            // 面单失败（变更 iteration-5 #711）：已转客服的不再重买，提示可改自寄；暂时失败提示稍后自动重试
            if (ReturnShipmentView.LABEL_FAILED.equals(AftersaleViews.labelIssue(a.shipment))) {
                throw new BizException(AftersaleError.AFTERSALE_RETURN_LABEL_FAILED);
            }
            try {
                return AftersaleViews.label(flow.returns.ensureLabel(aftersaleNo));
            } catch (RuntimeException e) {
                ReturnShipmentRow now = store.misc.shipment(aftersaleNo);
                if (now != null && now.labelFailedAt != null) {
                    throw new BizException(AftersaleError.AFTERSALE_RETURN_LABEL_FAILED);
                }
                throw new BizException(
                        AftersaleError.AFTERSALE_RETURN_LABEL_FAILED,
                        MessageText.variant(AftersaleError.AFTERSALE_RETURN_LABEL_FAILED, "retrying"),
                        e);
            }
        }
        return AftersaleViews.label(a.shipment);
    }

    @Override
    @Transactional
    public String escalate(EscalateCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        if (a.o.caseNo != null) {
            return a.o.caseNo;
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.ESCALATE);
        store.log(
                a.no(),
                Actor.buyer(cmd.buyerId()),
                AftersaleAction.TRANSFERRED_TO_CS,
                null,
                null,
                cmd.reason(),
                null,
                true);
        return flow.closer.openCase(
                a,
                "AFTERSALE_ESCALATION",
                cmd.reason() == null ? (SiteContext.chinaSite() ? "买家申请平台介入" : "Customer escalation") : cmd.reason(),
                Priority.P3);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AftersaleSummaryView> list(long buyerId, AftersaleListQuery q) {
        return AftersaleQueries.search(store, views, buyerId, null, q, false);
    }

    @Override
    @Transactional(readOnly = true)
    public AftersaleDetailView detail(long buyerId, String aftersaleNo) {
        return views.detail(owned(buyerId, aftersaleNo, false), false);
    }

    private Agg owned(long buyerId, String no, boolean lock) {
        Agg a = lock ? lockOrNull(no) : store.find(no);
        if (a == null || a.o.userId != buyerId) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_FOUND);
        }
        return a;
    }

    private Agg lockOrNull(String no) {
        OrderRow o = store.orders.find(no);
        return o == null ? null : store.lock(no);
    }

    static String key(String op, long actorId, String requestId) {
        return requestId == null || requestId.isBlank() ? null : op + ":" + actorId + ":" + requestId;
    }

    static PageQuery page(AftersaleListQuery q) {
        return q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
    }
}
