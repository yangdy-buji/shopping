package com.yuanyuan.web.buyer.account;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.user.api.UserError;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 注销 / 删除请求的前置检查（一期收尾 A2，设计变更 iteration-4 #317）：有未完结的订单（待付款、待发货、已发货未完成）或进行中的售后时不允许，
 * 与亚马逊一致（进行中的订单与退款结束后再关闭账号）。用户模块不能调用交易与售后，检查放在接口层编排；展示（closure-check）与执行
 * （close、DELETE 请求）共用本类同一套判定。
 */
@Component
public class ClosureGuard {

    static final List<AftersaleStatus> ACTIVE_AFTERSALE = List.of(
            AftersaleStatus.INTERCEPTING,
            AftersaleStatus.WAIT_SELLER_AUDIT,
            AftersaleStatus.WAIT_BUYER_RETURN,
            AftersaleStatus.WAIT_SELLER_RECEIVE,
            AftersaleStatus.INTERVENING,
            AftersaleStatus.REFUNDING,
            AftersaleStatus.RESHIPPING);

    private final BuyerOrderApi orders;
    private final AftersaleBuyerApi aftersales;

    ClosureGuard(BuyerOrderApi orders, AftersaleBuyerApi aftersales) {
        this.orders = orders;
        this.aftersales = aftersales;
    }

    /** 阻止原因：OPEN_ORDERS / OPEN_RETURNS；空表示可以注销。 */
    public List<String> blockers(long userId) {
        List<String> out = new ArrayList<>();
        PageQuery one = new PageQuery(1, 1);
        long openOrders = 0;
        for (BuyerOrderTab tab : List.of(BuyerOrderTab.WAIT_PAY, BuyerOrderTab.WAIT_SHIP, BuyerOrderTab.SHIPPED)) {
            openOrders += orders.list(userId, tab, one).total();
        }
        if (openOrders > 0) {
            out.add("OPEN_ORDERS");
        }
        long openReturns = aftersales
                .list(userId, new AftersaleListQuery(ACTIVE_AFTERSALE, null, null, null, null, null, null, one))
                .total();
        if (openReturns > 0) {
            out.add("OPEN_RETURNS");
        }
        return out;
    }

    /** 删除请求与注销共用的前置判定：15 分钟内登录过、没有未完结订单与售后。 */
    public void requireCloseable(SessionPrincipal p, Instant now) {
        if (!p.recentlyAuthenticated(now)) {
            throw new BizException(UserError.AUTH_REAUTH_REQUIRED);
        }
        List<String> blockers = blockers(p.accountId());
        if (!blockers.isEmpty()) {
            throw new BizException(
                    UserError.USER_CLOSURE_BLOCKED,
                    UserError.USER_CLOSURE_BLOCKED.defaultMessage(),
                    Map.of("blockers", blockers));
        }
    }
}
