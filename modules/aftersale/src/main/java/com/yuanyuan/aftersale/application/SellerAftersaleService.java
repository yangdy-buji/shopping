package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleSellerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemAmount;
import com.yuanyuan.aftersale.api.RefundSplit;
import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.ReturnFlow.InspectInput;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy;
import com.yuanyuan.aftersale.domain.RefundMath.Preview;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.pricing.core.ComponentAmount;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理后台“售后处理（异常队列）”（AftersaleSellerApi；一期自营 sellerId = 1）。 */
@Service
class SellerAftersaleService implements AftersaleSellerApi {

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final AftersaleViews views;
    private final OrderFactsService facts;

    SellerAftersaleService(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            AftersaleViews views,
            OrderFactsService facts) {
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.views = views;
        this.facts = facts;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AftersaleSummaryView> list(long sellerId, AftersaleListQuery query) {
        return AftersaleQueries.search(store, views, null, sellerId, query, true);
    }

    @Override
    @Transactional(readOnly = true)
    public AftersaleDetailView detail(long sellerId, String aftersaleNo) {
        return views.detail(owned(sellerId, aftersaleNo, false), true);
    }

    @Override
    @Transactional(readOnly = true)
    public RefundPreviewView previewRefund(RefundPreviewQuery q) {
        Agg a = owned(q.sellerId(), q.aftersaleNo(), false);
        Map<Long, Money> approved = amounts(q.approvedItems());
        // 未给退运费：与同意时同一默认（未收到货 / 丢件按规则，其余取已写入的，E27）
        Preview p = flow.refund.preview(a, approved, q.refundFreight());
        List<RefundPreviewLine> lines = p.lines().stream()
                .map(l -> new RefundPreviewLine(
                        l.itemId(),
                        l.quantity(),
                        l.maxByQuantity(),
                        l.lineBalance(),
                        l.approved(),
                        splits(l.itemId(), l.splits()),
                        l.violation()))
                .toList();
        return new RefundPreviewView(
                a.no(),
                lines,
                p.refundFreight(),
                p.freightBalance(),
                splits(0L, p.freightSplits()),
                p.returnLabelFee(),
                p.giftDeduction(),
                p.refundTotal(),
                p.valid());
    }

    static List<RefundSplit> splits(long itemId, List<ComponentAmount> parts) {
        return parts.stream()
                .map(c -> new RefundSplit(itemId, c.component(), c.sourceId(), c.bearer(), c.amount()))
                .toList();
    }

    @Override
    @Transactional
    public AftersaleView approve(ApproveAftersaleCommand cmd) {
        Agg a = owned(cmd.sellerId(), cmd.aftersaleNo(), true);
        if (!first("APPROVE", cmd.operatorId(), cmd.requestId(), a)) {
            return views.sellerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.sellerActions(a), AftersaleActionPolicy.APPROVE);
        boolean charge = false;
        ReturnMethod method = cmd.returnMethod();
        if (method == ReturnMethod.PREPAID_LABEL || method == ReturnMethod.QR_CODE || method == null) {
            var ctx = facts.load(a.o.orderNo, a.no(), false);
            charge = ReturnPolicyEngine.chargeLabel(
                    Responsibility.valueOf(a.o.responsibility),
                    facts.policyOf(ctx, ctx.item(a.items.get(0).itemId)),
                    method == null ? ReturnMethod.PREPAID_LABEL : method);
        }
        flow.approve(
                a,
                amounts(cmd.approvedItems()),
                cmd.refundFreight(),
                method,
                cmd.returnWarehouseId(),
                cmd.reshipWithReturn(),
                charge,
                actor(cmd.operatorId(), cmd.byPlatform()),
                "Approved by staff");
        return views.sellerView(a);
    }

    @Override
    @Transactional
    public AftersaleView redoService(RedoServiceCommand cmd) {
        Agg a = owned(cmd.sellerId(), cmd.aftersaleNo(), true);
        if (!first("REDO_SERVICE", cmd.operatorId(), cmd.requestId(), a)) {
            return views.sellerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.sellerActions(a), AftersaleActionPolicy.REDO_SERVICE);
        Actor actor = actor(cmd.operatorId(), cmd.byPlatform());
        for (var it : a.items) {
            String redo = flow.services.redo(a.no(), it.workOrderNo, cmd.remark());
            store.log(a.no(), actor, AftersaleAction.SERVICE_REDO, null, null, "Redo work order " + redo, null, true);
        }
        flow.closer.close(a, "SERVICE_REDONE", actor, AftersaleAction.SERVICE_REDO, cmd.remark());
        return views.sellerView(a);
    }

    @Override
    @Transactional
    public AftersaleView reject(RejectAftersaleCommand cmd) {
        Agg a = owned(cmd.sellerId(), cmd.aftersaleNo(), true);
        if (!first("REJECT", cmd.operatorId(), cmd.requestId(), a)) {
            return views.sellerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.sellerActions(a), AftersaleActionPolicy.REJECT);
        if (cmd.reason() == null || cmd.reason().isBlank()) {
            throw new BizException(AftersaleError.AFTERSALE_REASON_INVALID);
        }
        Actor actor = actor(cmd.operatorId(), cmd.byPlatform());
        Instant d = flow.timeouts.deadline(a.o.type, AftersaleStatus.REJECTED.name(), TimeoutRules.ANY, s.now());
        store.move(a, AftersaleStatus.REJECTED, null, d, actor, AftersaleAction.REJECT, cmd.reason());
        if (cmd.evidenceFileKeys() != null && !cmd.evidenceFileKeys().isEmpty()) {
            long logId = store.logId(a.no(), actor, AftersaleAction.REJECT, "Evidence", null, true);
            cmd.evidenceFileKeys().forEach(k -> store.addEvidence(a.no(), logId, actor, k));
        }
        return views.sellerView(a);
    }

    @Override
    @Transactional
    public AftersaleView negotiate(NegotiateCommand cmd) {
        Agg a = owned(cmd.sellerId(), cmd.aftersaleNo(), true);
        if (!first("NEGOTIATE", cmd.operatorId(), cmd.requestId(), a)) {
            return views.sellerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.sellerActions(a), AftersaleActionPolicy.NEGOTIATE);
        store.log(
                a.no(),
                actor(cmd.operatorId(), cmd.byPlatform()),
                AftersaleAction.NEGOTIATE,
                null,
                null,
                cmd.message(),
                cmd.proposedAmount(),
                !cmd.internalNote());
        return views.sellerView(a);
    }

    @Override
    @Transactional
    public AftersaleView inspect(InspectCommand cmd) {
        Agg a = owned(cmd.sellerId(), cmd.aftersaleNo(), true);
        if (!first("INSPECT", cmd.operatorId(), cmd.requestId(), a)) {
            return views.sellerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.sellerActions(a), AftersaleActionPolicy.INSPECT);
        flow.returns.inspect(
                a,
                new InspectInput(
                        cmd.result(),
                        cmd.remark(),
                        cmd.evidenceFileKeys(),
                        cmd.restockItemIds(),
                        cmd.giftReturned(),
                        cmd.inspectedAmounts(),
                        actor(cmd.operatorId(), cmd.byPlatform())));
        return views.sellerView(a);
    }

    @Override
    @Transactional
    public AftersaleView initiateRefund(SellerInitiateRefundCommand cmd) {
        String key = BuyerAftersaleService.key("SELLER_REFUND", cmd.operatorId(), cmd.requestId());
        String no = apps.idempotent(key, () -> {
            var ctx = facts.load(cmd.orderNo(), "", false);
            if (ctx.order().sellerId() != cmd.sellerId()) {
                throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
            }
            // 按行件数退（2026-11-28 staging 走查 FC-1：曾只传行 id、按整行退）；未填件数的行退剩余全部
            java.util.Map<Long, com.yuanyuan.common.Quantity> requested = new java.util.LinkedHashMap<>();
            if (cmd.items() != null) {
                cmd.items().forEach(i -> requested.put(i.itemId(), i.quantity()));
            }
            String created = apps.systemUnshipped(
                    cmd.orderNo(),
                    requested,
                    null,
                    cmd.reasonCode() == null ? "OUT_OF_STOCK" : cmd.reasonCode(),
                    Initiator.SELLER,
                    actor(cmd.operatorId(), cmd.byPlatform()));
            if (created == null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                        MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "nothingUnshippedToRefund"));
            }
            if (cmd.description() != null) {
                store.log(
                        created,
                        actor(cmd.operatorId(), cmd.byPlatform()),
                        AftersaleAction.APPLY,
                        null,
                        null,
                        cmd.description(),
                        null,
                        false);
            }
            return created;
        });
        return views.sellerView(store.get(no));
    }

    /** 平台员工处理第三方商家的单时记为平台，商家在时间线上能看出不是自己人操作的。 */
    private static Actor actor(long operatorId, boolean byPlatform) {
        return byPlatform ? Actor.platform(operatorId) : Actor.seller(operatorId);
    }

    private boolean first(String op, long operatorId, String requestId, Agg a) {
        String key = BuyerAftersaleService.key(op, operatorId, requestId);
        return key == null || store.misc.registerRequest(AftersaleStore.truncate(key, 128), a.no(), s.nowUtc()) == 1;
    }

    private Agg owned(long sellerId, String no, boolean lock) {
        Agg a = store.find(no);
        if (a == null || a.o.sellerId != sellerId) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_FOUND);
        }
        return lock ? store.lock(no) : a;
    }

    static Map<Long, Money> amounts(List<ItemAmount> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        Map<Long, Money> m = new HashMap<>();
        for (ItemAmount i : items) {
            m.put(i.itemId(), i.amount());
        }
        return m;
    }
}
