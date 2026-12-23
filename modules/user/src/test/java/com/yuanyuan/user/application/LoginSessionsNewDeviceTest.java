package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.infrastructure.AuthSessionMapper;
import com.yuanyuan.user.infrastructure.AuthSessionRow;
import com.yuanyuan.user.infrastructure.SessionStore;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 新设备登录提醒：有邮箱发邮件，只有手机号的账号发站内信（cn-#88）。 */
class LoginSessionsNewDeviceTest {

    final AuthSessionMapper rows = mock(AuthSessionMapper.class);
    final UserMapper users = mock(UserMapper.class);
    final NotificationSendApi notifications = mock(NotificationSendApi.class);
    final LoginSessions sessions = new LoginSessions(
            rows, mock(SessionStore.class), users, notifications, Clock.systemUTC(), "https://shop.example");

    NotificationSendApi.SendNowCommand reminderFor(String email, String phone) {
        // 第一次查这个设备（没有），第二次查历史（有）
        when(rows.selectCount(any())).thenReturn(0L, 3L);
        when(rows.insert(any(AuthSessionRow.class))).thenAnswer(i -> {
            i.<AuthSessionRow>getArgument(0).id = 9L;
            return 1;
        });
        UserRow u = new UserRow();
        u.id = 7L;
        u.email = email;
        u.phone = phone;
        when(users.selectById(7L)).thenReturn(u);

        AuthApi.LoginRecord r = sessions.record(new AuthApi.RecordLoginCommand(
                "BUYER", 7L, "sid", "device-1", "ua", "1.1.1.1", Instant.now().plusSeconds(60), false));

        assertThat(r.newDevice()).isTrue();
        ArgumentCaptor<NotificationSendApi.SendNowCommand> cmd =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(notifications).sendNow(cmd.capture());
        return cmd.getValue();
    }

    @Test
    void phoneOnlyAccountsGetAnInboxMessageLinkingToTheAccountPage() {
        NotificationSendApi.SendNowCommand cmd = reminderFor(null, "+8613800138000");
        assertThat(cmd.channel()).isEqualTo("INBOX");
        assertThat(cmd.templateCode()).isEqualTo("AUTH_NEW_DEVICE");
        assertThat(cmd.address()).isNull();
        assertThat(cmd.variables()).containsEntry("link", "/account").containsKey("device");
    }

    @Test
    void accountsWithAnEmailStillGetTheEmail() {
        NotificationSendApi.SendNowCommand cmd = reminderFor("ann@example.test", null);
        assertThat(cmd.channel()).isEqualTo("EMAIL");
        assertThat(cmd.variables()).containsKey("revokeUrl");
    }
}
