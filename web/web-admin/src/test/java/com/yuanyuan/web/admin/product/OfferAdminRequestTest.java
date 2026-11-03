package com.yuanyuan.web.admin.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.api.OfferSellerApi;
import java.util.List;
import org.junit.jupiter.api.Test;

class OfferAdminRequestTest {

    static OfferAdminController.SaveOfferRequest request(String fulfillmentType, List<String> deliveryModes) {
        return new OfferAdminController.SaveOfferRequest(
                null,
                null,
                "1",
                null,
                "SKU-1",
                null,
                null,
                fulfillmentType,
                null,
                deliveryModes,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void parsesFulfillmentTypeAndDeliveryModesIgnoringCase() {
        OfferSellerApi.SaveOfferCommand cmd =
                request("physical", List.of("Seller", "PLATFORM")).toApi(null);
        assertThat(cmd.fulfillmentType()).isEqualTo(FulfillmentType.PHYSICAL);
        assertThat(cmd.deliveryModes()).containsExactly(DeliveryBy.SELLER, DeliveryBy.PLATFORM);
        assertThat(request("VOUCHER", null).toApi(null).deliveryModes()).isNull();
    }

    @Test
    void invalidValuesKeepTheirErrorCodes() {
        assertThatThrownBy(() -> request("ON_SITE_SERVICE", null).toApi(null))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "PRODUCT_NOT_SUPPORTED_YET");
        assertThatThrownBy(() -> request("PHYSICAL", List.of("DRONE")).toApi(null))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "COMMON_INVALID_ARGUMENT")
                .hasMessageContaining("Delivery modes must be PLATFORM or SELLER.");
    }
}
