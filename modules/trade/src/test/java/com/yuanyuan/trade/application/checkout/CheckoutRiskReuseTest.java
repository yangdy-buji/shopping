package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.PriceResultAssembler;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.application.pricing.PricingService;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.RiskApi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 结算刷新与操作复用会话已有的风控结论，不再每次调 RiskApi.assess 抬高频率计数（iteration-2 #92 落地，iteration-4 #282）；
 * 没有已知结论（创建会话、提交）时照常判定。
 */
class CheckoutRiskReuseTest {

    final PricingService pricing = mock(PricingService.class);
    final RiskApi risk = mock(RiskApi.class);
    final CheckoutCalculator calculator = new CheckoutCalculator(
            pricing,
            mock(BuyerApi.class),
            risk,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            CheckoutServicesStub.noServices(),
            mock(com.yuanyuan.config.api.ExtDefinitionQueryApi.class),
            mock(com.yuanyuan.fulfillment.api.PickupApi.class));

    final CheckoutSession.Input input =
            new CheckoutSession.Input(List.of(), null, Map.of(), CouponMode.AUTO, List.of(), Map.of(), Map.of());
    final CheckoutSession session = new CheckoutSession(
            "sid", 1L, CheckoutSource.BUY_NOW, null, 1, input, null, "dev", Instant.EPOCH, Instant.EPOCH);

    CheckoutRiskReuseTest() {
        when(pricing.price(any(), anyLong(), any(), any())).thenAnswer(inv -> {
            TradePriceContext ctx =
                    new TradePriceContext(PricingMode.CONFIRM, 1L, null, Money.USD, Instant.EPOCH, List.of(), null);
            return new PricingService.Priced(ctx, PriceResultAssembler.assemble(ctx));
        });
        when(risk.assess(any())).thenReturn(new RiskApi.RiskAssessment(RiskApi.RiskVerdict.ALLOW, List.of(), 0, null));
    }

    @Test
    void refreshReusesSessionVerdict() {
        CheckoutCalculator.Calculation created =
                calculator.compute(session, input, PricingMode.CONFIRM, null, null, null, List.of(), 0, 1);
        verify(risk, times(1)).assess(any());
        assertThat(created.snapshot().riskVerdict()).isEqualTo("ALLOW");

        // 刷新 / 操作：带上会话快照里的结论，不再判定
        CheckoutCalculator.Calculation refreshed = calculator.compute(
                session, input, PricingMode.CONFIRM, null, null, created.result(), List.of(), 0, 2, "ALLOW");
        assertThat(refreshed.snapshot().riskVerdict()).isEqualTo("ALLOW");
        verify(risk, times(1)).assess(any());

        // BLOCK 结论被复用时结算页照常给出阻断警告
        CheckoutCalculator.Calculation blocked = calculator.compute(
                session, input, PricingMode.CONFIRM, null, null, created.result(), List.of(), 0, 3, "BLOCK");
        assertThat(blocked.snapshot().riskVerdict()).isEqualTo("BLOCK");
        assertThat(blocked.result().warnings()).anyMatch(w -> w.code().equals("RISK_BLOCKED"));
        verify(risk, times(1)).assess(any());

        // 提交（不带已知结论）每次重新判定
        calculator.compute(session, input, PricingMode.SUBMIT, null, null, created.result(), List.of(), 0, 3);
        verify(risk, times(2)).assess(any());
    }
}
