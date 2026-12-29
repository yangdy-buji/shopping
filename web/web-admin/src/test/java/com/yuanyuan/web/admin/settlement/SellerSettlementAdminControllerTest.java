package com.yuanyuan.web.admin.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.settlement.api.OpsSettlementApi;
import com.yuanyuan.settlement.api.SellerSettlementApi;
import com.yuanyuan.settlement.api.SellerSettlementApi.BillView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.settlement.SellerSettlementAdminController.CreateAdjustmentRequest;
import com.yuanyuan.web.admin.settlement.SellerSettlementAdminController.PayBillRequest;
import com.yuanyuan.web.admin.settlement.SellerSettlementAdminController.SettlementReasonRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;

/** 商家结算后台接口（iteration-5 #1064）：写操作的权限、审计、理由与金额校验。 */
class SellerSettlementAdminControllerTest {

    final OpsSettlementApi ops = mock(OpsSettlementApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final MerchantApi merchants = mock(MerchantApi.class);
    final PlatformTransactionManager txm = mock(PlatformTransactionManager.class);
    final SellerSettlementAdminController controller = new SellerSettlementAdminController(
            ops, mock(SellerSettlementApi.class), merchants, audit, new TransactionTemplate(txm));

    @Test
    void everyWriteNeedsTheSellerSettlementPermission() {
        assertThat(SellerSettlementAdminController.class
                        .getAnnotation(RequirePermission.class)
                        .value())
                .containsExactly(Permissions.SETTLEMENT_READ);
        assertThat(Arrays.stream(SellerSettlementAdminController.class.getDeclaredMethods())
                        .filter(m -> m.isAnnotationPresent(PostMapping.class)))
                .hasSize(8)
                .allSatisfy(
                        m -> assertThat(m.getAnnotation(RequirePermission.class).value())
                                .containsExactly(Permissions.SETTLEMENT_SELLER));
    }

    @Test
    void paymentIsAuditedWithAmountAndReference() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(merchants.getSeller(9)).thenThrow(new BizException(com.yuanyuan.common.CommonError.COMMON_NOT_FOUND));
        Money m = Money.usd("72.00");
        LocalDate day = LocalDate.of(2026, 12, 1);
        when(ops.payBill("SB1", day, "BANK-1", 5))
                .thenReturn(new BillView(
                        "SB1",
                        9,
                        "MONTHLY",
                        day,
                        day,
                        2,
                        m,
                        m,
                        m,
                        m,
                        m,
                        m,
                        "PAID",
                        day,
                        "BANK-1",
                        null,
                        0,
                        Instant.EPOCH));
        assertThat(controller
                        .payBill("SB1", new PayBillRequest(day, "BANK-1"), DropshipCostAdminControllerTest.admin())
                        .status())
                .isEqualTo("PAID");
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("settlement:bill:pay");
        assertThat(a.getValue().sellerId()).isEqualTo(9L);
        assertThat(a.getValue().detail()).containsEntry("netAmount", "72.00").containsEntry("payReference", "BANK-1");
    }

    @Test
    void rejectsMissingReasonAndAmountsFinerThanTheCurrency() {
        var http = DropshipCostAdminControllerTest.admin();
        assertThatThrownBy(() -> controller.voidBill("SB1", new SettlementReasonRequest(" "), http))
                .isInstanceOf(BizException.class);
        when(merchants.getSeller(9))
                .thenReturn(new MerchantApi.SellerView(
                        9, "Acme", "BRAND", "ACTIVE", com.yuanyuan.common.model.CooperationMode.CONSIGNMENT));
        assertThatThrownBy(() -> controller.createAdjustment("9", new CreateAdjustmentRequest("1.005", "x"), http))
                .isInstanceOf(BizException.class);
        verify(ops, never()).voidBill(any(), any(), anyLong());
        verify(ops, never()).createAdjustment(anyLong(), any(), any(), anyLong());
    }
}
