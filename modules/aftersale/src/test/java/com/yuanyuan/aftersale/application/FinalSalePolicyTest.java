package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** AftersalePolicyExt：plat.final_sale 的订单行没有无理由退货窗口（专题“模型扩展与打标”§6，变更 iteration-5 #359）。 */
class FinalSalePolicyTest {

    private static ItemForAftersale item(String policy, Map<String, String> attrs) {
        ItemForAftersale it = mock(ItemForAftersale.class);
        when(it.afterSalePolicyJson()).thenReturn(policy);
        when(it.extAttrs()).thenReturn(attrs);
        return it;
    }

    @Test
    void finalSaleTurnsTheReturnWindowOff() {
        String json = "{\"returnDays\":30,\"refundOnly\":false,\"freeReturn\":true,\"policyVersion\":\"v1\"}";
        PolicySnapshot normal = OrderFactsService.policy(item(json, Map.of()));
        assertThat(normal.returnDays()).isEqualTo(30);
        assertThat(normal.nonReturnable()).isFalse();
        PolicySnapshot tagged = OrderFactsService.policy(item(json, Map.of("plat.final_sale", "")));
        assertThat(tagged.nonReturnable()).isTrue();
        assertThat(tagged.freeReturn()).isTrue();
    }

    @Test
    void finalSaleWithoutAPolicySnapshotIsStillNonReturnable() {
        assertThat(OrderFactsService.policy(item(null, Map.of("plat.final_sale", "")))
                        .nonReturnable())
                .isTrue();
        assertThat(OrderFactsService.policy(item(null, null)).nonReturnable()).isFalse();
    }
}
