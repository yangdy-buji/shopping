package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.application.AftersaleApplications.ApplyInput;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.domain.ForceRefundReviewRule;
import com.yuanyuan.aftersale.domain.ForceRefundReviewStatus;
import com.yuanyuan.aftersale.domain.TimeoutAction;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.TimeoutConfigRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理后台客服与运营（AftersaleAdminApi）与只读查询（AftersaleQueryApi）。 */
@Service
class AdminAftersaleService implements AftersaleAdminApi, AftersaleQueryApi {

    static final String PICKUP_DIFF_REASON = "SHORT_WEIGHT";
    static final String PICKUP_DIFF_MAX_KEY = "fulfillment.pickup.refund-max-amount";
    static final BigDecimal PICKUP_DIFF_MAX = new BigDecimal("50");
    static final String THRESHOLD_KEY = "aftersale.force-refund-review-threshold";

    /** aftersale_request 中按订单串行强制退款的锚点键前缀（订单号最长 32，远小于键长 128）。 */
    static final String FORCE_ORDER_LOCK_PREFIX = "FORCE_ORDER_LOCK:";

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final AftersaleViews views;
    private final AftersaleTimeoutService timeouts;
    private final ForceRefundReviews reviews;
    private final OrderEntries entries;
    private final OrderFactsService facts;
    private final PickupLimits pickupLimits;

