package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.infrastructure.ApprovalRuleMapper;
import com.yuanyuan.cs.infrastructure.CaseEventMapper;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.CompensationMapper;
import com.yuanyuan.cs.infrastructure.CompensationRow;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.events.cs.CaseResolved;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** 赔付建单校验、改人工打款的拒绝分支、自动关单任务（mock 持久化）。 */
class CsApplicationTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    CaseMapper caseMapper = mock(CaseMapper.class);
    CaseEventMapper eventMapper = mock(CaseEventMapper.class);
    CompensationMapper compMapper = mock(CompensationMapper.class);
    ApprovalRuleMapper ruleMapper = mock(ApprovalRuleMapper.class);
    PromotionAdminApi promotions = mock(PromotionAdminApi.class);
    ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    AtomicLong seq = new AtomicLong(1000);
    IdGenerator ids = seq::incrementAndGet;
    CaseService cases = new CaseService(
            caseMapper,
            eventMapper,
            mock(CaseSla.class),
            mock(QueueMapper.class),
            mock(BuyerOrderApi.class),
            publisher,
            ids,
            CLOCK,
            orderNos -> java.util.Map.of());
    RequesterCaseService requester = new RequesterCaseService(cases, caseMapper, eventMapper, publisher);
    CompensationService comps = new CompensationService(
            compMapper, ruleMapper, cases, promotions, publisher, ids, CLOCK, key -> java.util.Optional.empty());

    static CreateCompensationCommand cmd(CompensationSource source, String sourceNo, String amount, long userId) {
        return new CreateCompensationCommand(
                "req-1",
                source,
                sourceNo,
                null,
                null,
                userId,
                0,
                CompensationBearer.PLATFORM,
                CompensationType.GOODWILL,
                null,
                null,
                amount == null ? null : Money.usd(new BigDecimal(amount)),
                PayoutMethod.COUPON,
                "sorry",
                5);
    }

    static void code(org.assertj.core.api.ThrowableAssert.ThrowingCallable c, String code) {
        assertThatThrownBy(c)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(code);
    }

    @Test
    void createValidatesInput() {
        code(() -> comps.create(cmd(CompensationSource.GOODWILL, null, null, 1)), "COMMON_INVALID_ARGUMENT");
        code(() -> comps.create(cmd(CompensationSource.GOODWILL, null, "0.00", 1)), "COMMON_INVALID_ARGUMENT");
        code(() -> comps.create(cmd(CompensationSource.GOODWILL, null, "10000.01", 1)), "COMMON_INVALID_ARGUMENT");
        code(() -> comps.create(cmd(CompensationSource.GOODWILL, null, "5.00", 0)), "COMMON_INVALID_ARGUMENT");
        code(() -> comps.create(cmd(CompensationSource.PROMISE_BREACH, null, "5.00", 1)), "COMMON_INVALID_ARGUMENT");
        // 投诉判定赔付只能由判定流程建单：没有工单号（来源单号须等于工单号）时拒绝（迭代 5 切片 5D）
        code(() -> comps.create(cmd(CompensationSource.COMPLAINT_RULING, "CS1", "5.00", 1)), "COMMON_INVALID_ARGUMENT");
        code(
                () -> comps.create(new CreateCompensationCommand(
                        "r", null, null, null, null, 1, 0, null, null, null, null, Money.usd("1.00"), null, "x", 5)),
                "COMMON_INVALID_ARGUMENT");
    }

    @Test
    void existingSourceIsReturnedWithoutInsert() {
        CompensationRow existing = new CompensationRow();
        existing.compensationNo = "CP9";
        when(compMapper.findBySource("PROMISE_BREACH", "RULE:S1")).thenReturn(existing);
        assertThat(comps.create(cmd(CompensationSource.PROMISE_BREACH, "RULE:S1", "5.00", 1)))
                .isEqualTo("CP9");
        verify(compMapper, never()).insertIgnore(any());
    }

    /** 变更 iteration-5 #829：安抚赔付建单先取买家锁行再读 30 天累计（并发建单不再各自漏算对方那笔）。 */
    @Test
    void goodwillLocksTheBuyerBeforeReadingThe30DayTotal() {
        CompensationRow raced = new CompensationRow();
        raced.compensationNo = "CP7";
        when(compMapper.findBySource("GOODWILL", "req-1")).thenReturn(null, raced);
        when(compMapper.goodwillSince(org.mockito.ArgumentMatchers.eq(7L), any()))
                .thenReturn(BigDecimal.ZERO);
        assertThat(comps.create(cmd(CompensationSource.GOODWILL, null, "5.00", 7)))
                .isEqualTo("CP7");
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(compMapper);
        order.verify(compMapper).lockGoodwill(org.mockito.ArgumentMatchers.eq(7L), any());
        order.verify(compMapper).goodwillSince(org.mockito.ArgumentMatchers.eq(7L), any());
        order.verify(compMapper).insertIgnore(any());
    }

    static CompensationRow paidCoupon(long userId) {
        CompensationRow r = new CompensationRow();
        r.id = 1L;
        r.compensationNo = "CP1";
        r.userId = userId;
        r.createdBy = 5L;
        r.approvalLevel = 1;
        r.status = "PAID";
        r.payoutMethod = "COUPON";
        r.couponId = 77L;
        r.switchedFromCoupon = 0;
        r.version = 3;
        r.caseNo = "";
        return r;
    }

    static BuyerCouponApi.CouponView coupon(CouponStatus status, Instant validTo) {
        return new BuyerCouponApi.CouponView(
                77L,
                1L,
                "Comp",
                null,
                null,
                null,
                Money.usd("10.00"),
                null,
                null,
                null,
                null,
                NOW,
                validTo,
                status,
                null,
                null,
                false);
    }

    @Test
    void switchToManualRejectsOthersUsedOrExpiredCoupons() {
        when(compMapper.findByNo("CP1")).thenReturn(paidCoupon(42));
        code(() -> comps.switchToManual("r", 43, "CP1"), "CS_COMPENSATION_NOT_FOUND");
        code(() -> comps.switchToManual("r", 42, "CPX"), "CS_COMPENSATION_NOT_FOUND");

        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(
                        List.of(coupon(CouponStatus.USED, NOW.plusSeconds(60))), 1, new PageQuery(1, 200)));
        code(() -> comps.switchToManual("r", 42, "CP1"), "CS_COMPENSATION_SWITCH_DENIED");

        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(coupon(CouponStatus.AVAILABLE, NOW)), 1, new PageQuery(1, 200)));
        code(() -> comps.switchToManual("r", 42, "CP1"), "CS_COMPENSATION_SWITCH_DENIED");

        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(), 0, new PageQuery(1, 200)));
        code(() -> comps.switchToManual("r", 42, "CP1"), "CS_COMPENSATION_SWITCH_DENIED");

        // 营销作废失败（并发被锁定）→ 拒绝
        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(
                        List.of(coupon(CouponStatus.AVAILABLE, NOW.plusSeconds(3600))), 1, new PageQuery(1, 200)));
        org.mockito.Mockito.doThrow(new BizException("PROMO_COUPON_STATE", "locked"))
                .when(promotions)
                .voidCoupon(any(), eq(77L), anyString(), anyLong());
        code(() -> comps.switchToManual("r", 42, "CP1"), "CS_COMPENSATION_SWITCH_DENIED");

        CompensationRow pending = paidCoupon(42);
        pending.status = "APPROVED";
        when(compMapper.findByNo("CP2")).thenReturn(pending);
        code(() -> comps.switchToManual("r", 42, "CP2"), "CS_COMPENSATION_SWITCH_DENIED");

        CompensationRow switched = paidCoupon(42);
        switched.switchedFromCoupon = 1;
        when(compMapper.findByNo("CP3")).thenReturn(switched);
        comps.switchToManual("r", 42, "CP3"); // 幂等返回
    }

    /** 变更 iteration-5 #832：买家端“改为人工打款”的展示与执行同一套判定——券已用、过期、单据不是已发放的券都不显示。 */
    @Test
    void switchableListsOnlyWhatSwitchToManualWouldAccept() {
        CompensationRow ok = paidCoupon(42);
        ok.compensationNo = "CP1";
        CompensationRow notPaid = paidCoupon(42);
        notPaid.compensationNo = "CP2";
        notPaid.status = "APPROVED";
        CompensationRow others = paidCoupon(43);
        others.compensationNo = "CP3";
        when(compMapper.findByNo("CP1")).thenReturn(ok);
        when(compMapper.findByNo("CP2")).thenReturn(notPaid);
        when(compMapper.findByNo("CP3")).thenReturn(others);

        // 没有候选（不是已发放的券、别人的单、不存在）：不查券
        assertThat(comps.switchable(42, List.of("CP2", "CP3", "CPX"))).isEmpty();
        verify(promotions, never()).listCoupons(any(), anyLong(), any(), any(PageQuery.class));

        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(
                        List.of(coupon(CouponStatus.AVAILABLE, NOW.plusSeconds(3600))), 1, new PageQuery(1, 200)));
        assertThat(comps.switchable(42, List.of("CP1", "CP2", "CP3"))).containsExactly("CP1");

        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(
                        List.of(coupon(CouponStatus.USED, NOW.plusSeconds(3600))), 1, new PageQuery(1, 200)));
        assertThat(comps.switchable(42, List.of("CP1"))).isEmpty();

        when(promotions.listCoupons(any(), eq(42L), any(), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(coupon(CouponStatus.AVAILABLE, NOW)), 1, new PageQuery(1, 200)));
        assertThat(comps.switchable(42, List.of("CP1"))).isEmpty();
    }

    @Test
    void autoCloseJobClosesStaleCasesAndPublishesNoResponse() {
        CaseRow waiting = row("CS-W", "WAIT_REQUESTER");
        CaseRow resolved = row("CS-R", "RESOLVED");
        CaseRow raced = row("CS-X", "RESOLVED");
        when(caseMapper.resolvedBefore(any(LocalDateTime.class), anyInt()))
                .thenReturn(List.of(resolved, raced))
                .thenReturn(List.of());
        when(caseMapper.waitingSince(any(LocalDateTime.class), anyInt()))
                .thenReturn(List.of(waiting))
                .thenReturn(List.of());
        when(caseMapper.updateGuarded(any()))
                .thenAnswer(inv -> ((CaseRow) inv.getArgument(0)).caseNo.equals("CS-X") ? 0 : 1);
        when(eventMapper.insertIgnore(any())).thenReturn(1);
        PlatformTransactionManager txm = mock(PlatformTransactionManager.class);
        when(txm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        JobHeartbeat hb = mock(JobHeartbeat.class);
        CaseAutoCloseJob job = new CaseAutoCloseJob(caseMapper, requester, hb, txm, CLOCK);
        job.run();
        verify(hb).success(CaseAutoCloseJob.NAME);
        assertThat(resolved.status).isEqualTo("CLOSED");
        assertThat(waiting.status).isEqualTo("CLOSED");
        assertThat(waiting.resolutionCode).isEqualTo("NO_RESPONSE");
        verify(publisher).publishEvent(any(CaseResolved.class));
        // 已不能关闭的状态直接跳过
        assertThat(requester.autoClose(row("CS-N", "ASSIGNED"))).isFalse();
    }

    static CaseRow row(String no, String status) {
        CaseRow r = new CaseRow();
        r.id = (long) no.hashCode();
        r.caseNo = no;
        r.type = "INQUIRY";
        r.status = status;
        r.requesterType = "BUYER";
        r.requesterId = 42L;
        r.createdAt = LocalDateTime.ofInstant(NOW.minusSeconds(86400 * 10), ZoneOffset.UTC);
        r.resolvedAt =
                "RESOLVED".equals(status) ? LocalDateTime.ofInstant(NOW.minusSeconds(86400 * 8), ZoneOffset.UTC) : null;
        r.slaPausedAt = "WAIT_REQUESTER".equals(status) ? r.createdAt : null;
        r.version = 1;
        return r;
    }
}
