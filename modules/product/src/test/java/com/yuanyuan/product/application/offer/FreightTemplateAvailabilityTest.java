package com.yuanyuan.product.application.offer;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 上架前置条件“可用运费模板”的口径（iteration-4 #337）：指定模板启用且配送方一致，或该配送方有启用的默认模板。 */
class FreightTemplateAvailabilityTest {

    static FreightTemplateDto t(long id, boolean isDefault, String status, DeliveryBy by) {
        return new FreightTemplateDto(id, 1L, "T" + id, "BY_WEIGHT", isDefault, List.of(), status, 1, null, by);
    }

    @Test
    void defaultTemplateOfTheSameDeliveryByCoversOffersWithoutTemplate() {
        List<FreightTemplateDto> list = List.of(t(1, true, "ACTIVE", DeliveryBy.PLATFORM));
        assertThat(OfferShelfService.availableTemplate(list, null, DeliveryBy.PLATFORM))
                .isTrue();
        assertThat(OfferShelfService.availableTemplate(list, null, DeliveryBy.SELLER))
                .isFalse();
    }

    @Test
    void specifiedTemplateMustBeActive() {
        List<FreightTemplateDto> list = List.of(t(2, false, "DISABLED", DeliveryBy.PLATFORM));
        assertThat(OfferShelfService.availableTemplate(list, 2L, DeliveryBy.PLATFORM))
                .isFalse();
        assertThat(OfferShelfService.availableTemplate(
                        List.of(t(2, false, "ACTIVE", DeliveryBy.PLATFORM)), 2L, DeliveryBy.PLATFORM))
                .isTrue();
        assertThat(OfferShelfService.availableTemplate(List.of(), 2L, DeliveryBy.PLATFORM))
                .isFalse();
    }
}
