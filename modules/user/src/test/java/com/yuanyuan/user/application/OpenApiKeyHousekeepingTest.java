package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.OpenApiKeyMapper;
import com.yuanyuan.user.infrastructure.OpenApiKeyRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OpenApiKeyHousekeepingTest {

    final OpenApiKeyMapper keys = mock(OpenApiKeyMapper.class);
    final AdminAccountMapper accounts = mock(AdminAccountMapper.class);
    final NotificationSendApi notifications = mock(NotificationSendApi.class);
    boolean mappingEnabled = true;
    final SysConfig config = mock(SysConfig.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-11-04T00:00:00Z"), ZoneOffset.UTC);

    OpenApiKeyRow key;

    @BeforeEach
    void setUp() {
        when(config.get(any())).thenReturn(Optional.empty());
        when(config.getInt(any(), org.mockito.ArgumentMatchers.anyInt())).thenCallRealMethod();
        key = new OpenApiKeyRow();
        key.id = 11L;
        key.name = "Agent";
        key.keyPrefix = "key-prefix-1";
        key.createdBy = 5L;
        key.createdAt = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(keys.selectList(any())).thenReturn(List.of(key));
    }

    OpenApiKeyHousekeeping housekeeping(String ops) {
        when(notifications.emailMappingEnabled("OpenApiKeyIdle", "OPS", "OPEN_API_KEY_UNUSED"))
                .thenReturn(mappingEnabled);
        return new OpenApiKeyHousekeeping(keys, accounts, notifications, config, clock, ops, "https://admin.test");
    }

    AdminAccountRow admin(String status) {
        AdminAccountRow a = new AdminAccountRow();
        a.status = status;
        a.loginEmail = "staff@example.test";
        return a;
    }

    @Test
    void disabledMappingStopsTheReminderWithoutMarkingTheKey() {
        mappingEnabled = false;
        assertThat(housekeeping("ops@example.test").remindIdle()).isZero();
        verify(notifications, never()).sendNow(any());
        verify(keys, never()).update(any(), any());
    }

    @Test
    void remindsTheCreatorWithoutSecretsAndMarksTheKey() {
        when(accounts.selectById(5L)).thenReturn(admin("ACTIVE"));
        assertThat(housekeeping("ops@example.test").remindIdle()).isEqualTo(1);
        ArgumentCaptor<SendNowCommand> cmd = ArgumentCaptor.forClass(SendNowCommand.class);
        verify(notifications).sendNow(cmd.capture());
        assertThat(cmd.getValue().templateCode()).isEqualTo(OpenApiKeyHousekeeping.TEMPLATE);
        assertThat(cmd.getValue().address()).isEqualTo("staff@example.test");
        assertThat(cmd.getValue().variables())
                .containsEntry("keyPrefix", "key-prefix-1")
                .containsEntry("idleDays", "90")
                .containsEntry("lastUsed", "never")
                .containsEntry("adminUrl", "https://admin.test/system/open-api-keys");
        verify(keys).update(any(), any());
    }

    @Test
    void fallsBackToOpsWhenCreatorIsGoneAndWaitsWhenNobodyIsConfigured() {
        when(accounts.selectById(5L)).thenReturn(admin("DISABLED"));
        assertThat(housekeeping("ops@example.test").remindIdle()).isEqualTo(1);
        ArgumentCaptor<SendNowCommand> cmd = ArgumentCaptor.forClass(SendNowCommand.class);
        verify(notifications).sendNow(cmd.capture());
        assertThat(cmd.getValue().address()).isEqualTo("ops@example.test");

        OpenApiKeyHousekeeping none = housekeeping(" ");
        org.mockito.Mockito.clearInvocations(notifications, keys);
        assertThat(none.remindIdle()).isZero();
        verify(notifications, never()).sendNow(any());
        verify(keys, never()).update(any(), any());
    }

    @Test
    void requestIdChangesOnlyWithANewIdlePeriod() {
        String first = OpenApiKeyHousekeeping.requestId(key);
        assertThat(OpenApiKeyHousekeeping.requestId(key)).isEqualTo(first);
        key.lastUsedAt = LocalDateTime.of(2026, 3, 1, 0, 0);
        assertThat(OpenApiKeyHousekeeping.requestId(key)).isNotEqualTo(first);
    }
}
