package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.CatalogAdminApi.OfferListItemView;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import org.springframework.stereotype.Component;

/** 运营视角的 offer 查询（全部商家），与商家视角列表共用同一实现。 */
@Component
public class OfferQueries {

    private final OfferService offers;

    OfferQueries(OfferService offers) {
        this.offers = offers;
    }

    public PageResult<OfferListItemView> search(OfferQuery query, PageQuery page) {
        return offers.search(query, page);
    }
}
