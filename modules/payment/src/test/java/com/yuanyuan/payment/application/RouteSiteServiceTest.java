package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.payment.api.PaymentRouteSiteApi.RouteChange;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 站点初始化对齐支付路由（中国站 cn-#29）：启用币种含站点币种的行、停用其余；已在目标状态的不改；无币种条件的行视为通用。 */
class RouteSiteServiceTest {

    final ProviderRouteMapper routes = mock(ProviderRouteMapper.class);
    final PaySupport s = mock(PaySupport.class);
    final RouteSiteService svc = new RouteSiteService(routes, s);

    static ProviderRouteMapper.RouteState row(long id, String provider, String conditions, int enabled) {
        ProviderRouteMapper.RouteState r = new ProviderRouteMapper.RouteState();
        r.id = id;
        r.provider = provider;
        r.conditions = conditions;
        r.enabled = enabled;
        return r;
    }

    @Test
    void chinaSiteDisablesUsdRoutesAndEnablesCnyRoutes() {
        when(routes.all())
                .thenReturn(List.of(
                        row(1, "stripe", "{\"methods\":[\"CARD\"],\"currencies\":[\"USD\"],\"minAmount\":\"0.50\"}", 1),
                        row(2, "paypal", "{\"methods\":[\"PAYPAL\"],\"currencies\":[\"USD\"]}", 1),
                        row(101, "wechatpay", "{\"methods\":[\"WECHAT_PAY\"],\"currencies\":[\"CNY\"]}", 0),
                        row(102, "alipay", "{\"methods\":[\"ALIPAY\"],\"currencies\":[\"CNY\"]}", 1),
                        row(200, "any", "{\"methods\":[\"CARD\"]}", 1)));

        List<RouteChange> changes = svc.alignToCurrency("CNY");

        assertThat(changes)
                .containsExactly(
                        new RouteChange(1, "stripe", false),
                        new RouteChange(2, "paypal", false),
                        new RouteChange(101, "wechatpay", true));
        verify(routes).setEnabled(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq(0), any());
        verify(routes).setEnabled(org.mockito.ArgumentMatchers.eq(101L), org.mockito.ArgumentMatchers.eq(1), any());
        verify(routes, never()).setEnabled(org.mockito.ArgumentMatchers.eq(102L), anyInt(), any());
        verify(routes, never()).setEnabled(org.mockito.ArgumentMatchers.eq(200L), anyInt(), any());
    }

    @Test
    void alreadyAlignedChangesNothing() {
        when(routes.all()).thenReturn(List.of(row(1, "stripe", "{\"currencies\":[\"USD\"]}", 1)));
        assertThat(svc.alignToCurrency("USD")).isEmpty();
        verify(routes, never()).setEnabled(anyLong(), anyInt(), any());
    }
}
