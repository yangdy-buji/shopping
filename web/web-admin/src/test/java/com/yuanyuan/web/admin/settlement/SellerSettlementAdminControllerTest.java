package com.yuanyuan.web.admin.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.settlement.api.OpsSettlementApi;
import com.yuanyuan.settlement.api.SellerBillPayoutApi;
import com.yuanyuan.settlement.api.SellerSettlementApi;
import com.yuanyuan.settlement.api.SellerSettlementApi.BillView;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.settlement.SellerSettlementAdminController.CreateAdjustmentRequest;
import com.yuanyuan.web.admin.settlement.SellerSettlementAdminController.PayBillRequest;
import com.yuanyuan.web.admin.settlement.SellerSettlementAdminController.SettlementReasonRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;

/** 商家结算后台接口（iteration-5 #1064）：写操作的权限、审计、理由与金额校验。 */
class SellerSettlementAdminControllerTest {

    final OpsSettlementApi ops = mock(OpsSettlementApi.class);
    final SellerSettlementApi sellers = mock(SellerSettlementApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final MerchantApi merchants = mock(MerchantApi.class);
    final SellerBillPayoutApi billPayouts = mock(SellerBillPayoutApi.class);
    final SellerPayoutApi payouts = mock(SellerPayoutApi.class);
    final PlatformTransactionManager txm = mock(PlatformTransactionManager.class);
    final SellerSettlementAdminController controller = new SellerSettlementAdminController(
            ops, sellers, merchants, audit, new TransactionTemplate(txm), billPayouts, payouts);

    @Test
    void everyWriteNeedsTheSellerSettlementPermission() {
        assertThat(SellerSettlementAdminController.class
                        .getAnnotation(RequirePermission.class)
                        .value())
                .containsExactly(Permissions.SETTLEMENT_READ);
        assertThat(Arrays.stream(SellerSettlementAdminController.class.getDeclaredMethods())
                        .filter(m -> m.isAnnotationPresent(PostMapping.class)))
                .hasSize(11)
                .allSatisfy(
                        m -> assertThat(m.getAnnotation(RequirePermission.class).value())
                                .containsExactly(Permissions.SETTLEMENT_SELLER));
    }

    @Test
    void paymentIsAuditedWithAmountAndReference() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(merchants.getSeller(9)).thenThrow(new BizException(CommonError.COMMON_NOT_FOUND));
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

    /** 中国站入驻商家的货款在他自己的微信账户里，只能转账；联营商家只能线下付（iteration-5 #1074）。 */
    @Test
    void onTheChinaSiteEachSellerHasOneWayToBePaid() {
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(ops.payBill(any(), any(), any(), anyLong())).thenReturn(bill("PAID"));
        PayBillRequest req = new PayBillRequest(LocalDate.of(2026, 12, 1), "BANK-1");
        var http = DropshipCostAdminControllerTest.admin();
        seller(9, CooperationMode.MARKETPLACE);
        assertThat(controller.payBill("SB1", req, http).payMethods()).containsExactly("TRANSFER", "RECORD");
        try (MockedStatic<SiteContext> site = mockStatic(SiteContext.class, CALLS_REAL_METHODS)) {
            site.when(SiteContext::chinaSite).thenReturn(true);
            assertThatThrownBy(() -> controller.payBill("SB1", req, http))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.errorCode()).isEqualTo(SettlementError.SETTLE_BILL_TRANSFER_ONLY));
            verify(txm).rollback(any());
            seller(9, CooperationMode.CONSIGNMENT);
            assertThat(controller.payBill("SB1", req, http).payMethods()).containsExactly("RECORD");
        }
    }

    private void seller(long id, CooperationMode mode) {
        when(merchants.getSeller(id)).thenReturn(new MerchantApi.SellerView(id, "Acme", "BRAND", "ACTIVE", mode));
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

    @Test
    void listsNameTheSellerAndTolerateADeletedOne() {
        seller(9);
        when(merchants.getSeller(8)).thenThrow(new BizException(CommonError.COMMON_NOT_FOUND));
        Money m = Money.usd("1.00");
        when(ops.balances())
                .thenReturn(List.of(
                        new SellerSettlementApi.BalanceView(9, m, m, m, m, m),
                        new SellerSettlementApi.BalanceView(8, m, m, m, m, m)));
        assertThat(controller.balances())
                .extracting(SellerSettlementAdminController.SellerBalanceJson::sellerName)
                .containsExactly("Acme", "");

        when(ops.holds(9L))
                .thenReturn(List.of(new SellerSettlementApi.HoldView("DISPUTE", "D1", 9, "S1", m, Instant.EPOCH)));
        assertThat(controller.holds("9")).singleElement().satisfies(h -> {
            assertThat(h.refNo()).isEqualTo("D1");
            assertThat(h.sellerName()).isEqualTo("Acme");
        });

        PageQuery page = new PageQuery(1, 20);
        when(ops.bills(null, "PAID", page)).thenReturn(PageResult.of(List.of(bill("PAID")), 1, page));
        assertThat(controller.bills(" ", "PAID", 1, 20).items())
                .singleElement()
                .satisfies(b -> assertThat(b.sellerName()).isEqualTo("Acme"));

        when(ops.adjustments(9L, page))
                .thenReturn(PageResult.of(
                        List.of(adjustment("x", "APPROVED", 6L), adjustment("x", "PENDING_APPROVAL", null)), 2, page));
        assertThat(controller.adjustments("9", 1, 20).items())
                .extracting(SellerSettlementAdminController.SellerAdjustmentJson::reviewedBy)
                .containsExactly("6", null);
    }

    @Test
    void entriesAreReadForTheSellerInThePath() {
        Money m = Money.usd("1.00");
        PageQuery page = new PageQuery(1, 20);
        when(sellers.entries(9, new SellerSettlementApi.EntryFilter("S1", null, "DUE"), page))
                .thenReturn(PageResult.of(
                        List.of(new SellerSettlementApi.EntryView(
                                "E1",
                                "S1",
                                "S1",
                                "SALE",
                                m,
                                m,
                                m,
                                m,
                                new BigDecimal("0.1"),
                                "DUE",
                                Instant.EPOCH,
                                null,
                                Instant.EPOCH)),
                        1,
                        page));
        assertThat(controller.entries("9", "S1", null, "DUE", 1, 20).items())
                .singleElement()
                .satisfies(e -> assertThat(e.entryNo()).isEqualTo("E1"));
        assertThatThrownBy(() -> controller.entries("x", null, null, null, 1, 20))
                .isInstanceOf(BizException.class);
    }

    @Test
    void commissionRuleIsSavedForAnExistingSellerAndAudited() {
        seller(9);
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        BigDecimal rate = new BigDecimal("0.08");
        when(ops.saveCommissionRule(any()))
                .thenReturn(new OpsSettlementApi.CommissionRuleView(
                        3,
                        "SELLER",
                        9,
                        rate,
                        new BigDecimal("0.50"),
                        true,
                        1,
                        "CURRENT",
                        Instant.EPOCH,
                        null,
                        Instant.EPOCH));
        when(ops.commissionRules()).thenReturn(List.of());
        assertThat(controller.commissionRules()).isEmpty();
        var saved = controller.saveCommissionRule(
                new SellerSettlementAdminController.SaveCommissionRuleRequest("SELLER", "9", rate, "0.50", null, null),
                DropshipCostAdminControllerTest.admin());
        assertThat(saved.state()).isEqualTo("CURRENT");
        ArgumentCaptor<OpsSettlementApi.CommissionRuleCommand> cmd =
                ArgumentCaptor.forClass(OpsSettlementApi.CommissionRuleCommand.class);
        verify(ops).saveCommissionRule(cmd.capture());
        assertThat(cmd.getValue().scopeId()).isEqualTo(9);
        assertThat(cmd.getValue().minFee()).isEqualByComparingTo("0.50");
        assertThat(cmd.getValue().includeFreight()).isTrue();
        assertThat(audited()).containsExactly("settlement:commission-rule:save");
    }

    @Test
    void theOtherWritesAreAuditedWithTheirReason() {
        seller(9);
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        var http = DropshipCostAdminControllerTest.admin();
        String longReason = "r".repeat(300);
        when(ops.createBill(9, 5)).thenReturn(bill("CREATED"));
        when(ops.voidBill("SB1", "wrong", 5)).thenReturn(bill("VOID"));
        when(ops.createAdjustment(9, Money.usd("-1.50"), longReason, 5))
                .thenReturn(adjustment(longReason, "PENDING_APPROVAL", null));
        when(ops.reviewAdjustment("SA1", true, 5)).thenReturn(adjustment("x", "APPROVED", 5L));

        controller.createBill("9", http);
        controller.voidBill("SB1", new SettlementReasonRequest(" wrong "), http);
        controller.releaseHold("DISPUTE", "D1", new SettlementReasonRequest("lost"), http);
        when(ops.chargeDispute("D2", "no proof", 5))
                .thenReturn(List.of(new OpsSettlementApi.DisputeCharge(9, "S1", Money.usd("9.00"))));
        assertThat(controller.chargeDispute("D2", new SettlementReasonRequest("no proof"), http))
                .singleElement()
                .satisfies(c -> assertThat(c.amount().amount()).isEqualTo("9.00"));
        controller.retireCommissionRule("3", new SettlementReasonRequest("old"), http);
        controller.createAdjustment("9", new CreateAdjustmentRequest("-1.50", longReason), http);
        controller.reviewAdjustment("SA1", new SellerSettlementAdminController.ReviewAdjustmentRequest(true), http);

        verify(ops).releaseHold("DISPUTE", "D1", "lost", 5);
        verify(ops).retireCommissionRule(3);
        assertThat(audited())
                .containsExactly(
                        "settlement:bill:create",
                        "settlement:bill:void",
                        "settlement:hold:release",
                        "settlement:dispute:charge",
                        "settlement:commission-rule:retire",
                        "settlement:adjustment:create",
                        "settlement:adjustment:review");
        assertThatThrownBy(() -> controller.createAdjustment("9", new CreateAdjustmentRequest("abc", "x"), http))
                .isInstanceOf(BizException.class);
    }

    private List<String> audited() {
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit, atLeastOnce()).record(a.capture());
        assertThat(a.getAllValues())
                .allSatisfy(c ->
                        assertThat(c.reason() == null ? 0 : c.reason().length()).isLessThanOrEqualTo(255));
        return a.getAllValues().stream()
                .map(AuditApi.AuditRecordCommand::action)
                .toList();
    }

    private void seller(long id) {
        when(merchants.getSeller(id))
                .thenReturn(new MerchantApi.SellerView(
                        id, "Acme", "BRAND", "ACTIVE", com.yuanyuan.common.model.CooperationMode.CONSIGNMENT));
    }

    private static BillView bill(String status) {
        Money m = Money.usd("1.00");
        LocalDate day = LocalDate.of(2026, 12, 1);
        return new BillView(
                "SB1", 9, "MANUAL", day, day, 1, m, m, m, m, m, m, status, null, null, null, 0, Instant.EPOCH);
    }

    private static OpsSettlementApi.AdjustmentView adjustment(String reason, String status, Long reviewer) {
        return new OpsSettlementApi.AdjustmentView(
                "SA1", 9, Money.usd("-1.50"), reason, status, 4, reviewer, Instant.EPOCH);
    }
}
