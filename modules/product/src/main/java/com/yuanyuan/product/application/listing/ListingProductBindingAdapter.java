package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.product.application.catalog.ListingProductBinding;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionOfferMapper;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionOfferRow;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 产品审核通过（PRODUCT_BOUND）时回填 listing_submission_offer.product_id；只改该提交单号下的行（同一 offer 在多个版本中都有行）。 */
@Component
class ListingProductBindingAdapter implements ListingProductBinding {

    private final ListingSubmissionOfferMapper offers;

    ListingProductBindingAdapter(ListingSubmissionOfferMapper offers) {
        this.offers = offers;
    }

    @Override
    public void productsBound(String listingSubmissionNo, Map<Long, Long> offerToProduct) {
        offerToProduct.forEach((offerId, productId) -> offers.update(
                null,
                new UpdateWrapper<ListingSubmissionOfferRow>()
                        .eq("submission_no", listingSubmissionNo)
                        .eq("offer_id", offerId)
                        .set("product_id", productId)));
    }
}