    AdminAftersaleService(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            AftersaleViews views,
            AftersaleTimeoutService timeouts,
            ForceRefundReviews reviews,
            OrderEntries entries,
            OrderFactsService facts,
            PickupLimits pickupLimits) {
        this.pickupLimits = pickupLimits;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.views = views;
        this.timeouts = timeouts;
        this.reviews = reviews;
        this.entries = entries;
        this.facts = facts;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AftersaleSummaryView> list(Long sellerId, AftersaleListQuery query) {
        return AftersaleQueries.search(store, views, null, sellerId, query, true);
    }

    @Override
    @Transactional
    public AftersaleView createOnBehalf(PlatformAftersaleCommand cmd) {
        if (!cmd.force()) {
            return views.sellerView(store.get(onBehalf(cmd, platformKey(cmd))));
        }
        ForceRefundResult r = requestForceRefund(cmd);
        if (r.aftersale() == null) {
            // 旧入口不登记待复核：超过阈值须经 requestForceRefund（本事务回滚，不留 PENDING 记录）
            throw new BizException(AftersaleError.AFTERSALE_REVIEW_REQUIRED);
        }
        return r.aftersale();
    }

    @Override
    @Transactional
    public ForceRefundResult requestForceRefund(PlatformAftersaleCommand cmd) {
        if (!cmd.force() || cmd.type() == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "forceRefundCommandRequired"));
        }
        String key = AftersaleStore.truncate("FORCE:" + platformKey(cmd), 160);
        // 按订单串行：“已执行 + 待复核”累计的读取与本次登记必须原子，否则并发的拆单请求各自读到旧累计、都不超过阈值而绕过双人复核。
        // 锚点行放在本模块的幂等登记表，用 INSERT … ON DUPLICATE KEY UPDATE 一条语句建行或加排他锁（见 lockAnchor）。
        lockOrderForForceRefund(cmd.orderNo());
        Optional<ForceRefundReviews.Row> existing = reviews.byKey(key);
        if (existing.isPresent()) {
            return result(existing.get().view());
        }
        Money amount = apps.requestedAmount(cmd.orderNo(), cmd.items());
        BigDecimal prior = reviews.orderForcedTotal(cmd.orderNo());
        Money threshold =
                s.configMoney(THRESHOLD_KEY, Money.of(ForceRefundReviewRule.DEFAULT_THRESHOLD, SiteContext.currency()));
        boolean review = ForceRefundReviewRule.needsReview(amount.amount(), prior, threshold.amount());
        String reviewNo = s.no("FR");
        reviews.insert(new ForceRefundReviews.NewReview(
                reviewNo,
                key,
                cmd.orderNo(),
                cmd.type(),
                cmd.items(),
                cmd.reasonCode(),
                cmd.description(),
                cmd.caseNo(),
                amount,
                prior,
                threshold,
                review ? ForceRefundReviewStatus.PENDING : ForceRefundReviewStatus.AUTO_APPROVED,
                cmd.operatorId()));
        if (!review) {
            reviews.bindAftersale(reviewNo, onBehalf(cmd, platformKey(cmd)));
        }
        return result(reviews.byNo(reviewNo).orElseThrow().view());
    }

    @Override
    @Transactional
    public AftersaleView refundPickupDifference(PickupDifferenceCommand cmd) {
        // 与强制退款共用订单锚点：累计的读取与建单必须原子，否则并发两笔各自都不超过上限
        lockOrderForForceRefund(cmd.orderNo());
        String no = apps.idempotent(
                BuyerAftersaleService.key("PICKUP_DIFF", cmd.operatorId(), cmd.requestId()),
                () -> pickupDifference(cmd));
        return views.sellerView(store.get(no));
    }

    private String pickupDifference(PickupDifferenceCommand cmd) {
        var ctx = facts.load(cmd.orderNo(), "", false);
        var order = ctx.order();
        if (order.sellerId() != cmd.sellerId()) {
            throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
        }
        if (!order.pickup() || order.deliveredAt() == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "pickupDifferenceAfterHandOver"));
        }
        pickupLimits.require(ctx, false); // 逾期未取结案的没有差价可退
        Money max = s.configMoney(PICKUP_DIFF_MAX_KEY, Money.of(PICKUP_DIFF_MAX, SiteContext.currency()));
        BigDecimal prior = store.orders.appliedTotal(cmd.orderNo(), PICKUP_DIFF_REASON);
        if (cmd.amount() == null
                || cmd.amount().amount().signum() <= 0
                || prior.add(cmd.amount().amount()).compareTo(max.amount()) > 0) {
            throw new BizException(
                    AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                    MessageText.variant(
                            AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                            "pickupDifference",
                            max.amount().toPlainString(),
                            prior.toPlainString()));
        }
        return apps.apply(new ApplyInput(
                        null,
                        cmd.orderNo(),
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(new ItemApply(cmd.itemId(), Quantity.ZERO, cmd.amount())),
                        List.of(),
                        PICKUP_DIFF_REASON,
                        null,
                        List.of(),
                        null,
                        Initiator.PLATFORM,
                        Actor.platform(cmd.operatorId()),
                        true,
                        null))
                .no();
    }

    @Override
    @Transactional
    public ForceRefundResult reviewForceRefund(ForceRefundReviewCommand cmd) {
        ForceRefundReviews.Row row =
                reviews.byNo(cmd.reviewNo()).orElseThrow(() -> new BizException(AftersaleError.AFTERSALE_NOT_FOUND));
        ForceRefundReviewView v = row.view();
        if (!ForceRefundReviewStatus.PENDING.name().equals(v.status())) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "reviewIsNotPending"));
        }
        if (!ForceRefundReviewRule.canReview(v.requestedBy(), cmd.reviewerId())) {
            throw new BizException(AftersaleError.AFTERSALE_SELF_REVIEW);
        }
        ForceRefundReviewStatus status =
                cmd.approved() ? ForceRefundReviewStatus.APPROVED : ForceRefundReviewStatus.REJECTED;
        if (reviews.review(v.reviewNo(), row.version(), status, cmd.reviewerId(), cmd.remark()) == 0) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "reviewChangedConcurrently"));
        }
        if (cmd.approved()) {
            // 以发起人的申请执行（initiator = PLATFORM，操作人 = 发起人）；执行失败整个事务回滚，记录仍为 PENDING
            PlatformAftersaleCommand exec = new PlatformAftersaleCommand(
                    "REVIEW:" + v.reviewNo(),
                    v.requestedBy(),
                    v.orderNo(),
                    v.type(),
                    v.items(),
                    v.reasonCode(),
                    v.description(),
                    v.caseNo(),
                    true);
            String no = onBehalf(exec, platformKey(exec));
            store.log(
                    no,
                    Actor.platform(cmd.reviewerId()),
                    AftersaleAction.APPROVE,
                    null,
                    null,
                    "Force refund second review approved: " + v.reviewNo(),
                    v.amount(),
                    false);
            reviews.bindAftersale(v.reviewNo(), no);
        }
        return result(reviews.byNo(v.reviewNo()).orElseThrow().view());
    }

    @Override
    @Transactional(readOnly = true)
    public List<ForceRefundReviewView> listForceRefundReviews(String status) {
        ForceRefundReviewStatus st = status == null || status.isBlank()
                ? ForceRefundReviewStatus.PENDING
                : ForceRefundReviewStatus.parse(status.trim())
                        .orElseThrow(() -> new BizException(
                                AftersaleError.AFTERSALE_STATE_INVALID,
                                MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "invalidStatus")));
        return reviews.list(st);
    }

    /** 强制退款按订单加锁（锁随事务结束释放）；锚点键不与写接口幂等键重叠。 */
    private void lockOrderForForceRefund(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
        }
        String anchor = FORCE_ORDER_LOCK_PREFIX + orderNo;
        store.misc.lockAnchor(anchor, s.nowUtc());
    }

    private ForceRefundResult result(ForceRefundReviewView v) {
        return new ForceRefundResult(v, v.aftersaleNo() == null ? null : views.sellerView(store.get(v.aftersaleNo())));
    }

    private static String platformKey(PlatformAftersaleCommand cmd) {
        return BuyerAftersaleService.key("PLATFORM", cmd.operatorId(), cmd.requestId());
    }

    /** 代客建单（force 时跳过审核直接进入退款）：幂等键同一 requestKey 返回第一次的售后单号。 */
    private String onBehalf(PlatformAftersaleCommand cmd, String key) {
        return apps.idempotent(
                key,
                () -> apps.apply(new ApplyInput(
                                null,
                                cmd.orderNo(),
                                cmd.type(),
                                cmd.items(),
                                List.of(),
                                cmd.reasonCode(),
                                cmd.description(),
                                List.of(),
                                null,
                                Initiator.PLATFORM,
                                Actor.platform(cmd.operatorId()),
                                cmd.force(),
                                cmd.caseNo()))
                        .no());
    }

    /** 不加 @Transactional：RefundRetries.retry 自己管理短事务，调支付在事务与售后单行锁之外（变更 iteration-4 #194）。 */
    @Override
    public AftersaleView retryRefund(String aftersaleNo, long operatorId) {
        flow.refundRetries.retry(aftersaleNo, operatorId);
        return views.sellerView(store.get(aftersaleNo));
    }

    @Override
    @Transactional
    public void updateTimeoutConfig(TimeoutConfigCommand cmd) {
        if (cmd.node() == null
                || cmd.timeoutMinutes() <= 0
                || TimeoutAction.parse(cmd.timeoutAction()).isEmpty()) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "invalidTimeoutConfig"));
        }
        TimeoutConfigRow r = new TimeoutConfigRow();
        r.aftersaleType = cmd.type() == null ? TimeoutRules.ANY : cmd.type().name();
        r.node = cmd.node().name();
        r.subNode = TimeoutRules.ANY;
        r.timeoutMinutes = cmd.timeoutMinutes();
        r.timeoutAction = cmd.timeoutAction();
        r.updatedBy = cmd.operatorId();
        r.updatedAt = s.nowUtc();
        store.misc.upsertTimeoutConfig(r);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TimeoutConfigView> listTimeoutConfigs() {
        return store.misc.timeoutConfigs().stream()
                .filter(r -> TimeoutRules.ANY.equals(r.subNode))
                .map(r -> new TimeoutConfigView(
                        TimeoutRules.ANY.equals(r.aftersaleType) ? null : AftersaleType.valueOf(r.aftersaleType),
                        AftersaleStatus.valueOf(r.node),
                        r.timeoutMinutes,
                        r.timeoutAction))
                .toList();
    }

    @Override
    public AftersaleView replayTimeout(String aftersaleNo, long operatorId) {
        store.get(aftersaleNo);
        String action = timeouts.handle(aftersaleNo, true);
        s.txNew(st -> {
            store.log(
                    aftersaleNo,
                    Actor.platform(operatorId),
                    AftersaleAction.TIMEOUT,
                    null,
                    null,
                    "Replayed timeout: " + action,
                    null,
                    false);
            return null;
        });
        return views.sellerView(store.get(aftersaleNo));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AftersaleSummaryView> listByOrder(String orderNo) {
        return views.summaries(store.orders.listByOrder(orderNo), true);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AftersaleSummaryView> find(String aftersaleNo) {
        return Optional.ofNullable(store.orders.find(aftersaleNo)).map(o -> views.summary(o, true));
    }

    @Override
    public int returnWindowDays() {
        return s.policy().defaultReturnDays();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<com.yuanyuan.aftersale.api.OrderAftersaleProgress> orderProgress(String orderNo) {
        return com.yuanyuan.aftersale.domain.BuyerVisibility.orderProgress(store.orders.listByOrder(orderNo).stream()
                .map(o -> com.yuanyuan.aftersale.api.AftersaleStatus.valueOf(o.status))
                .toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.yuanyuan.trade.api.ActionView> orderEntries(String orderNo) {
        return entries.of(orderNo);
    }
}
