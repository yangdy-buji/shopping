package com.yuanyuan.web.seller;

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
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.invoice.api.InvoiceStatus;
import com.yuanyuan.invoice.api.SellerInvoiceApi;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceLine;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceTask;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceTitle;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceView;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.web.seller.SellerInvoiceController.IssueSellerInvoiceRequest;
import com.yuanyuan.web.seller.SellerInvoiceController.RedSellerInvoiceRequest;
import com.yuanyuan.web.seller.SellerOnboardingController.DocumentUploadRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 入驻商家开票的接口（iteration-5 #1073）：商家 id 只取会话，审计里不带买家抬头。 */
class SellerInvoiceControllerTest {

    final SellerInvoiceApi invoices = mock(SellerInvoiceApi.class);
    final ObjectStorage storage = mock(ObjectStorage.class);
    final SellerAudit audit = mock(SellerAudit.class);
    final TransactionTemplate tx = mock(TransactionTemplate.class);
    final MockHttpServletRequest http = new MockHttpServletRequest();
    SellerInvoiceController controller;

    static final SellerInvoiceView VIEW = new SellerInvoiceView(
            "S1",
            InvoiceStatus.ISSUING,
            new SellerInvoiceTitle(false, false, "王五", null, null, null, null, null, null),
            new SellerInvoiceTask(
                    "IVB1",
                    false,
                    Money.of("20.00", SiteContext.currency()),
                    List.of(new SellerInvoiceLine(
                            "茶壶", new BigDecimal("1.000"), Money.of("20.00", SiteContext.currency())))),
            null,
            Instant.EPOCH);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        http.setAttribute(
                SellerSessions.CURRENT, new StaffSession(5L, 9L, "茶壶铺", "ACTIVE", "店长", SellerRole.OWNER, Set.of(), 0));
        ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        when(tx.execute(any()))
                .thenAnswer(i -> i.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        controller = new SellerInvoiceController(invoices, provider, audit, tx);
    }

    @Test
    void listsOnlyTheSignedInSellersRequests() {
        when(invoices.list(eq(9L), eq(true), eq(null), any())).thenReturn(new PageResult<>(List.of(VIEW), 1, 1, 20));
        var row = controller.list(true, null, 1, 20, http).items().getFirst();
        assertThat(row.task().amount().amount()).isEqualTo("20.00");
        assertThat(row.task().lines().getFirst().quantity()).isEqualTo("1");
        assertThat(row.issued()).isNull();
    }

    @Test
    void issuingAndReversingAreAuditedWithoutTheTitle() {
        when(invoices.issue(9L, "IVB1", "26440000000055550001", "k", 5L)).thenReturn(VIEW);
        when(invoices.confirmRed(9L, "IVR1", "26440000000055550002", 5L)).thenReturn(VIEW);
        controller.issue("IVB1", new IssueSellerInvoiceRequest("26440000000055550001", "k"), http);
        controller.red("IVR1", new RedSellerInvoiceRequest("26440000000055550002"), http);
        verify(audit).record(http, "seller:invoice:issue", "INVOICE", "IVB1", Map.of("orderNo", "S1"));
        verify(audit).record(http, "seller:invoice:red", "INVOICE", "IVR1", Map.of("orderNo", "S1"));
    }

    @Test
    void uploadsArePdfOnlyAndGoToTheSellersOwnFolder() {
        when(storage.presignPut(anyString(), eq("application/pdf"), anyLong(), any()))
                .thenAnswer(
                        i -> new ObjectStorage.PresignedPut("https://files.test/" + i.getArgument(0), Instant.EPOCH));
        assertThat(controller
                        .upload(new DocumentUploadRequest("application/pdf", 10L), http)
                        .key())
                .matches("seller-invoices/9/[0-9a-f]{32}\\.pdf");
        assertThatThrownBy(() -> controller.upload(new DocumentUploadRequest("image/png", 10L), http))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> controller.upload(new DocumentUploadRequest("application/pdf", 0L), http))
                .isInstanceOf(BizException.class);
    }
}
