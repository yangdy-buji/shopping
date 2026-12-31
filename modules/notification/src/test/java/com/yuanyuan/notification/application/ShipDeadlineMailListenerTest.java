package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.events.fulfillment.ShipDeadlineAlert;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 发货期限运营邮件（cn-#166）：只带单号、期限与后台链接；映射停用或没配运营邮箱不发。 */
class ShipDeadlineMailListenerTest {

    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);

    ShipDeadlineMailListener listener(String ops) {
        return new ShipDeadlineMailListener(mappings, sender, ops, "https://admin.test");
    }

    static ShipDeadlineAlert alert(boolean overdue) {
        return new ShipDeadlineAlert(
                "e1",
                "DL1",
                Instant.parse("2026-12-27T06:10:00Z"),
                "S1",
                1L,
                "DL1",
                Instant.parse("2026-12-28T06:07:00Z"),
                overdue,
                "self.vsshop.2c");
    }

    @Test
    void sendsOrderDeadlineAndLinkToOps() {
        when(mappings.templates("ShipDeadlineAlert", "OPS")).thenReturn(List.of(ShipDeadlineMailListener.TEMPLATE));
        listener("ops@test").on(alert(true));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        assertThat(c.getValue().requestId()).isEqualTo("SHIP_DEADLINE_ALERT:e1");
        assertThat(c.getValue().variables())
                .containsOnlyKeys("orderNo", "deliveryNo", "state", "shipBy", "adminUrl")
                .containsEntry("state", "已超过发货期限")
                .containsEntry("adminUrl", "https://admin.test/fulfillment/shipping");
    }

    @Test
    void disabledMappingOrMissingOpsMailboxSendsNothing() {
        when(mappings.templates("ShipDeadlineAlert", "OPS")).thenReturn(List.of());
        listener("ops@test").on(alert(false));
        when(mappings.templates("ShipDeadlineAlert", "OPS")).thenReturn(List.of(ShipDeadlineMailListener.TEMPLATE));
        listener(" ").on(alert(false));
        verify(sender, never()).sendForEvent(any());
    }
}
