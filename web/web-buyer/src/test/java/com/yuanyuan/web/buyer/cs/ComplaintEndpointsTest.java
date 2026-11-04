package com.yuanyuan.web.buyer.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.ComplaintTarget;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.ReportNoticeApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

/** 投诉与举报的买家接口（迭代 5 切片 5D）：入参转换、证据上传前缀、登录买家的举报记本人。 */
class ComplaintEndpointsTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    final BuyerCaseApi cases = mock(BuyerCaseApi.class);
    final ObjectStorage storage = mock(ObjectStorage.class);

    @SuppressWarnings("unchecked")
    final ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);

    final CaseController controller = new CaseController(cases, provider);

    static MockHttpServletRequest buyer(long id) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, id, null, "b", Set.of(), NOW, NOW, 1L));
        return http;
    }

    @Test
    void complaintRequestIsConverted() {
        when(cases.createComplaint(any()))
                .thenReturn(new CaseSummaryView(
                        "CS1",
                        CaseType.COMPLAINT,
                        "QUALITY",
                        "s",
                        CaseStatus.NEW,
                        Priority.P3,
                        CaseChannel.WEB,
                        "S1",
                        null,
                        null,
                        null,
                        null,
                        NOW));
        CaseController.CaseItem item = controller.complain(
                new CaseController.ComplaintCreateRequest(null, "S1", "offer", "7001", "QUALITY", "broken", null),
                "idem-1",
                buyer(42));
        assertThat(item.caseNo()).isEqualTo("CS1");
        ArgumentCaptor<BuyerCaseApi.CreateComplaintCommand> c =
                ArgumentCaptor.forClass(BuyerCaseApi.CreateComplaintCommand.class);
        verify(cases).createComplaint(c.capture());
        assertThat(c.getValue())
                .isEqualTo(new BuyerCaseApi.CreateComplaintCommand(
                        "idem-1", 42, "S1", ComplaintTarget.OFFER, 7001L, "QUALITY", "broken", List.of()));
        assertThatThrownBy(() -> controller.complain(
                        new CaseController.ComplaintCreateRequest("r", "S1", "nope", null, "QUALITY", "x", null),
                        null,
                        buyer(42)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.complain(
                        new CaseController.ComplaintCreateRequest("r", "S1", "OFFER", "abc", "QUALITY", "x", null),
                        null,
                        buyer(42)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void evidenceUploadsAreScopedToTheBuyer() {
        assertThatThrownBy(
                        () -> controller.upload(new CaseController.ComplaintUploadRequest("text/html", 10L), buyer(42)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.upload(
                        new CaseController.ComplaintUploadRequest("image/png", 30L * 1024 * 1024), buyer(42)))
                .isInstanceOf(BizException.class);
        when(provider.getIfAvailable()).thenReturn(null);
        assertThatThrownBy(
                        () -> controller.upload(new CaseController.ComplaintUploadRequest("image/png", 10L), buyer(42)))
                .isInstanceOf(BizException.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        when(storage.presignPut(anyString(), anyString(), anyLong(), any(Duration.class)))
                .thenReturn(new ObjectStorage.PresignedPut("https://s3/put", NOW));
        for (String type : List.of("image/png", "image/webp", "video/mp4", "image/jpeg")) {
            CaseController.ComplaintUpload u =
                    controller.upload(new CaseController.ComplaintUploadRequest(type, 10L), buyer(42));
            assertThat(u.fileKey()).startsWith("cs/complaint/42/");
            assertThat(u.uploadUrl()).isEqualTo("https://s3/put");
        }
    }

    @Test
    void signedInBuyersReportAsThemselves() {
        ReportNoticeApi reports = mock(ReportNoticeApi.class);
        RiskApi risk = mock(RiskApi.class);
        PublicRateLimiter limiter = mock(PublicRateLimiter.class);
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig(null, null));
        when(reports.submit(any())).thenReturn(new ReportNoticeApi.ReportResult("CS9", "REPORT", true));
        ReportController rc = new ReportController(reports, risk, limiter);
        ReportController.CaseReportResponse r = rc.report(
                new ReportController.CaseReportRequest(
                        "r1",
                        "PROHIBITED_ITEM",
                        List.of("7001", ""),
                        null,
                        "bad",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null),
                null,
                buyer(42));
        assertThat(r.caseNo()).isEqualTo("CS9");
        ArgumentCaptor<ReportNoticeApi.SubmitReportCommand> c =
                ArgumentCaptor.forClass(ReportNoticeApi.SubmitReportCommand.class);
        verify(reports).submit(c.capture());
        assertThat(c.getValue().buyerId()).isEqualTo(42);
        assertThat(c.getValue().offerIds()).containsExactly(7001L);
        assertThat(c.getValue().goodFaithStatement()).isFalse();
        verify(limiter).check(eq(PublicRateLimiter.REPORT), any(), eq("B42"));
        assertThat(new ReportController.CaseReportRequest(
                                "r",
                                "COPYRIGHT",
                                null,
                                null,
                                null,
                                null,
                                null,
                                "a@x.test",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null)
                        .toString())
                .doesNotContain("a@x.test");
        assertThatThrownBy(() -> rc.report(
                        new ReportController.CaseReportRequest(
                                "r2",
                                "OTHER",
                                List.of("x1"),
                                null,
                                "bad",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        null,
                        new MockHttpServletRequest()))
                .isInstanceOf(BizException.class);
    }
}
