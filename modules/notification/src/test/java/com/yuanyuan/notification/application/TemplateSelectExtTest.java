package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.domain.ext.TemplateSelectExt;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestRow;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 一期没有生产实现（变更 iteration-5 #502），用测试实现证明调用点：命中换模板；无命中、失败、部署前的摘要（没有 tags）用默认模板。 */
class TemplateSelectExtTest {

    @Extension(point = TemplateSelectExt.class, match = "tag:plat.final_sale")
    static class FinalSaleTemplate extends PlatformExtension implements TemplateSelectExt {
        @Override
        public String templateCode(String defaultCode) {
            return defaultCode + "_FINAL_SALE";
        }
    }

    @Extension(point = TemplateSelectExt.class, match = "tag:plat.boom")
    static class Boom extends PlatformExtension implements TemplateSelectExt {
        @Override
        public String templateCode(String defaultCode) {
            throw new IllegalStateException("boom");
        }
    }

    final OrderDigestMapper digests = mock(OrderDigestMapper.class);
    final EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    final NotificationSendApi sender = mock(NotificationSendApi.class);
    final RecipientResolver recipients = mock(RecipientResolver.class);
    final TradeMailListener listener = new TradeMailListener(
            digests,
            mappings,
            sender,
            recipients,
            mock(IdGenerator.class),
            Clock.systemUTC(),
            "https://www.x.test",
            ExtensionExecutor.of(new FinalSaleTemplate(), new Boom()));

    private String sentTemplate(String linesJson) {
        OrderDigestRow order = new OrderDigestRow();
        order.kind = "ORDER";
        order.userId = 7L;
        order.expectedCount = 1;
        order.payload = "{\"orderNo\":\"S1\",\"lines\":" + linesJson
                + ",\"itemAmount\":\"1.00\",\"discountAmount\":\"0.00\",\"freightAmount\":\"0.00\","
                + "\"taxAmount\":\"0.00\",\"regulatoryFeeAmount\":\"0.00\",\"payAmount\":\"1.00\",\"taxEstimated\":false,"
                + "\"paidAt\":\"2026-11-04T00:00:00Z\"}";
        OrderDigestRow pay = new OrderDigestRow();
        pay.kind = "PAYMENT";
        pay.payload = "{\"brief\":\"Visa\"}";
        when(digests.selectList(any())).thenReturn(List.of(order, pay));
        when(mappings.templates("OrderPaid", "BUYER")).thenReturn(List.of("ORDER_CONFIRMED"));
        RecipientResolver.Recipient to = mock(RecipientResolver.Recipient.class);
        when(to.email()).thenReturn("a@example.test");
        when(recipients.resolve(7L)).thenReturn(Optional.of(to));
        listener.trySendConfirmation("P1");
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        return c.getValue().templateCode();
    }

    private static String line(String tags) {
        return "[{\"title\":\"T\",\"quantity\":\"1\",\"payAmount\":\"1.00\"" + tags + "}]";
    }

    @Test
    void matchSelectsVariant() {
        assertThat(sentTemplate(line(",\"tags\":{\"plat.final_sale\":\"true\"}")))
                .isEqualTo("ORDER_CONFIRMED_FINAL_SALE");
    }

    @Test
    void noMatchUsesDefault() {
        assertThat(sentTemplate(line(",\"tags\":{}"))).isEqualTo("ORDER_CONFIRMED");
    }

    @Test
    void failureFallsBackToDefault() {
        assertThat(sentTemplate(line(",\"tags\":{\"plat.boom\":\"true\"}"))).isEqualTo("ORDER_CONFIRMED");
    }

    @Test
    void digestRegisteredBeforeTheDeployHasNoTags() {
        assertThat(sentTemplate(line(""))).isEqualTo("ORDER_CONFIRMED");
    }
}
