package com.yuanyuan.web.buyer.aftersale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.BuyerApi;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 退回发件人后的选择（变更 iteration-4 #382）：地址只取本人地址簿；缺地址 / 非数字 400；退款不解析地址；幂等键取请求头。 */
class RedeliveryControllerTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    final AftersaleBuyerApi aftersale = mock(AftersaleBuyerApi.class);
    final BuyerApi buyers = mock(BuyerApi.class);
    final RedeliveryController controller = new RedeliveryController(aftersale, buyers);

    static MockHttpServletRequest buyer() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "b", Set.of(), NOW, NOW, 1L));
        return http;
    }

    @Test
    void reshipResolvesTheBuyersOwnAddress() {
        when(buyers.addressForOrder(42L, 7L))
                .thenReturn(new BuyerApi.AddressSnapshot(
                        7L,
                        new BuyerApi.Address("Ann", "+15125550100", "US", "TX", "Austin", "9 New St", null, "78701"),
                        "h",
                        false,
                        false,
                        true));
        when(aftersale.resolveReturnToSender(any()))
                .thenReturn(new AftersaleView("AS1", AftersaleStatus.RESHIPPING, null, List.of("ESCALATE")));
        var r = controller.redelivery(
                "AS1", new RedeliveryController.AfsRedeliveryRequest(null, true, " 7 "), "K1", buyer());
        assertThat(r.status()).isEqualTo("RESHIPPING");
        ArgumentCaptor<AftersaleBuyerApi.ResolveReturnToSenderCommand> c =
                ArgumentCaptor.forClass(AftersaleBuyerApi.ResolveReturnToSenderCommand.class);
        verify(aftersale).resolveReturnToSender(c.capture());
        assertThat(c.getValue().requestId()).isEqualTo("K1");
        assertThat(c.getValue().buyerId()).isEqualTo(42L);
        assertThat(c.getValue().reship()).isTrue();
        assertThat(c.getValue().shipTo())
                .isEqualTo(new AftersaleBuyerApi.RedeliveryAddress(
                        "Ann", "9 New St", null, "Austin", "TX", "78701", "US", "+15125550100"));
    }

    @Test
    void refundNeedsNoAddressAndBadAddressIdsAreRejected() {
        when(aftersale.resolveReturnToSender(any()))
                .thenReturn(new AftersaleView("AS1", AftersaleStatus.REFUNDING, null, List.of()));
        controller.redelivery("AS1", new RedeliveryController.AfsRedeliveryRequest("R1", false, null), null, buyer());
        verify(buyers, never())
                .addressForOrder(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong());
        for (String bad : new String[] {null, " ", "abc"}) {
            assertThatThrownBy(() -> controller.redelivery(
                            "AS1", new RedeliveryController.AfsRedeliveryRequest("R2", true, bad), null, buyer()))
                    .as(String.valueOf(bad))
                    .isInstanceOf(BizException.class);
        }
    }
}
