package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.ComplaintTarget;
import com.yuanyuan.cs.api.ComplaintView;
import com.yuanyuan.cs.api.Ruling;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 隐私导出的投诉内容（变更 iteration-5 #185）：带正文与裁决，证据只列文件名，签名地址不进导出文件。 */
class PrivacyExportAssemblerTest {

    BuyerCaseApi cases = mock(BuyerCaseApi.class);

    CaseSummaryView summary(CaseType type) {
        CaseSummaryView c = mock(CaseSummaryView.class);
        when(c.caseNo()).thenReturn("C1");
        when(c.type()).thenReturn(type);
        when(c.status()).thenReturn(CaseStatus.RESOLVED);
        when(c.subject()).thenReturn("Subject");
        return c;
    }

    @Test
    void complaintCaseCarriesTextRulingAndEvidenceFileNamesOnly() {
        CaseDetailView detail = mock(CaseDetailView.class);
        when(detail.complaint())
                .thenReturn(new ComplaintView(
                        ComplaintTarget.DELIVERY,
                        null,
                        "DELIVERY",
                        "It came late",
                        List.of(
                                "https://media.test/cs/complaint/7/abc.jpg?X-Amz-Signature=secret",
                                "cs/complaint/7/d.png"),
                        Ruling.REJECT,
                        "Delivered on time",
                        List.of(),
                        null,
                        Instant.parse("2026-11-01T00:00:00Z")));
        when(cases.caseDetail(7L, "C1")).thenReturn(detail);

        PrivacyExportAssembler.ExportCase out =
                PrivacyExportAssembler.exportCase(cases, 7L, summary(CaseType.COMPLAINT));

        assertThat(out.complaint().description()).isEqualTo("It came late");
        assertThat(out.complaint().reason()).isEqualTo("DELIVERY");
        assertThat(out.complaint().ruling()).isEqualTo("REJECT");
        assertThat(out.complaint().rulingReason()).isEqualTo("Delivered on time");
        assertThat(out.complaint().evidenceFiles()).containsExactly("abc.jpg", "d.png");
        assertThat(out.toString()).doesNotContain("X-Amz-Signature");
    }

    @Test
    void otherCasesDoNotLoadDetails() {
        PrivacyExportAssembler.ExportCase out = PrivacyExportAssembler.exportCase(cases, 7L, summary(CaseType.INQUIRY));
        assertThat(out.complaint()).isNull();
        verifyNoInteractions(cases);
    }
}
