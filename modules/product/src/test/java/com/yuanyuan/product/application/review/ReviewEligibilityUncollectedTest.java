package com.yuanyuan.product.application.review;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.product.api.ProductBuyerApi;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 自提逾期未取结案的订单完成后不邀请评价（cn-#149）。 */
class ReviewEligibilityUncollectedTest {

    @Test
    void uncollectedPickupIsNotInvitedToReview() {
        ReviewCore core = mock(ReviewCore.class);
        ProductBuyerApi products = mock(ProductBuyerApi.class);
        new ReviewEligibilityListener(core, null, products)
                .on(new OrderCompleted(
                        "e1",
                        "S1",
                        Instant.EPOCH,
                        "P1",
                        1L,
                        1L,
                        OrderCompleted.UNCOLLECTED,
                        Instant.EPOCH,
                        DeliveryBy.PLATFORM,
                        Instant.EPOCH,
                        List.of(),
                        "vsshop.2c"));
        verifyNoInteractions(core, products);
    }
}
