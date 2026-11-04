package com.yuanyuan.trade.application.checkout;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

/** 测试替身：没有搭配服务的结算。 */
final class CheckoutServicesStub {

    private CheckoutServicesStub() {}

    static CheckoutServices noServices() {
        CheckoutServices s = mock(CheckoutServices.class);
        when(s.views(any(), any())).thenReturn(new CheckoutServices.Views(List.of(), List.of()));
        return s;
    }
}
