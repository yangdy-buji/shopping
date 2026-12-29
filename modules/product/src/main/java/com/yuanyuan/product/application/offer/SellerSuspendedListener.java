package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.events.merchant.SellerSuspended;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 商家因资料逾期没确认被暂停：下架他全部在售商品（iteration-5 #1069）。重复投递没有副作用；有一个下不了架就整体重试。 */
@Component
class SellerSuspendedListener {

    static final String REASON = "SELLER_SUSPENDED";

    private final OfferMapper offers;
    private final OfferShelfService shelf;

    SellerSuspendedListener(OfferMapper offers, OfferShelfService shelf) {
        this.offers = offers;
        this.shelf = shelf;
    }

    @ApplicationModuleListener
    void on(SellerSuspended e) {
        for (OfferRow o : offers.selectList(new QueryWrapper<OfferRow>()
                .select("id")
                .eq("seller_id", e.sellerId())
                .eq("status", OfferStatus.ON_SHELF.name())
                .orderByAsc("id"))) {
            shelf.offShelfBySystem(o.id, REASON);
        }
    }
}
