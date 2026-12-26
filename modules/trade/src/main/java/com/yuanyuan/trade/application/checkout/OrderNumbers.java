package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.domain.TradeKeys;
import com.yuanyuan.trade.infrastructure.OrderNoClaimMapper;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.function.BiFunction;
import java.util.function.IntUnaryOperator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 发父单号与子单号：站点业务日 + 6 位随机数字，先在 order_no_claim 占住再使用，撞号换一个重试。
 *
 * <p>随机段用 SecureRandom，不能从单号推出当天单量或下一个号。占号跟随调用方事务：落单回滚时占号一并回滚。
 */
@Component
class OrderNumbers {

    /** 单日 10 万单时单次撞号概率约 10%，连续 20 次都撞可以忽略。 */
    static final int MAX_ATTEMPTS = 20;

    private final OrderNoClaimMapper claims;
    private final Clock clock;
    private final IntUnaryOperator random;

    @Autowired
    OrderNumbers(OrderNoClaimMapper claims, Clock clock) {
        this(claims, clock, new SecureRandom()::nextInt);
    }

    /** @param random 入参为上界（不含），返回 0 起的随机数 */
    OrderNumbers(OrderNoClaimMapper claims, Clock clock, IntUnaryOperator random) {
        this.claims = claims;
        this.clock = clock;
        this.random = random;
    }

    String nextParentOrderNo() {
        return next(TradeKeys::parentOrderNo);
    }

    String nextOrderNo() {
        return next(TradeKeys::orderNo);
    }

    private String next(BiFunction<LocalDate, Integer, String> format) {
        Instant now = clock.instant();
        LocalDate day = LocalDate.ofInstant(now, SiteContext.businessZone());
        LocalDateTime nowDb = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            String no = format.apply(day, random.applyAsInt(TradeKeys.ORDER_NO_RANDOM_BOUND));
            if (claims.claim(no, nowDb) == 1) {
                return no;
            }
        }
        throw new IllegalStateException("no free order number after %d attempts".formatted(MAX_ATTEMPTS));
    }
}
