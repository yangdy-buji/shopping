package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestRow;
import java.lang.reflect.Method;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.transaction.annotation.Propagation;

/**
 * 订单确认是最要紧的那封邮件（变更 iteration-5 #302）：临时故障要传出监听器让事件保持未完成，重放时再发；
 * 监听器不开事务，否则 sendForEvent 会退回提交后发送，重投链断开。
 */
class TradeMailRetryTest {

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
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor.of());

    TradeMailRetryTest() {
        OrderDigestRow order = new OrderDigestRow();
        order.kind = "ORDER";
        order.userId = 7L;
        order.expectedCount = 1;
        order.payload = """
                {"orderNo":"S1","lines":[],"itemAmount":"1.00","discountAmount":"0.00","freightAmount":"0.00",
                 "taxAmount":"0.00","regulatoryFeeAmount":"0.00","payAmount":"1.00","taxEstimated":false,
                 "paidAt":"2026-11-04T00:00:00Z"}""";
        OrderDigestRow payment = new OrderDigestRow();
        payment.kind = "PAYMENT";
        payment.payload = "{\"brief\":\"Visa ending in 4242\"}";
        when(digests.selectList(any())).thenReturn(List.of(order, payment));
        when(mappings.templates("OrderPaid", "BUYER")).thenReturn(List.of("ORDER_CONFIRMED"));
        when(recipients.resolve(anyLong()))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(7L, "buyer@example.test", null, "en-US")));
    }

    @Test
    void temporaryFailurePropagatesAndTheReplaySendsWithTheSameRequestId() {
        when(sender.sendForEvent(any()))
                .thenThrow(new ChannelTemporaryException(MessagingError.CHANNEL_EMAIL_UNAVAILABLE, "smtp 454"))
                .thenReturn(new NotificationSendApi.SendResult("M1", "SENT"));

        assertThatThrownBy(() -> listener.trySendConfirmation("P1")).isInstanceOf(ChannelTemporaryException.class);
        listener.trySendConfirmation("P1");

        ArgumentCaptor<NotificationSendApi.SendNowCommand> sent =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender, times(2)).sendForEvent(sent.capture());
        assertThat(sent.getAllValues())
                .extracting(NotificationSendApi.SendNowCommand::requestId)
                .containsOnly("ORDER_CONFIRMED:P1");
    }

    @Test
    void mailListenersRunOutsideATransactionSoRetriesReachTheEventRegistry() {
        for (Method m : TradeMailListener.class.getDeclaredMethods()) {
            ApplicationModuleListener a = m.getAnnotation(ApplicationModuleListener.class);
            if (a != null) {
                assertThat(a.propagation()).as(m.getName()).isEqualTo(Propagation.NOT_SUPPORTED);
            }
        }
    }
}
