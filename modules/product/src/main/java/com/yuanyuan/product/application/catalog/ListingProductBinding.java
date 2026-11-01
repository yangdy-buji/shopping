package com.yuanyuan.product.application.catalog;

import java.util.Map;

/**
 * 发品协议提交的 offer 绑定产品后的回填端口（由 listing 子域实现）：在产品审核通过的同一事务内，
 * 把 listing_submission_offer.product_id 回填为各 offer 实际绑定的变体。
 */
public interface ListingProductBinding {

    /** @param offerToProduct 本次绑定的 offerId → productId（只回填该提交单号下的对应行） */
    void productsBound(String listingSubmissionNo, Map<Long, Long> offerToProduct);
}
