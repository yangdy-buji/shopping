package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.user.api.UserTagApi;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 限定受众的商品能不能买（变更 iteration-5 #1056）。 */
class OfferAudienceTest {

    final ExtDefinitionQueryApi defs = mock(ExtDefinitionQueryApi.class);
    final UserTagApi userTags = mock(UserTagApi.class);
    final OfferAudience audience = new OfferAudience(defs, userTags);

    static OfferSnapshotView offer(long id, Map<String, Object> tags) {
        OfferSnapshotView o = mock(OfferSnapshotView.class);
        when(o.offerId()).thenReturn(id);
        when(o.tags()).thenReturn(tags);
        return o;
    }

    @Test
    void ordinaryGoodsNeverReadUserTags() {
        assertThat(audience.denied(1L, List.of(offer(1, Map.of()), offer(2, null))))
                .isEmpty();
        verifyNoInteractions(userTags);
    }

    @Test
    void testGoodsAreDeniedToGuestsAndUntaggedMembers() {
        List<OfferSnapshotView> offers = List.of(offer(1, Map.of()), offer(2, Map.of("plat.test", "")));
        when(userTags.activeCodes(8L)).thenReturn(Set.of("plat.test"));
        assertThat(audience.denied(null, offers)).containsExactly(2L);
        assertThat(audience.denied(7L, offers)).containsExactly(2L);
        assertThat(audience.denied(8L, offers)).isEmpty();
        verify(userTags).activeCodes(8L);
    }
}
