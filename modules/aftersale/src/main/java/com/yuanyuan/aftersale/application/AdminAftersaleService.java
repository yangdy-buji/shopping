package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.application.AftersaleApplications.ApplyInput;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.TimeoutConfigRow;
import com.yuanyuan.common.BizException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理后台客服与运营（AftersaleAdminApi）与只读查询（AftersaleQueryApi）。 */
@Service
class AdminAftersaleService implements AftersaleAdminApi, AftersaleQueryApi {

    private static final Set<String> ACTIONS =
            Set.of("AUTO_APPROVE", "CLOSE", "AUTO_INSPECT_PASS", "TRANSFER_TO_CS", "ALERT");

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final AftersaleViews views;
    private final AftersaleTimeoutService timeouts;

    AdminAftersaleService(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            AftersaleViews views,
            AftersaleTimeoutService timeouts) {
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.views = views;
        this.timeouts = timeouts;
    }

    @Override
    @Transactional
    public AftersaleView createOnBehalf(PlatformAftersaleCommand cmd) {
        String key = BuyerAftersaleService.key("PLATFORM", cmd.operatorId(), cmd.requestId());
        String no = apps.idempotent(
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
        return views.sellerView(store.get(no));
    }

    @Override
    @Transactional
    public AftersaleView retryRefund(String aftersaleNo, long operatorId) {
        Agg a = store.lock(aftersaleNo);
        flow.refund.retry(a, operatorId);
        return views.sellerView(store.get(aftersaleNo));
    }

    @Override
    @Transactional
    public void updateTimeoutConfig(TimeoutConfigCommand cmd) {
        if (cmd.node() == null
                || cmd.timeoutMinutes() <= 0
                || cmd.timeoutAction() == null
                || !ACTIONS.contains(cmd.timeoutAction())) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID, "invalid timeout config");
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
        return store.orders.listByOrder(orderNo).stream()
                .map(o -> views.summary(o, true))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AftersaleSummaryView> find(String aftersaleNo) {
        return Optional.ofNullable(store.orders.find(aftersaleNo)).map(o -> views.summary(o, true));
    }
}
