package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PrivacyAdminApi;
import com.yuanyuan.user.api.PrivacyRequestApi;
import com.yuanyuan.user.api.PrivacyRequestStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.infrastructure.PrivacyRequestMapper;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 后台代买家提交删除请求（中国站 cn-#63）：原因必填；走与买家自己提交同一流程（请求号加 adm: 前缀幂等）；记审计。 */
class PrivacyDeleteOnBehalfTest {

    final PrivacyRequestMapper requests = mock(PrivacyRequestMapper.class);
    final PrivacyStore store = mock(PrivacyStore.class);
    final AuditApi audit = mock(AuditApi.class);
    final PrivacyRequestService submitter = mock(PrivacyRequestService.class);
    final Instant now = Instant.parse("2026-12-13T00:00:00Z");
    final PrivacyAdminService svc = new PrivacyAdminService(
            requests,
            store,
            mock(PrivacyTaskService.class),
            mock(PrivacyDispatcher.class),
            mock(PrivacyMails.class),
            mock(UserMapper.class),
            audit,
            mock(JdbcClient.class),
            Clock.fixed(now, ZoneOffset.UTC),
            submitter);

    static PrivacyRequestRow stored(String requestNo, long userId) {
        PrivacyRequestRow r = new PrivacyRequestRow();
        r.requestNo = requestNo;
        r.type = PrivacyRequestType.DELETE.name();
        r.subjectUserId = userId;
        r.status = PrivacyRequestStatus.IN_PROGRESS.name();
        r.verificationStatus = "VERIFIED";
        r.receivedAt = LocalDateTime.of(2026, 12, 13, 0, 0);
        r.dueAt = LocalDateTime.of(2027, 1, 27, 0, 0);
        return r;
    }

    @Test
    void submitsADeleteRequestForTheBuyerAndAuditsTheOperator() {
        when(submitter.submit(any()))
                .thenReturn(new PrivacyRequestApi.SubmitResult(
                        "PR1", PrivacyRequestStatus.IN_PROGRESS, Instant.parse("2027-01-27T00:00:00Z")));
        when(requests.selectOne(any())).thenReturn(stored("PR1", 42));
        when(store.tasks("PR1")).thenReturn(List.of());

        PrivacyAdminApi.PrivacyRequestDetail d = svc.submitDeleteOnBehalf(42, " req-9 ", "  监护人反映未满十四周岁  ", 7);

        ArgumentCaptor<PrivacyRequestApi.SubmitPrivacyRequestCommand> cmd =
                ArgumentCaptor.forClass(PrivacyRequestApi.SubmitPrivacyRequestCommand.class);
        verify(submitter).submit(cmd.capture());
        assertThat(cmd.getValue().requestId()).isEqualTo("adm:req-9");
        assertThat(cmd.getValue().type()).isEqualTo(PrivacyRequestType.DELETE);
        assertThat(cmd.getValue().userId()).isEqualTo(42L);
        assertThat(cmd.getValue().gpc()).isFalse();

        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("privacy:request:create-on-behalf");
        assertThat(a.getValue().accountId()).isEqualTo(7L);
        assertThat(a.getValue().targetType()).isEqualTo("PRIVACY_REQUEST");
        assertThat(a.getValue().targetId()).isEqualTo("PR1");
        assertThat(a.getValue().reason()).isEqualTo("监护人反映未满十四周岁");
        assertThat(a.getValue().detail()).containsEntry("userId", "42").containsEntry("type", "DELETE");

        assertThat(d.summary().requestNo()).isEqualTo("PR1");
        assertThat(d.summary().type()).isEqualTo(PrivacyRequestType.DELETE);
        assertThat(d.summary().userId()).isEqualTo(42L);
    }

    @Test
    void noRequestIdIsPassedThroughForSubmitToReject() {
        when(submitter.submit(any()))
                .thenThrow(new BizException(com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT));

        assertThatThrownBy(() -> svc.submitDeleteOnBehalf(42, null, "reason", 7))
                .isInstanceOf(BizException.class);

        ArgumentCaptor<PrivacyRequestApi.SubmitPrivacyRequestCommand> cmd =
                ArgumentCaptor.forClass(PrivacyRequestApi.SubmitPrivacyRequestCommand.class);
        verify(submitter).submit(cmd.capture());
        assertThat(cmd.getValue().requestId()).isNull();
        verify(audit, never()).record(any());
    }

    @Test
    void reasonIsRequired() {
        assertThatThrownBy(() -> svc.submitDeleteOnBehalf(42, "req-9", "  ", 7)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.submitDeleteOnBehalf(42, "req-9", null, 7)).isInstanceOf(BizException.class);
        verifyNoInteractions(submitter, audit);
    }
}
