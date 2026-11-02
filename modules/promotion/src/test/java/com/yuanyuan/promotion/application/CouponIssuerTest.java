package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.IdentityCounterMapper;
import com.yuanyuan.user.api.RiskApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;

/**
 * 回归（review-reverse）：发券时写券撞唯一键（同一 requestId 并发领取、同一赔付单并发发券）会被调用方捕获后回查已有券，
 * 但模板发放量已先条件 +1 且不随该语句回滚——修复前每次撞键都多计一张发放量，总量会被提前耗尽。
 */
class CouponIssuerTest {

    private final CouponMapper coupons = mock(CouponMapper.class);
    private final CouponTemplateMapper templates = mock(CouponTemplateMapper.class);
    private final CouponIssuer issuer = new CouponIssuer(
            coupons,
            templates,
            mock(IdentityCounterMapper.class),
            mock(RiskApi.class),
            mock(IdGenerator.class),
            mock(ApplicationEventPublisher.class),
            Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void duplicateCouponGivesBackTheIssuedCount() {
        CouponTemplateRow t = template();
        when(templates.incIssued(eq(7L), any())).thenReturn(1);
        when(coupons.insert(any(CouponRow.class))).thenThrow(new DuplicateKeyException("uk_buyer_request"));

        assertThatThrownBy(() -> issuer.issue(spec(t))).isInstanceOf(DuplicateKeyException.class);

        verify(templates).decIssued(eq(7L), any());
    }

    @Test
    void successfulIssueKeepsTheIssuedCount() {
        CouponTemplateRow t = template();
        when(templates.incIssued(eq(7L), any())).thenReturn(1);
        when(coupons.insert(any(CouponRow.class))).thenReturn(1);

        issuer.issue(spec(t));

        verify(templates, never()).decIssued(anyLong(), any());
    }

    private static CouponIssuer.Spec spec(CouponTemplateRow t) {
        return new CouponIssuer.Spec(
                t,
                42L,
                CouponSource.COMPENSATION,
                null,
                "COMP:CP1",
                null,
                new BigDecimal("5.00"),
                30,
                null,
                null,
                false,
                false);
    }

    private static CouponTemplateRow template() {
        CouponTemplateRow t = new CouponTemplateRow();
        t.id = 7L;
        t.sellerId = 1L;
        t.currency = "USD";
        t.purpose = "COMPENSATION";
        t.name = "Comp";
        t.faceValue = new BigDecimal("5.00");
        return t;
    }
}
