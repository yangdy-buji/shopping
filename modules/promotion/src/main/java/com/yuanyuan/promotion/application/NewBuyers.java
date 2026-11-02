package com.yuanyuan.promotion.application;

import com.yuanyuan.promotion.api.AudienceRule;
import com.yuanyuan.user.api.CustomerLifecycleApi;
import com.yuanyuan.user.api.CustomerStage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 新客判定（设计“新客判定与新客名额”）：以用户模块买家生命周期为准（NEW）；用户服务不可用或未提供实现时按非新客处理，其他优惠照常。
 * 新客名额（new_buyer_quota）在 lock 与 checkIdentityOnPay 时占用，见 {@link PromotionCalcService}。
 */
@Component
class NewBuyers {

    private static final Logger log = LoggerFactory.getLogger(NewBuyers.class);

    private final ObjectProvider<CustomerLifecycleApi> lifecycle;

    NewBuyers(ObjectProvider<CustomerLifecycleApi> lifecycle) {
        this.lifecycle = lifecycle;
    }

    boolean isNew(Long buyerId) {
        if (buyerId == null) {
            return false;
        }
        CustomerLifecycleApi api = lifecycle.getIfAvailable();
        if (api == null) {
            return false;
        }
        try {
            CustomerLifecycleApi.CustomerLifecycleView v = api.get(buyerId);
            return v != null && v.stage() == CustomerStage.NEW;
        } catch (RuntimeException e) {
            log.warn("customer lifecycle unavailable, treat as not new: {}", e.toString());
            return false;
        }
    }

    static boolean newBuyerOnly(AudienceRule a) {
        return a != null && a.newBuyerOnly();
    }
}
